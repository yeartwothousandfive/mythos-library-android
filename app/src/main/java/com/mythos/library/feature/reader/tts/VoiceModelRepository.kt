package com.mythos.library.feature.reader.tts

import android.content.Context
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
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.common.toHexString
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.StorageClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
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
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val Context.narratorDataStore: DataStore<Preferences> by preferencesDataStore(name = "mythos_narrator_prefs")

@Singleton
class VoiceModelRepository internal constructor(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val logger: AppLogger,
    private val prefsDataStore: DataStore<Preferences>,
    discoverSystemVoicesOnInit: Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @StorageClient httpClient: OkHttpClient,
        logger: AppLogger,
    ) : this(
        context = context,
        httpClient = httpClient,
        logger = logger,
        prefsDataStore = context.narratorDataStore,
        discoverSystemVoicesOnInit = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val voicesRootDir = File(context.filesDir, "tts_voices")
    private val sampleCacheDir = File(context.cacheDir, "tts_samples")

    private val activeDownloads = ConcurrentHashMap<String, Job>()
    private var activeSampleJob: Job? = null

    private val _installStates = MutableStateFlow<Map<String, VoiceInstallState>>(emptyMap())
    val installStates: StateFlow<Map<String, VoiceInstallState>> = _installStates.asStateFlow()

    private val _systemVoices =
        MutableStateFlow<List<NarratorVoice>>(listOf(NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE))
    val systemVoices: StateFlow<List<NarratorVoice>> = _systemVoices.asStateFlow()

    private val _samplePlayingVoiceId = MutableStateFlow<String?>(null)
    val samplePlayingVoiceId: StateFlow<String?> = _samplePlayingVoiceId.asStateFlow()

    private val _sampleLoadingVoiceId = MutableStateFlow<String?>(null)
    val sampleLoadingVoiceId: StateFlow<String?> = _sampleLoadingVoiceId.asStateFlow()

    private val _sampleError = MutableStateFlow<String?>(null)
    val sampleError: StateFlow<String?> = _sampleError.asStateFlow()

    val preferencesFlow: Flow<NarratorPreferences> =
        prefsDataStore.data.map { prefs ->
            NarratorPreferences(
                selectedVoiceId = prefs[KEY_SELECTED_VOICE_ID] ?: NarratorVoiceCatalog.SYSTEM_DEFAULT_ID,
                speed = TtsAudioSupport.clampSpeed(prefs[KEY_SPEED] ?: 1.0f),
                pitch = TtsAudioSupport.clampPitch(prefs[KEY_PITCH] ?: 1.0f),
                autoAdvanceChapters = prefs[KEY_AUTO_ADVANCE] ?: true,
            )
        }

    init {
        scope.launch {
            refreshInstalledModels()
        }
        if (discoverSystemVoicesOnInit) {
            scope.launch {
                discoverSystemVoices()
            }
        }
    }

    fun refreshInstalledModels() {
        val states =
            buildMap {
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
        if (!NarratorVoiceCatalog.isSafeVoiceId(voiceId)) return null
        val cached = _installStates.value[voiceId] as? VoiceInstallState.Installed
        if (cached != null && File(cached.modelPath).exists()) return cached
        val inspected = VoiceArchiveExtractor.inspectInstalledDir(voiceDir(voiceId)) ?: return null
        val installed =
            VoiceInstallState.Installed(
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
        prefsDataStore.edit { prefs ->
            prefs[KEY_SELECTED_VOICE_ID] = voiceId
        }
    }

    suspend fun setSpeed(speed: Float) {
        val clamped = TtsAudioSupport.clampSpeed(speed)
        prefsDataStore.edit { prefs ->
            prefs[KEY_SPEED] = clamped
        }
    }

    suspend fun setPitch(pitch: Float) {
        val clamped = TtsAudioSupport.clampPitch(pitch)
        prefsDataStore.edit { prefs ->
            prefs[KEY_PITCH] = clamped
        }
    }

    suspend fun setAutoAdvanceChapters(enabled: Boolean) {
        prefsDataStore.edit { prefs ->
            prefs[KEY_AUTO_ADVANCE] = enabled
        }
    }

    fun installVoice(voiceId: String) {
        if (!NarratorVoiceCatalog.isSafeVoiceId(voiceId)) {
            logger.w("TTS", "Rejected install request for unsafe voiceId")
            return
        }
        val voice = NarratorVoiceCatalog.findNeuralById(voiceId) ?: return
        val downloadUrl = voice.downloadUrl ?: return
        if (!NarratorVoiceCatalog.isAllowedDownloadUrl(downloadUrl)) {
            logger.e("TTS", "Rejected voice download URL outside allowed HTTPS host for '${voice.id}'")
            _installStates.update { it + (voiceId to VoiceInstallState.Failed("Voice download URL is not trusted.")) }
            return
        }
        val expectedSha256 = voice.sha256
        if (expectedSha256.isNullOrBlank()) {
            logger.e("TTS", "Refusing to download unverified voice '${voice.id}' (missing pinned SHA-256)")
            _installStates.update {
                it + (voiceId to VoiceInstallState.Failed("Voice model is missing a verified checksum."))
            }
            return
        }

        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                val archiveFile = File(voicesRootDir, ".download_$voiceId.tar.bz2")
                val stagingDir = File(voicesRootDir, ".staging_$voiceId")
                val finalDir = voiceDir(voiceId)
                try {
                    voicesRootDir.mkdirs()
                    _installStates.update {
                        it + (voiceId to VoiceInstallState.Downloading(0f, 0L, 0L))
                    }
                    logger.i("TTS", "Downloading neural voice '${voice.displayName}' from $downloadUrl")

                    val request =
                        Request
                            .Builder()
                            .url(downloadUrl)
                            .get()
                            .build()
                    val call = httpClient.newCall(request)
                    val cancelHandle =
                        currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                            if (cause is CancellationException) call.cancel()
                        }
                    val digest = MessageDigest.getInstance("SHA-256")
                    try {
                        call.execute().use { response ->
                            if (!response.request.url.isHttps) {
                                throw SecurityException("Voice download redirected off HTTPS")
                            }
                            if (!response.isSuccessful) {
                                throw IOException("Voice download failed (HTTP ${response.code})")
                            }
                            val body = response.body ?: throw IOException("Empty voice download response")
                            val totalBytes = body.contentLength()
                            if (totalBytes > MAX_VOICE_ARCHIVE_BYTES) {
                                throw IOException(
                                    "Voice archive exceeds safety size limit ($MAX_VOICE_ARCHIVE_BYTES bytes)",
                                )
                            }
                            var bytesRead = 0L
                            var lastReportMs = 0L
                            val buf = ByteArray(16 * 1024)

                            archiveFile.outputStream().use { out ->
                                body.byteStream().use { input ->
                                    while (true) {
                                        if (!isActive) throw CancellationException("Download cancelled")
                                        val read = input.read(buf)
                                        if (read <= 0) break
                                        bytesRead += read
                                        if (bytesRead > MAX_VOICE_ARCHIVE_BYTES) {
                                            throw IOException(
                                                "Voice archive exceeded safety size limit ($MAX_VOICE_ARCHIVE_BYTES bytes)",
                                            )
                                        }
                                        out.write(buf, 0, read)
                                        digest.update(buf, 0, read)
                                        val now = System.currentTimeMillis()
                                        if (now - lastReportMs >= 120L ||
                                            (totalBytes > 0L && bytesRead >= totalBytes)
                                        ) {
                                            lastReportMs = now
                                            val progress =
                                                if (totalBytes > 0L) {
                                                    (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                                } else {
                                                    0f
                                                }
                                            _installStates.update {
                                                it +
                                                    (
                                                        voiceId to
                                                            VoiceInstallState.Downloading(
                                                                progress,
                                                                bytesRead,
                                                                totalBytes,
                                                            )
                                                    )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        cancelHandle?.dispose()
                    }

                    val actualSha256 = digest.digest().toHexString()
                    if (!NarratorVoiceCatalog.verifyArchiveSha256(actualSha256, expectedSha256)) {
                        throw SecurityException("Voice archive checksum mismatch for '${voice.displayName}'.")
                    }

                    _installStates.update { it + (voiceId to VoiceInstallState.Extracting) }
                    logger.i("TTS", "Extracting verified neural voice '${voice.displayName}'")

                    val extracted =
                        archiveFile.inputStream().use { stream ->
                            VoiceArchiveExtractor.extractTarBz2(stream, stagingDir)
                        }

                    if (finalDir.exists()) finalDir.deleteRecursively()
                    if (!stagingDir.renameTo(finalDir)) {
                        stagingDir.copyRecursively(finalDir, overwrite = true)
                        stagingDir.deleteRecursively()
                    }
                    val finalInspected =
                        VoiceArchiveExtractor.inspectInstalledDir(finalDir)
                            ?: throw IOException("Extracted voice files failed validation")

                    val installedState =
                        VoiceInstallState.Installed(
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
                    val msg = err.shortMessage()
                    logger.e("TTS", "Failed installing voice '${voice.displayName}': $msg", err)
                    _installStates.update { it + (voiceId to VoiceInstallState.Failed(msg)) }
                } finally {
                    archiveFile.delete()
                    stagingDir.deleteRecursively()
                    activeDownloads.remove(voiceId, job)
                }
            }

        val existing = activeDownloads.putIfAbsent(voiceId, job)
        if (existing != null) {
            if (existing.isActive || !activeDownloads.replace(voiceId, existing, job)) {
                job.cancel()
                return
            }
        }
        job.start()
    }

    fun cancelInstall(voiceId: String) {
        cancelInstallJob(voiceId)
    }

    private fun cancelInstallJob(voiceId: String): Job? {
        val job = activeDownloads.remove(voiceId)
        job?.cancel()
        _installStates.update { current ->
            if (current[voiceId] is VoiceInstallState.Downloading ||
                current[voiceId] is VoiceInstallState.Extracting
            ) {
                current + (voiceId to VoiceInstallState.NotInstalled)
            } else {
                current
            }
        }
        return job
    }

    fun removeVoice(voiceId: String) {
        if (!NarratorVoiceCatalog.isSafeVoiceId(voiceId)) {
            logger.w("TTS", "Rejected removeVoice request for unsafe voiceId")
            return
        }
        val targetDir =
            runCatching { voiceDir(voiceId) }.getOrElse { err ->
                logger.w("TTS", "Rejected removeVoice path: ${err.shortMessage()}")
                return
            }
        val cancelledJob = cancelInstallJob(voiceId)
        scope.launch {
            cancelledJob?.join()
            if (_samplePlayingVoiceId.value == voiceId) {
                stopSample()
            }
            targetDir.deleteRecursively()
            _installStates.update { it + (voiceId to VoiceInstallState.NotInstalled) }
            val currentPrefs = preferencesFlow.first()
            if (currentPrefs.selectedVoiceId == voiceId) {
                val fallbackNeural =
                    _installStates.value.entries
                        .firstOrNull { it.value is VoiceInstallState.Installed }
                        ?.key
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
        val previousJob = activeSampleJob
        previousJob?.cancel()
        activeSampleJob = null
        _sampleLoadingVoiceId.value = null
        _samplePlayingVoiceId.value = null

        activeSampleJob =
            scope.launch {
                // Wait for any previous sample coroutine to run its own finally/release block cleanly.
                previousJob?.join()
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
                    val msg = err.shortMessage()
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
        _sampleLoadingVoiceId.value = null
        _samplePlayingVoiceId.value = null
    }

    private suspend fun playLocalNeuralSample(
        voice: NarratorVoice,
        installed: VoiceInstallState.Installed,
    ) = withContext(Dispatchers.Default) {
        val tts = OfflineTts(assetManager = null, config = TtsAudioSupport.buildPiperTtsConfig(installed))
        try {
            val audio = tts.generate(text = voice.sampleText, sid = 0, speed = 1.0f)
            if (audio.samples.isEmpty()) throw IOException("Synthesizer produced empty sample")
            val sampleRate = audio.sampleRate.coerceAtLeast(8000)
            val track = TtsAudioSupport.createFloatPcmAudioTrack(sampleRate)
            _sampleLoadingVoiceId.value = null
            _samplePlayingVoiceId.value = voice.id
            try {
                track.play()
                val chunkSize = (sampleRate / 10).coerceAtLeast(1024)
                var offset = 0
                while (offset < audio.samples.size && isActive) {
                    val count = minOf(chunkSize, audio.samples.size - offset)
                    val written = track.write(audio.samples, offset, count, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            } finally {
                TtsAudioSupport.stopAndReleaseAudioTrack(track)
            }
        } finally {
            runCatching { tts.free() }
        }
    }

    private suspend fun playRemoteSampleMp3(voice: NarratorVoice) {
        if (!NarratorVoiceCatalog.isSafeVoiceId(voice.id)) {
            throw SecurityException("Invalid voice ID")
        }
        val url = voice.sampleUrl ?: throw IOException("No sample preview URL available")
        if (!NarratorVoiceCatalog.isAllowedSampleUrl(url)) {
            throw SecurityException("Voice sample URL is outside the allowed HTTPS host")
        }
        sampleCacheDir.mkdirs()
        val cachedFile = File(sampleCacheDir, "${voice.id}.mp3")
        if (!cachedFile.exists() || cachedFile.length() == 0L) {
            val tmpFile = File(sampleCacheDir, "${voice.id}.mp3.tmp")
            val req =
                Request
                    .Builder()
                    .url(url)
                    .get()
                    .build()
            val call = httpClient.newCall(req)
            val cancelHandle =
                currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                    if (cause is CancellationException) call.cancel()
                }
            try {
                call.execute().use { resp ->
                    if (!resp.request.url.isHttps) {
                        throw SecurityException("Voice sample redirected off HTTPS")
                    }
                    if (!resp.isSuccessful) throw IOException("Could not load voice sample (HTTP ${resp.code})")
                    val body = resp.body ?: throw IOException("Empty sample audio")
                    val contentLen = body.contentLength()
                    if (contentLen > MAX_SAMPLE_MP3_BYTES) {
                        throw IOException("Voice sample exceeds safety size limit ($MAX_SAMPLE_MP3_BYTES bytes)")
                    }
                    body.byteStream().use { input ->
                        tmpFile.outputStream().use { output ->
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                if (!currentCoroutineContext().isActive) {
                                    throw CancellationException(
                                        "Sample download cancelled",
                                    )
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_SAMPLE_MP3_BYTES) {
                                    throw IOException(
                                        "Voice sample exceeded safety size limit ($MAX_SAMPLE_MP3_BYTES bytes)",
                                    )
                                }
                                output.write(buf, 0, read)
                            }
                        }
                    }
                }
                if (tmpFile.length() <= 0L) throw IOException("Empty sample audio")
                if (cachedFile.exists()) cachedFile.delete()
                if (!tmpFile.renameTo(cachedFile)) {
                    tmpFile.copyTo(cachedFile, overwrite = true)
                    tmpFile.delete()
                }
            } catch (err: Throwable) {
                tmpFile.delete()
                throw err
            } finally {
                cancelHandle?.dispose()
            }
        }

        suspendCancellableCoroutine<Unit> { cont ->
            val mp = MediaPlayer()
            val released = AtomicBoolean(false)

            fun releasePlayer() {
                if (released.compareAndSet(false, true)) {
                    runCatching { if (mp.isPlaying) mp.stop() }
                    runCatching { mp.release() }
                }
            }
            try {
                mp.setAudioAttributes(TtsAudioSupport.speechAudioAttributes())
                mp.setDataSource(cachedFile.absolutePath)
                mp.setOnPreparedListener { player ->
                    if (!cont.isActive || released.get()) {
                        releasePlayer()
                        return@setOnPreparedListener
                    }
                    _sampleLoadingVoiceId.value = null
                    _samplePlayingVoiceId.value = voice.id
                    player.start()
                }
                mp.setOnCompletionListener {
                    releasePlayer()
                    if (cont.isActive) cont.resume(Unit)
                }
                mp.setOnErrorListener { _, what, extra ->
                    releasePlayer()
                    if (cont.isActive) {
                        cont.resumeWithException(IOException("Audio player error (what=$what, extra=$extra)"))
                    }
                    true
                }
                cont.invokeOnCancellation {
                    releasePlayer()
                }
                mp.prepareAsync()
            } catch (err: Throwable) {
                releasePlayer()
                if (cont.isActive) cont.resumeWithException(err)
            }
        }
    }

    private suspend fun playSystemVoiceSample(voice: NarratorVoice) {
        val engine = TtsAudioSupport.initSystemTextToSpeech(context)
        try {
            TtsAudioSupport.applySystemVoice(engine, voice.systemVoiceName)
            suspendCancellableCoroutine<Unit> { cont ->
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _sampleLoadingVoiceId.value = null
                            _samplePlayingVoiceId.value = voice.id
                        }

                        override fun onDone(utteranceId: String?) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(
                            utteranceId: String?,
                            errorCode: Int,
                        ) {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    },
                )
                cont.invokeOnCancellation {
                    runCatching { engine.stop() }
                }
                val result =
                    engine.speak(
                        voice.sampleText,
                        TextToSpeech.QUEUE_FLUSH,
                        Bundle(),
                        "sample_${voice.id}",
                    )
                if (result != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resume(Unit)
                }
            }
        } finally {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    private suspend fun discoverSystemVoices() {
        val engine = runCatching { TtsAudioSupport.initSystemTextToSpeech(context) }.getOrNull() ?: return
        try {
            val found =
                runCatching { engine.voices }
                    .getOrNull()
                    .orEmpty()
                    .filter { !it.isNetworkConnectionRequired && it.locale != null }
                    .sortedWith(
                        compareByDescending<android.speech.tts.Voice> {
                            it.locale.language == Locale.getDefault().language
                        }.thenByDescending { it.quality }
                            .thenBy { it.locale.displayName }
                            .thenBy { it.name },
                    ).take(12)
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
        } finally {
            runCatching { engine.shutdown() }
        }
    }

    private fun formatSystemVoiceLabel(
        rawName: String,
        langLabel: String,
        idx: Int,
    ): String {
        val cleaned =
            rawName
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

    internal fun voiceDir(voiceId: String): File {
        require(NarratorVoiceCatalog.isSafeVoiceId(voiceId)) { "Unsafe voice ID" }
        val rootCanonical = voicesRootDir.canonicalFile
        val candidate = File(rootCanonical, voiceId).canonicalFile
        if (candidate.parentFile != rootCanonical) {
            throw SecurityException("Voice directory escapes voices root")
        }
        return candidate
    }

    private companion object {
        const val MAX_VOICE_ARCHIVE_BYTES = 200L * 1024L * 1024L
        const val MAX_SAMPLE_MP3_BYTES = 10L * 1024L * 1024L
        val KEY_SELECTED_VOICE_ID = stringPreferencesKey("selected_voice_id")
        val KEY_SPEED = floatPreferencesKey("narrator_speed")
        val KEY_PITCH = floatPreferencesKey("narrator_pitch")
        val KEY_AUTO_ADVANCE = booleanPreferencesKey("narrator_auto_advance")
    }
}
