package com.mythos.library.feature.reader.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.StorageClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

private val Context.narratorDataStore: DataStore<Preferences> by preferencesDataStore(name = "mythos_narrator_prefs")

@Singleton
class VoiceModelRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    @StorageClient private val httpClient: OkHttpClient,
    private val logger: AppLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val voicesRootDir = File(context.filesDir, "tts_voices")
    private val sampleCacheDir = File(context.cacheDir, "tts_samples")

    private val activeDownloads = ConcurrentHashMap<String, Job>()
    private var activeSampleJob: Job? = null

    @Volatile
    private var sampleMediaPlayer: MediaPlayer? = null

    @Volatile
    private var sampleAudioTrack: AudioTrack? = null

    @Volatile
    private var sampleSystemTts: TextToSpeech? = null

    private val _installStates = MutableStateFlow<Map<String, VoiceInstallState>>(emptyMap())
    val installStates: StateFlow<Map<String, VoiceInstallState>> = _installStates.asStateFlow()

    private val _systemVoices = MutableStateFlow<List<NarratorVoice>>(listOf(NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE))
    val systemVoices: StateFlow<List<NarratorVoice>> = _systemVoices.asStateFlow()

    private val _samplePlayingVoiceId = MutableStateFlow<String?>(null)
    val samplePlayingVoiceId: StateFlow<String?> = _samplePlayingVoiceId.asStateFlow()

    private val _sampleLoadingVoiceId = MutableStateFlow<String?>(null)
    val sampleLoadingVoiceId: StateFlow<String?> = _sampleLoadingVoiceId.asStateFlow()

    private val _sampleError = MutableStateFlow<String?>(null)
    val sampleError: StateFlow<String?> = _sampleError.asStateFlow()

    val preferencesFlow: Flow<NarratorPreferences> = context.narratorDataStore.data.map { prefs ->
        NarratorPreferences(
            selectedVoiceId = prefs[KEY_SELECTED_VOICE_ID] ?: NarratorVoiceCatalog.SYSTEM_DEFAULT_ID,
            speed = (prefs[KEY_SPEED] ?: 1.0f).coerceIn(0.5f, 2.5f),
            pitch = (prefs[KEY_PITCH] ?: 1.0f).coerceIn(0.75f, 1.5f),
            autoAdvanceChapters = prefs[KEY_AUTO_ADVANCE] ?: true,
        )
    }

    init {
        scope.launch {
            refreshInstalledModels()
        }
        scope.launch {
            discoverSystemVoices()
        }
    }

    fun refreshInstalledModels() {
        val states = buildMap {
            for (voice in NarratorVoiceCatalog.NEURAL_VOICES) {
                val existing = _installStates.value[voice.id]
                if (existing is VoiceInstallState.Downloading || existing is VoiceInstallState.Extracting) {
                    put(voice.id, existing)
                    continue
                }
                val dir = voiceDir(voice.id)
                val inspected = VoiceArchiveExtractor.inspectInstalledDir(dir)
                if (inspected != null) {
                    put(
                        voice.id,
                        VoiceInstallState.Installed(
                            sizeBytes = inspected.totalSizeBytes,
                            modelPath = inspected.modelFile.absolutePath,
                            tokensPath = inspected.tokensFile.absolutePath,
                            dataDirPath = inspected.espeakDataDir.absolutePath,
                        ),
                    )
                } else {
                    put(voice.id, VoiceInstallState.NotInstalled)
                }
            }
        }
        _installStates.value = states
    }

    fun getInstalledNeuralModel(voiceId: String): VoiceInstallState.Installed? {
        val cached = _installStates.value[voiceId] as? VoiceInstallState.Installed
        if (cached != null && File(cached.modelPath).exists()) return cached
        val inspected = VoiceArchiveExtractor.inspectInstalledDir(voiceDir(voiceId)) ?: return null
        val installed = VoiceInstallState.Installed(
            sizeBytes = inspected.totalSizeBytes,
            modelPath = inspected.modelFile.absolutePath,
            tokensPath = inspected.tokensFile.absolutePath,
            dataDirPath = inspected.espeakDataDir.absolutePath,
        )
        _installStates.update { it + (voiceId to installed) }
        return installed
    }

    fun resolveVoice(voiceId: String): NarratorVoice {
        NarratorVoiceCatalog.findNeuralById(voiceId)?.let { return it }
        _systemVoices.value.firstOrNull { it.id == voiceId }?.let { return it }
        return NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE
    }

    suspend fun selectVoice(voiceId: String) {
        context.narratorDataStore.edit { prefs ->
            prefs[KEY_SELECTED_VOICE_ID] = voiceId
        }
    }

    suspend fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        context.narratorDataStore.edit { prefs ->
            prefs[KEY_SPEED] = clamped
        }
    }

    suspend fun setPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.75f, 1.5f)
        context.narratorDataStore.edit { prefs ->
            prefs[KEY_PITCH] = clamped
        }
    }

    suspend fun setAutoAdvanceChapters(enabled: Boolean) {
        context.narratorDataStore.edit { prefs ->
            prefs[KEY_AUTO_ADVANCE] = enabled
        }
    }

    fun installVoice(voiceId: String) {
        val voice = NarratorVoiceCatalog.findNeuralById(voiceId) ?: return
        val downloadUrl = voice.downloadUrl ?: return
        if (activeDownloads[voiceId]?.isActive == true) return

        val job = scope.launch {
            val archiveFile = File(voicesRootDir, ".download_$voiceId.tar.bz2")
            val stagingDir = File(voicesRootDir, ".staging_$voiceId")
            val finalDir = voiceDir(voiceId)
            try {
                voicesRootDir.mkdirs()
                _installStates.update {
                    it + (voiceId to VoiceInstallState.Downloading(0f, 0L, 0L))
                }
                logger.i("TTS", "Downloading neural voice '${voice.displayName}' from $downloadUrl")

                val request = Request.Builder().url(downloadUrl).get().build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Voice download failed (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IOException("Empty voice download response")
                    val totalBytes = body.contentLength()
                    var bytesRead = 0L
                    var lastReportMs = 0L
                    val buf = ByteArray(16 * 1024)

                    archiveFile.outputStream().use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                if (!isActive) throw CancellationException("Download cancelled")
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                bytesRead += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 120L || (totalBytes > 0L && bytesRead >= totalBytes)) {
                                    lastReportMs = now
                                    val progress = if (totalBytes > 0L) {
                                        (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    _installStates.update {
                                        it + (voiceId to VoiceInstallState.Downloading(progress, bytesRead, totalBytes))
                                    }
                                }
                            }
                        }
                    }
                }

                _installStates.update { it + (voiceId to VoiceInstallState.Extracting) }
                logger.i("TTS", "Extracting neural voice '${voice.displayName}'")

                val extracted = archiveFile.inputStream().use { stream ->
                    VoiceArchiveExtractor.extractTarBz2(stream, stagingDir)
                }

                if (finalDir.exists()) finalDir.deleteRecursively()
                if (!stagingDir.renameTo(finalDir)) {
                    stagingDir.copyRecursively(finalDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
                val finalInspected = VoiceArchiveExtractor.inspectInstalledDir(finalDir)
                    ?: throw IOException("Extracted voice files failed validation")

                val installedState = VoiceInstallState.Installed(
                    sizeBytes = finalInspected.totalSizeBytes,
                    modelPath = finalInspected.modelFile.absolutePath,
                    tokensPath = finalInspected.tokensFile.absolutePath,
                    dataDirPath = finalInspected.espeakDataDir.absolutePath,
                )
                _installStates.update { it + (voiceId to installedState) }
                logger.i(
                    "TTS",
                    "Installed neural voice '${voice.displayName}' (${extracted.totalSizeBytes / (1024 * 1024)} MB)",
                )

                // Automatically activate the first downloaded neural voice if user is still on system default.
                val currentPrefs = preferencesFlow.first()
                if (currentPrefs.selectedVoiceId == NarratorVoiceCatalog.SYSTEM_DEFAULT_ID) {
                    selectVoice(voiceId)
                }
            } catch (ce: CancellationException) {
                _installStates.update { it + (voiceId to VoiceInstallState.NotInstalled) }
                throw ce
            } catch (err: Throwable) {
                val msg = err.localizedMessage ?: err.javaClass.simpleName
                logger.e("TTS", "Failed installing voice '${voice.displayName}': $msg", err)
                _installStates.update { it + (voiceId to VoiceInstallState.Failed(msg)) }
            } finally {
                archiveFile.delete()
                stagingDir.deleteRecursively()
                activeDownloads.remove(voiceId)
            }
        }
        activeDownloads[voiceId] = job
    }

    fun cancelInstall(voiceId: String) {
        activeDownloads.remove(voiceId)?.cancel()
        _installStates.update { current ->
            if (current[voiceId] is VoiceInstallState.Downloading || current[voiceId] is VoiceInstallState.Extracting) {
                current + (voiceId to VoiceInstallState.NotInstalled)
            } else {
                current
            }
        }
    }

    fun removeVoice(voiceId: String) {
        cancelInstall(voiceId)
        scope.launch {
            if (_samplePlayingVoiceId.value == voiceId) {
                stopSample()
            }
            voiceDir(voiceId).deleteRecursively()
            _installStates.update { it + (voiceId to VoiceInstallState.NotInstalled) }
            val currentPrefs = preferencesFlow.first()
            if (currentPrefs.selectedVoiceId == voiceId) {
                val fallbackNeural = _installStates.value.entries
                    .firstOrNull { it.value is VoiceInstallState.Installed }?.key
                selectVoice(fallbackNeural ?: NarratorVoiceCatalog.SYSTEM_DEFAULT_ID)
            }
            logger.i("TTS", "Removed neural voice '$voiceId'")
        }
    }

    fun consumeSampleError() {
        _sampleError.value = null
    }

    fun playSample(voice: NarratorVoice) {
        if (_samplePlayingVoiceId.value == voice.id || _sampleLoadingVoiceId.value == voice.id) {
            stopSample()
            return
        }
        stopSample()

        activeSampleJob = scope.launch {
            _sampleError.value = null
            _sampleLoadingVoiceId.value = voice.id
            try {
                when (voice.engine) {
                    VoiceEngine.NEURAL_PIPER -> {
                        val installed = getInstalledNeuralModel(voice.id)
                        if (installed != null) {
                            playLocalNeuralSample(voice, installed)
                        } else {
                            playRemoteSampleMp3(voice)
                        }
                    }
                    VoiceEngine.ANDROID_SYSTEM -> {
                        playSystemVoiceSample(voice)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = err.localizedMessage ?: err.javaClass.simpleName
                logger.w("TTS", "Sample playback failed for '${voice.displayName}': $msg", err)
                _sampleError.value = "Could not play sample: $msg"
            } finally {
                if (_sampleLoadingVoiceId.value == voice.id) _sampleLoadingVoiceId.value = null
                if (_samplePlayingVoiceId.value == voice.id) _samplePlayingVoiceId.value = null
            }
        }
    }

    fun stopSample() {
        activeSampleJob?.cancel()
        activeSampleJob = null
        releaseSamplePlayers()
        _sampleLoadingVoiceId.value = null
        _samplePlayingVoiceId.value = null
    }

    private fun releaseSamplePlayers() {
        sampleMediaPlayer?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
        sampleMediaPlayer = null

        sampleAudioTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        sampleAudioTrack = null

        sampleSystemTts?.let { tts ->
            runCatching { tts.stop() }
            runCatching { tts.shutdown() }
        }
        sampleSystemTts = null
    }

    private suspend fun playLocalNeuralSample(
        voice: NarratorVoice,
        installed: VoiceInstallState.Installed,
    ) = withContext(Dispatchers.Default) {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = installed.modelPath,
                    tokens = installed.tokensPath,
                    dataDir = installed.dataDirPath,
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            maxNumSentences = 1,
            silenceScale = 0.2f,
        )
        val tts = OfflineTts(assetManager = null, config = config)
        try {
            val audio = tts.generate(text = voice.sampleText, sid = 0, speed = 1.0f)
            if (audio.samples.isEmpty()) throw IOException("Synthesizer produced empty sample")
            val sampleRate = audio.sampleRate.coerceAtLeast(8000)
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(4096)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            sampleAudioTrack = track
            _sampleLoadingVoiceId.value = null
            _samplePlayingVoiceId.value = voice.id
            track.play()

            val chunkSize = (sampleRate / 10).coerceAtLeast(1024)
            var offset = 0
            while (offset < audio.samples.size && isActive) {
                val count = minOf(chunkSize, audio.samples.size - offset)
                val written = track.write(audio.samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
            if (isActive) {
                runCatching { track.stop() }
            }
            runCatching { track.release() }
            sampleAudioTrack = null
        } finally {
            runCatching { tts.free() }
        }
    }

    private suspend fun playRemoteSampleMp3(voice: NarratorVoice) {
        val url = voice.sampleUrl ?: throw IOException("No sample preview URL available")
        sampleCacheDir.mkdirs()
        val cachedFile = File(sampleCacheDir, "${voice.id}.mp3")
        if (!cachedFile.exists() || cachedFile.length() == 0L) {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Could not load voice sample (HTTP ${resp.code})")
                val bytes = resp.body?.bytes() ?: throw IOException("Empty sample audio")
                cachedFile.writeBytes(bytes)
            }
        }

        suspendCancellableCoroutine<Unit> { cont ->
            val mp = MediaPlayer()
            sampleMediaPlayer = mp
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(cachedFile.absolutePath)
                mp.setOnPreparedListener { player ->
                    _sampleLoadingVoiceId.value = null
                    _samplePlayingVoiceId.value = voice.id
                    player.start()
                }
                mp.setOnCompletionListener { player ->
                    runCatching { player.release() }
                    if (sampleMediaPlayer === player) sampleMediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                }
                mp.setOnErrorListener { player, _, _ ->
                    runCatching { player.release() }
                    if (sampleMediaPlayer === player) sampleMediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                    true
                }
                cont.invokeOnCancellation {
                    runCatching { if (mp.isPlaying) mp.stop() }
                    runCatching { mp.release() }
                    if (sampleMediaPlayer === mp) sampleMediaPlayer = null
                }
                mp.prepareAsync()
            } catch (err: Throwable) {
                runCatching { mp.release() }
                if (sampleMediaPlayer === mp) sampleMediaPlayer = null
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }

    private suspend fun playSystemVoiceSample(voice: NarratorVoice) {
        suspendCancellableCoroutine<Unit> { cont ->
            val ttsRef = AtomicReference<TextToSpeech?>(null)
            val created = TextToSpeech(context) { status ->
                val engine = ttsRef.get()
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    runCatching { engine?.shutdown() }
                    if (cont.isActive) cont.resume(Unit)
                    return@TextToSpeech
                }
                sampleSystemTts = engine
                val targetName = voice.systemVoiceName
                if (!targetName.isNullOrBlank()) {
                    val match = runCatching { engine.voices }.getOrNull()?.firstOrNull { it.name == targetName }
                    if (match != null) engine.voice = match
                }
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _sampleLoadingVoiceId.value = null
                            _samplePlayingVoiceId.value = voice.id
                        }

                        override fun onDone(utteranceId: String?) {
                            runCatching { engine.shutdown() }
                            if (sampleSystemTts === engine) sampleSystemTts = null
                            if (cont.isActive) cont.resume(Unit)
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {
                            runCatching { engine.shutdown() }
                            if (sampleSystemTts === engine) sampleSystemTts = null
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            runCatching { engine.shutdown() }
                            if (sampleSystemTts === engine) sampleSystemTts = null
                            if (cont.isActive) cont.resume(Unit)
                        }
                    },
                )
                val params = Bundle()
                engine.speak(voice.sampleText, TextToSpeech.QUEUE_FLUSH, params, "sample_${voice.id}")
            }
            ttsRef.set(created)
            cont.invokeOnCancellation {
                val engine = ttsRef.getAndSet(null)
                runCatching { engine?.stop() }
                runCatching { engine?.shutdown() }
                if (sampleSystemTts === engine) sampleSystemTts = null
            }
        }
    }

    private fun discoverSystemVoices() {
        val discoveryRef = AtomicReference<TextToSpeech?>(null)
        val created = TextToSpeech(context) { status ->
            val engine = discoveryRef.get()
            try {
                if (status == TextToSpeech.SUCCESS && engine != null) {
                    val found = runCatching { engine.voices }.getOrNull()
                        .orEmpty()
                        .filter { !it.isNetworkConnectionRequired && it.locale != null }
                        .sortedWith(
                            compareByDescending<android.speech.tts.Voice> {
                                it.locale.language == Locale.getDefault().language
                            }.thenByDescending { it.quality }
                                .thenBy { it.locale.displayName }
                                .thenBy { it.name },
                        )
                        .take(12)
                        .mapIndexed { idx, v ->
                            val langLabel = v.locale.getDisplayName(Locale.getDefault())
                            val niceName = formatSystemVoiceLabel(v.name, langLabel, idx)
                            NarratorVoice(
                                id = "system:${v.name}",
                                displayName = niceName,
                                accentAndGender = langLabel,
                                description = "Built-in offline Android voice.",
                                quality = VoiceQuality.SYSTEM,
                                downloadSizeMb = 0.0,
                                downloadUrl = null,
                                sampleUrl = null,
                                sampleText = "Mythos Library is reading aloud with your device voice.",
                                engine = VoiceEngine.ANDROID_SYSTEM,
                                systemVoiceName = v.name,
                            )
                        }
                    _systemVoices.value = listOf(NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE) + found
                }
            } finally {
                runCatching { engine?.shutdown() }
            }
        }
        discoveryRef.set(created)
    }

    private fun formatSystemVoiceLabel(rawName: String, langLabel: String, idx: Int): String {
        val cleaned = rawName
            .substringBefore("-local")
            .substringBefore("-network")
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
        return if (cleaned.length in 3..26) {
            "$langLabel (${cleaned.takeLast(8).trim()})"
        } else {
            "$langLabel Voice ${idx + 1}"
        }
    }

    private fun voiceDir(voiceId: String): File = File(voicesRootDir, voiceId)

    private companion object {
        val KEY_SELECTED_VOICE_ID = stringPreferencesKey("selected_voice_id")
        val KEY_SPEED = floatPreferencesKey("narrator_speed")
        val KEY_PITCH = floatPreferencesKey("narrator_pitch")
        val KEY_AUTO_ADVANCE = booleanPreferencesKey("narrator_auto_advance")
    }
}
