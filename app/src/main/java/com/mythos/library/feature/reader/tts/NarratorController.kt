package com.mythos.library.feature.reader.tts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.OfflineTts
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.feature.reader.ReaderHelpers
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookLocations
import com.mythos.library.feature.reader.engine.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

sealed interface NarratorBookSource {
    data class Reflowable(val content: BookContent) : NarratorBookSource
    data class PlainText(val paragraphs: List<String>, val title: String) : NarratorBookSource
}

internal class PiperAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)

internal interface PiperTtsHandle {
    fun generate(
        text: String,
        sid: Int,
        speed: Float,
    ): PiperAudio

    fun free()
}

private fun defaultPiperEngineFactory(installed: VoiceInstallState.Installed): PiperTtsHandle {
    val config = TtsAudioSupport.buildPiperTtsConfig(installed)
    val tts = OfflineTts(assetManager = null, config = config)
    return object : PiperTtsHandle {
        override fun generate(
            text: String,
            sid: Int,
            speed: Float,
        ): PiperAudio {
            val audio = tts.generate(text = text, sid = sid, speed = speed)
            return PiperAudio(audio.samples, audio.sampleRate)
        }

        override fun free() {
            tts.free()
        }
    }
}

private data class PrefetchKey(
    val chapterIndex: Int,
    val passageIndex: Int,
    val voiceId: String,
    val speedBucket: Int,
)

/**
 * Coordinates audiobook narration across chapters with dual backends:
 * 1. Offline Piper neural VITS models via Sherpa-ONNX (with look-ahead passage pre-synthesis)
 * 2. Built-in Android TextToSpeech as an instant zero-download fallback
 *
 * Handles AudioFocus, headphone-unplug pausing, sleep timers, -15s/+15s seeking, chapter
 * auto-advance, and bidirectional position sync with the visual reader.
 */
class NarratorController internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val voiceRepository: VoiceModelRepository,
    private val logger: AppLogger,
    private val onSyncPosition: (positionJson: String, percent: Double, label: String, jumpReader: Boolean) -> Unit,
    private val piperEngineFactory: (VoiceInstallState.Installed) -> PiperTtsHandle,
    private val systemTtsInitializer: suspend (Context) -> TextToSpeech,
    private val cleanupScope: CoroutineScope,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        voiceRepository: VoiceModelRepository,
        logger: AppLogger,
        onSyncPosition: (positionJson: String, percent: Double, label: String, jumpReader: Boolean) -> Unit,
    ) : this(
        context = context,
        scope = scope,
        voiceRepository = voiceRepository,
        logger = logger,
        onSyncPosition = onSyncPosition,
        piperEngineFactory = ::defaultPiperEngineFactory,
        systemTtsInitializer = { ctx -> TtsAudioSupport.initSystemTextToSpeech(ctx) },
        cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private val _state = MutableStateFlow(NarratorUiState())
    val state: StateFlow<NarratorUiState> = _state.asStateFlow()

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val piperMutex = Mutex()
    private val utteranceCounter = AtomicInteger(0)

    @Volatile
    private var bookSource: NarratorBookSource? = null
    private var prefsJob: Job? = null
    private var chapterLoadJob: Job? = null
    private var playbackJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiverRegistered = false

    @Volatile
    private var released = false

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var cachedPiperVoiceId: String? = null

    @Volatile
    private var cachedPiperTts: PiperTtsHandle? = null

    @Volatile
    private var systemTts: TextToSpeech? = null

    @Volatile
    private var systemTtsReady = false

    private var prefetchedKey: PrefetchKey? = null
    private var prefetchedAudio: PiperAudio? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause()
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (_state.value.isPlaying) {
                    pause()
                }
            }
        }
    }

    init {
        prefsJob = scope.launch {
            voiceRepository.preferencesFlow.collect { prefs ->
                applyPreferences(prefs)
            }
        }
    }

    fun attachBook(
        source: NarratorBookSource,
        preserveSession: Boolean = false,
    ) {
        if (bookSource === source) return
        if (!preserveSession) {
            stopAndClose()
        }
        bookSource = source
    }

    fun detachBook() {
        stopAndClose()
        bookSource = null
    }

    internal fun hasAttachedBook(): Boolean = bookSource != null

    /**
     * Opens Audiobook Listen mode anchored at [currentLocator] (or paragraph index for TXT) and
     * optionally starts playback immediately.
     */
    fun openAtLocator(currentLocator: Locator?, startPlaying: Boolean = true) {
        if (released) return
        val source = bookSource ?: return
        chapterLoadJob?.cancel()
        _state.update {
            it.copy(
                isActive = true,
                isPreparing = true,
                errorMessage = null,
                statusText = "Loading chapter...",
            )
        }
        chapterLoadJob =
            scope.launch {
                val targetChapter =
                    when (source) {
                        is NarratorBookSource.Reflowable -> {
                            val requested = currentLocator?.chapter ?: 0
                            findFirstSpeakableChapter(source.content, requested, forward = true)
                                ?: findFirstSpeakableChapter(source.content, requested - 1, forward = false)
                        }
                        is NarratorBookSource.PlainText -> 0
                    }
                if (bookSource !== source) return@launch
                if (targetChapter == null) {
                    _state.update {
                        it.copy(
                            isActive = true,
                            isPlaying = false,
                            isPreparing = false,
                            errorMessage = "No readable text found in this book for narration.",
                            statusText = "",
                        )
                    }
                    return@launch
                }

                val loaded = loadChapterData(source, targetChapter)
                if (bookSource !== source) return@launch
                if (loaded.passages.isEmpty()) {
                    _state.update {
                        it.copy(
                            isActive = true,
                            isPlaying = false,
                            isPreparing = false,
                            errorMessage = "This chapter has no readable text.",
                            statusText = "",
                        )
                    }
                    return@launch
                }

                val startPassageIdx =
                    if (currentLocator != null && currentLocator.chapter == targetChapter) {
                        NarratorPassageExtractor.findPassageIndexForLocator(loaded.passages, currentLocator)
                    } else {
                        0
                    }

                val speed = _state.value.speed
                val timing = NarratorPassageExtractor.computeChapterTiming(loaded.passages, startPassageIdx, 0f, speed)
                _state.update {
                    it.copy(
                        isActive = true,
                        isPlaying = false,
                        isPreparing = false,
                        errorMessage = null,
                        chapterIndex = targetChapter,
                        chapterTitle = loaded.title,
                        totalChapters = loaded.totalChapters,
                        passages = loaded.passages,
                        currentPassageIndex = startPassageIdx,
                        currentPassageProgress = 0f,
                        timing = timing,
                        statusText = idleStatusText(it),
                    )
                }
                if (startPlaying) {
                    play()
                }
            }
    }

    fun togglePlayPause() {
        if (_state.value.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        if (released) return
        val current = _state.value
        if (!current.isActive || current.passages.isEmpty()) return
        if (current.isPlaying && playbackJob?.isActive == true) return

        if (!requestAudioFocus()) {
            _state.update { it.copy(errorMessage = "Could not obtain audio focus") }
            return
        }
        registerNoisyReceiver()
        _state.update { it.copy(isPlaying = true, errorMessage = null) }
        launchPlaybackLoop(current.chapterIndex, current.currentPassageIndex)
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        stopImmediateAudio()
        abandonAudioFocus()
        unregisterNoisyReceiver()
        _state.update {
            it.copy(
                isPlaying = false,
                isPreparing = false,
                statusText = idleStatusText(it),
            )
        }
    }

    fun stopAndClose() {
        chapterLoadJob?.cancel()
        chapterLoadJob = null
        pause()
        cancelSleepTimer()
        clearPrefetch()
        _state.update {
            it.copy(
                isActive = false,
                isPlaying = false,
                isPreparing = false,
                passages = emptyList(),
                currentPassageIndex = 0,
                currentPassageProgress = 0f,
                timing = ChapterTiming(0L, 0L, 0L, 0f),
                errorMessage = null,
                statusText = "",
            )
        }
    }

    fun jumpToPassage(passageIndex: Int, autoPlay: Boolean = _state.value.isPlaying) {
        val current = _state.value
        if (current.passages.isEmpty()) return
        val clamped = passageIndex.coerceIn(0, current.passages.lastIndex)
        val timing = NarratorPassageExtractor.computeChapterTiming(current.passages, clamped, 0f, current.speed)
        _state.update {
            it.copy(
                currentPassageIndex = clamped,
                currentPassageProgress = 0f,
                timing = timing,
                errorMessage = null,
            )
        }
        syncPassageToReader(current.passages[clamped], jumpReader = true)
        if (autoPlay) {
            restartPlaybackAt(current.chapterIndex, clamped)
        }
    }

    fun seekByDeltaMs(deltaMs: Long) {
        val current = _state.value
        if (current.passages.isEmpty()) return
        val targetIdx = NarratorPassageExtractor.passageIndexAfterSeekDelta(
            passages = current.passages,
            currentIndex = current.currentPassageIndex,
            progressInPassage = current.currentPassageProgress,
            deltaMs = deltaMs,
            speed = current.speed,
        )
        jumpToPassage(targetIdx, autoPlay = current.isPlaying)
    }

    fun scrubChapterFraction(fraction: Float) {
        val current = _state.value
        if (current.passages.isEmpty()) return
        val targetIdx = NarratorPassageExtractor.passageIndexForChapterFraction(
            passages = current.passages,
            fraction = fraction,
            speed = current.speed,
        )
        jumpToPassage(targetIdx, autoPlay = current.isPlaying)
    }

    fun previousChapter() {
        val source = bookSource as? NarratorBookSource.Reflowable ?: return
        val current = _state.value
        chapterLoadJob?.cancel()
        chapterLoadJob =
            scope.launch {
                val prev =
                    findFirstSpeakableChapter(source.content, current.chapterIndex - 1, forward = false)
                        ?: return@launch
                if (bookSource !== source) return@launch
                switchToChapter(source, prev, autoPlay = current.isPlaying)
            }
    }

    fun nextChapter() {
        val source = bookSource as? NarratorBookSource.Reflowable ?: return
        val current = _state.value
        chapterLoadJob?.cancel()
        chapterLoadJob =
            scope.launch {
                val next =
                    findFirstSpeakableChapter(source.content, current.chapterIndex + 1, forward = true)
                        ?: return@launch
                if (bookSource !== source) return@launch
                switchToChapter(source, next, autoPlay = current.isPlaying)
            }
    }

    fun jumpToChapter(chapterIndex: Int, anchor: String? = null) {
        val source = bookSource as? NarratorBookSource.Reflowable ?: return
        val wasPlaying = _state.value.isPlaying
        chapterLoadJob?.cancel()
        chapterLoadJob =
            scope.launch {
                val resolvedChapter =
                    findFirstSpeakableChapter(source.content, chapterIndex, forward = true)
                        ?: return@launch
                if (bookSource !== source) return@launch
                val loaded = loadChapterData(source, resolvedChapter)
                if (bookSource !== source || loaded.passages.isEmpty()) return@launch
                val anchorBlock =
                    if (resolvedChapter == chapterIndex && !anchor.isNullOrBlank()) {
                        withContext(Dispatchers.IO) { source.content.blockForAnchor(resolvedChapter, anchor) } ?: 0
                    } else {
                        0
                    }
                if (bookSource !== source) return@launch
                val startIdx =
                    NarratorPassageExtractor.findPassageIndexForLocator(
                        loaded.passages,
                        Locator(resolvedChapter, anchorBlock, 0),
                    )
                applyLoadedChapter(loaded, startIdx, autoPlay = wasPlaying)
            }
    }

    fun setSpeed(speed: Float) {
        val clamped = TtsAudioSupport.clampSpeed(speed)
        scope.launch { voiceRepository.setSpeed(clamped) }
    }

    fun setPitch(pitch: Float) {
        val clamped = TtsAudioSupport.clampPitch(pitch)
        scope.launch { voiceRepository.setPitch(clamped) }
    }

    fun setAutoAdvanceChapters(enabled: Boolean) {
        scope.launch { voiceRepository.setAutoAdvanceChapters(enabled) }
    }

    fun setSleepTimer(option: SleepTimerOption) {
        cancelSleepTimer()
        val duration = option.durationMs
        _state.update {
            it.copy(
                sleepTimer = option,
                sleepRemainingMs = duration,
            )
        }
        if (duration != null) {
            sleepTimerJob = scope.launch {
                var remaining: Long = duration
                while (remaining > 0L && isActive) {
                    delay(1_000L)
                    remaining = (remaining - 1_000L).coerceAtLeast(0L)
                    _state.update { it.copy(sleepRemainingMs = remaining) }
                }
                if (isActive) {
                    pause()
                    _state.update {
                        it.copy(
                            sleepTimer = SleepTimerOption.OFF,
                            sleepRemainingMs = null,
                            statusText = "Sleep timer ended",
                        )
                    }
                }
            }
        }
    }

    fun release() {
        released = true
        detachBook()
        prefsJob?.cancel()
        prefsJob = null
        releaseNativeTtsEngines()
    }

    private fun applyPreferences(prefs: NarratorPreferences) {
        val resolvedVoice = resolveEffectiveVoice(prefs.selectedVoiceId)
        val prev = _state.value
        val voiceChanged = prev.activeVoiceId != resolvedVoice.id
        val speedChanged = kotlin.math.abs(prev.speed - prefs.speed) > 0.01f
        val pitchChanged = kotlin.math.abs(prev.pitch - prefs.pitch) > 0.01f

        val updatedTiming = NarratorPassageExtractor.computeChapterTiming(
            passages = prev.passages,
            currentIndex = prev.currentPassageIndex,
            progressInPassage = prev.currentPassageProgress,
            speed = prefs.speed,
        )

        _state.update {
            it.copy(
                activeVoiceId = resolvedVoice.id,
                activeVoiceName = resolvedVoice.displayName,
                activeVoiceEngine = resolvedVoice.engine,
                speed = prefs.speed,
                pitch = prefs.pitch,
                autoAdvanceChapters = prefs.autoAdvanceChapters,
                timing = updatedTiming,
                statusText = if (!it.isPlaying) "${resolvedVoice.displayName} · Ready" else it.statusText,
            )
        }

        if (voiceChanged || speedChanged) {
            clearPrefetch()
        }
        if (prev.isPlaying && (voiceChanged || speedChanged || pitchChanged)) {
            playbackJob?.cancel()
            stopImmediateAudio()
            launchPlaybackLoop(prev.chapterIndex, prev.currentPassageIndex)
        }
    }

    private fun resolveEffectiveVoice(requestedId: String): NarratorVoice {
        val candidate = voiceRepository.resolveVoice(requestedId)
        if (candidate.engine == VoiceEngine.NEURAL_PIPER) {
            if (voiceRepository.getInstalledNeuralModel(candidate.id) != null) {
                return candidate
            }
            return NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE
        }
        return candidate
    }

    private suspend fun switchToChapter(
        source: NarratorBookSource,
        chapterIndex: Int,
        autoPlay: Boolean,
    ) {
        if (bookSource !== source) return
        val loaded = loadChapterData(source, chapterIndex)
        if (bookSource !== source || loaded.passages.isEmpty()) return
        applyLoadedChapter(loaded, 0, autoPlay = autoPlay)
    }

    private fun applyLoadedChapter(loaded: LoadedChapterData, startPassageIndex: Int, autoPlay: Boolean) {
        clearPrefetch()
        val safeIdx = startPassageIndex.coerceIn(0, loaded.passages.lastIndex)
        val timing = NarratorPassageExtractor.computeChapterTiming(
            passages = loaded.passages,
            currentIndex = safeIdx,
            progressInPassage = 0f,
            speed = _state.value.speed,
        )
        _state.update {
            it.copy(
                chapterIndex = loaded.chapterIndex,
                chapterTitle = loaded.title,
                totalChapters = loaded.totalChapters,
                passages = loaded.passages,
                currentPassageIndex = safeIdx,
                currentPassageProgress = 0f,
                timing = timing,
                errorMessage = null,
            )
        }
        syncPassageToReader(loaded.passages[safeIdx], jumpReader = true)
        if (autoPlay) {
            restartPlaybackAt(loaded.chapterIndex, safeIdx)
        }
    }

    private fun restartPlaybackAt(chapterIndex: Int, passageIndex: Int) {
        playbackJob?.cancel()
        stopImmediateAudio()
        if (requestAudioFocus()) {
            registerNoisyReceiver()
            _state.update { it.copy(isPlaying = true) }
            launchPlaybackLoop(chapterIndex, passageIndex)
        }
    }

    private fun launchPlaybackLoop(startChapterIndex: Int, startPassageIndex: Int) {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            var chapterIdx = startChapterIndex
            var passageIdx = startPassageIndex

            try {
                while (isActive) {
                    val current = _state.value
                    if (current.chapterIndex != chapterIdx || current.passages.isEmpty()) {
                        val source = bookSource ?: break
                        val loaded = loadChapterData(source, chapterIdx)
                        if (bookSource !== source || loaded.passages.isEmpty()) break
                        val timing = NarratorPassageExtractor.computeChapterTiming(
                            loaded.passages,
                            passageIdx.coerceIn(0, loaded.passages.lastIndex),
                            0f,
                            current.speed,
                        )
                        _state.update {
                            it.copy(
                                chapterIndex = loaded.chapterIndex,
                                chapterTitle = loaded.title,
                                totalChapters = loaded.totalChapters,
                                passages = loaded.passages,
                                currentPassageIndex = passageIdx.coerceIn(0, loaded.passages.lastIndex),
                                currentPassageProgress = 0f,
                                timing = timing,
                            )
                        }
                    }

                    val snapshot = _state.value
                    if (passageIdx !in snapshot.passages.indices) break

                    val passage = snapshot.passages[passageIdx]
                    val nextPassage = snapshot.passages.getOrNull(passageIdx + 1)

                    val timing = NarratorPassageExtractor.computeChapterTiming(
                        snapshot.passages,
                        passageIdx,
                        0f,
                        snapshot.speed,
                    )
                    _state.update {
                        it.copy(
                            currentPassageIndex = passageIdx,
                            currentPassageProgress = 0f,
                            timing = timing,
                        )
                    }
                    syncPassageToReader(passage, jumpReader = true)

                    val voice = resolveEffectiveVoice(snapshot.activeVoiceId)
                    if (voice.engine == VoiceEngine.NEURAL_PIPER) {
                        val installed = voiceRepository.getInstalledNeuralModel(voice.id)
                        if (installed != null) {
                            speakWithPiper(
                                voice = voice,
                                installed = installed,
                                chapterIdx = chapterIdx,
                                passage = passage,
                                nextPassage = nextPassage,
                                speed = snapshot.speed,
                                pitch = snapshot.pitch,
                            )
                        } else {
                            speakWithSystemTts(
                                voice = NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE,
                                passage = passage,
                                speed = snapshot.speed,
                                pitch = snapshot.pitch,
                            )
                        }
                    } else {
                        speakWithSystemTts(
                            voice = voice,
                            passage = passage,
                            speed = snapshot.speed,
                            pitch = snapshot.pitch,
                        )
                    }

                    if (!isActive) break

                    if (passageIdx + 1 < _state.value.passages.size) {
                        passageIdx += 1
                    } else {
                        // Reached the end of this chapter.
                        if (_state.value.sleepTimer == SleepTimerOption.END_OF_CHAPTER) {
                            _state.update {
                                it.copy(
                                    isPlaying = false,
                                    isPreparing = false,
                                    sleepTimer = SleepTimerOption.OFF,
                                    sleepRemainingMs = null,
                                    statusText = "Paused at end of chapter",
                                )
                            }
                            abandonAudioFocus()
                            unregisterNoisyReceiver()
                            break
                        }

                        val source = bookSource
                        if (_state.value.autoAdvanceChapters && source is NarratorBookSource.Reflowable) {
                            val nextChapter = findFirstSpeakableChapter(source.content, chapterIdx + 1, forward = true)
                            if (nextChapter != null) {
                                clearPrefetch()
                                chapterIdx = nextChapter
                                passageIdx = 0
                                continue
                            }
                        }

                        // Reached the end of the book.
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isPreparing = false,
                                currentPassageProgress = 1f,
                                timing = NarratorPassageExtractor.computeChapterTiming(
                                    it.passages,
                                    it.passages.lastIndex.coerceAtLeast(0),
                                    1f,
                                    it.speed,
                                ),
                                statusText = "Finished",
                            )
                        }
                        abandonAudioFocus()
                        unregisterNoisyReceiver()
                        break
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = err.shortMessage()
                logger.e("TTS", "Narration playback failed: $msg", err)
                abandonAudioFocus()
                unregisterNoisyReceiver()
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isPreparing = false,
                        errorMessage = "Narration error: $msg",
                        statusText = "Paused",
                    )
                }
            }
        }
    }

    private suspend fun speakWithPiper(
        voice: NarratorVoice,
        installed: VoiceInstallState.Installed,
        chapterIdx: Int,
        passage: NarratorPassage,
        nextPassage: NarratorPassage?,
        speed: Float,
        pitch: Float,
    ) = coroutineScope {
        val speedBucket = (speed * 100f).toInt()
        val key = PrefetchKey(chapterIdx, passage.index, voice.id, speedBucket)

        val audio: PiperAudio =
            if (prefetchedKey == key && prefetchedAudio != null) {
                val hit = prefetchedAudio!!
                prefetchedKey = null
                prefetchedAudio = null
                hit
            } else {
                _state.update {
                    it.copy(
                        isPreparing = true,
                        statusText = "Synthesizing passage...",
                    )
                }
                generateWithPiper(
                    voiceId = voice.id,
                    installed = installed,
                    text = passage.text,
                    speed = speed,
                )
            }

        if (audio.samples.isEmpty()) return@coroutineScope

        // Pre-synthesize the next passage in parallel while the current passage plays.
        var prefetchJob: Deferred<Pair<PrefetchKey, PiperAudio>?>? = null
        if (nextPassage != null) {
            val nextKey = PrefetchKey(chapterIdx, nextPassage.index, voice.id, speedBucket)
            _state.update {
                it.copy(
                    isPreparing = false,
                    statusText = "Preparing next passage...",
                )
            }
            prefetchJob =
                async(Dispatchers.Default) {
                    try {
                        val nextAudio =
                            generateWithPiper(
                                voiceId = voice.id,
                                installed = installed,
                                text = nextPassage.text,
                                speed = speed,
                            )
                        nextKey to nextAudio
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
        } else {
            _state.update {
                it.copy(
                    isPreparing = false,
                    statusText = "${voice.displayName} · Offline",
                )
            }
        }

        try {
            playPcmSamples(
                samples = audio.samples,
                sampleRate = audio.sampleRate.coerceAtLeast(8000),
                pitch = pitch,
                onProgress = { progress ->
                    val cur = _state.value
                    val readyStatus = if (prefetchJob?.isCompleted == true) {
                        "${voice.displayName} · Offline"
                    } else {
                        cur.statusText
                    }
                    _state.update {
                        it.copy(
                            currentPassageProgress = progress,
                            timing = NarratorPassageExtractor.computeChapterTiming(
                                it.passages,
                                it.currentPassageIndex,
                                progress,
                                it.speed,
                            ),
                            statusText = readyStatus,
                        )
                    }
                },
            )
            // Harvest pre-synthesized next passage if ready (or quickly finish awaiting it).
            if (prefetchJob != null && isActive) {
                val result = prefetchJob.await()
                if (result != null) {
                    prefetchedKey = result.first
                    prefetchedAudio = result.second
                }
            }
        } catch (ce: CancellationException) {
            prefetchJob?.cancel()
            throw ce
        }
    }

    private suspend fun playPcmSamples(
        samples: FloatArray,
        sampleRate: Int,
        pitch: Float,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val track = TtsAudioSupport.createFloatPcmAudioTrack(sampleRate, pitch)
        activeAudioTrack = track
        try {
            track.play()
            val chunkSize = (sampleRate / 12).coerceAtLeast(1024)
            var offset = 0
            var lastUiUpdateMs = 0L
            while (offset < samples.size && isActive) {
                val count = minOf(chunkSize, samples.size - offset)
                val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                val now = System.currentTimeMillis()
                if (now - lastUiUpdateMs >= 200L || offset >= samples.size) {
                    lastUiUpdateMs = now
                    onProgress((offset.toFloat() / samples.size.toFloat()).coerceIn(0f, 1f))
                }
            }
            if (isActive) {
                // Brief natural breath between paragraphs
                delay(140L)
            }
        } finally {
            TtsAudioSupport.stopAndReleaseAudioTrack(track)
            if (activeAudioTrack === track) activeAudioTrack = null
        }
    }

    private suspend fun generateWithPiper(
        voiceId: String,
        installed: VoiceInstallState.Installed,
        text: String,
        speed: Float,
    ): PiperAudio =
        withContext(Dispatchers.Default) {
            piperMutex.withLock {
                if (released) throw CancellationException("NarratorController released")
                coroutineContext.ensureActive()
                val tts = ensurePiperTtsLocked(voiceId, installed)
                tts.generate(text = text, sid = 0, speed = speed)
            }
        }

    private fun ensurePiperTtsLocked(
        voiceId: String,
        installed: VoiceInstallState.Installed,
    ): PiperTtsHandle {
        val existing = cachedPiperTts
        if (existing != null && cachedPiperVoiceId == voiceId) {
            return existing
        }
        existing?.let { old -> runCatching { old.free() } }
        cachedPiperTts = null
        cachedPiperVoiceId = null

        val created = piperEngineFactory(installed)
        cachedPiperTts = created
        cachedPiperVoiceId = voiceId
        return created
    }

    private suspend fun speakWithSystemTts(
        voice: NarratorVoice,
        passage: NarratorPassage,
        speed: Float,
        pitch: Float,
    ) = coroutineScope {
        _state.update {
            it.copy(
                isPreparing = !systemTtsReady,
                statusText = if (systemTtsReady) "${voice.displayName} · Device" else "Starting device voice...",
            )
        }
        val engine = ensureSystemTts()
        _state.update {
            it.copy(
                isPreparing = false,
                statusText = "${voice.displayName} · Device",
            )
        }

        TtsAudioSupport.applySystemVoice(engine, voice.systemVoiceName)
        engine.setSpeechRate(TtsAudioSupport.clampSpeed(speed))
        engine.setPitch(TtsAudioSupport.clampPitch(pitch))

        val expectedMs = NarratorPassageExtractor.estimatePassageDurationMs(passage.wordCount, speed)
        val tickerJob = launch {
            val startedAt = System.currentTimeMillis()
            while (isActive) {
                delay(250L)
                val frac = ((System.currentTimeMillis() - startedAt).toFloat() / expectedMs.toFloat())
                    .coerceIn(0f, 0.96f)
                _state.update {
                    it.copy(
                        currentPassageProgress = frac,
                        timing = NarratorPassageExtractor.computeChapterTiming(
                            it.passages,
                            it.currentPassageIndex,
                            frac,
                            it.speed,
                        ),
                    )
                }
            }
        }

        try {
            val uttId = "mythos_utt_${utteranceCounter.incrementAndGet()}"
            suspendCancellableCoroutine<Unit> { cont ->
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                        }
                    },
                )
                cont.invokeOnCancellation {
                    runCatching { engine.stop() }
                }
                val params = Bundle()
                val result = engine.speak(passage.text, TextToSpeech.QUEUE_FLUSH, params, uttId)
                if (result != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resume(Unit)
                }
            }
        } finally {
            tickerJob.cancel()
        }
    }

    private suspend fun ensureSystemTts(): TextToSpeech {
        val existing = systemTts
        if (existing != null && systemTtsReady) return existing
        val created = systemTtsInitializer(context)
        if (released) {
            runCatching { created.shutdown() }
            throw CancellationException("NarratorController released")
        }
        systemTts = created
        systemTtsReady = true
        return created
    }

    private fun stopImmediateAudio() {
        activeAudioTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        systemTts?.let { tts ->
            runCatching { tts.stop() }
        }
    }

    private fun releaseNativeTtsEngines() {
        stopImmediateAudio()
        cleanupScope.launch {
            piperMutex.withLock {
                cachedPiperTts?.let { tts -> runCatching { tts.free() } }
                cachedPiperTts = null
                cachedPiperVoiceId = null
            }
        }

        systemTts?.let { tts -> runCatching { tts.shutdown() } }
        systemTts = null
        systemTtsReady = false
    }

    private fun clearPrefetch() {
        prefetchedKey = null
        prefetchedAudio = null
    }

    private fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    private fun syncPassageToReader(passage: NarratorPassage, jumpReader: Boolean) {
        when (val source = bookSource) {
            is NarratorBookSource.Reflowable -> {
                val locator = NarratorPassageExtractor.locatorForPassage(passage)
                val posJson = BookLocations.encodePosition(source.content, locator)
                val fraction = source.content.fractionOf(locator).coerceIn(0.0, 1.0)
                val label = BookLocations.labelFor(source.content, locator)
                onSyncPosition(posJson, fraction * 100.0, label, jumpReader)
            }
            is NarratorBookSource.PlainText -> {
                val total = source.paragraphs.size.coerceAtLeast(1)
                val paraIdx = passage.blockIndex.coerceIn(0, total - 1)
                val fraction = if (total > 1) paraIdx.toDouble() / (total - 1) else 1.0
                val posJson = ReaderHelpers.encodeTxtPosition(paraIdx, fraction)
                onSyncPosition(posJson, fraction * 100.0, "Para ${paraIdx + 1} / $total", jumpReader)
            }
            null -> Unit
        }
    }

    private suspend fun findFirstSpeakableChapter(
        content: BookContent,
        startIndex: Int,
        forward: Boolean,
    ): Int? = withContext(Dispatchers.IO) {
        if (content.chapters.isEmpty()) return@withContext null
        val range = if (forward) {
            startIndex.coerceAtLeast(0)..content.chapters.lastIndex
        } else {
            startIndex.coerceAtMost(content.chapters.lastIndex) downTo 0
        }
        for (idx in range) {
            val passages = NarratorPassageExtractor.extractChapterPassages(content, idx)
            if (passages.isNotEmpty()) return@withContext idx
        }
        null
    }

    private suspend fun loadChapterData(source: NarratorBookSource, chapterIndex: Int): LoadedChapterData =
        withContext(Dispatchers.IO) {
            when (source) {
                is NarratorBookSource.Reflowable -> {
                    val safeIdx = chapterIndex.coerceIn(0, (source.content.chapters.size - 1).coerceAtLeast(0))
                    val passages = NarratorPassageExtractor.extractChapterPassages(source.content, safeIdx)
                    val title = BookLocations.labelFor(source.content, Locator(safeIdx, 0, 0))
                    LoadedChapterData(
                        chapterIndex = safeIdx,
                        title = title,
                        totalChapters = source.content.chapters.size,
                        passages = passages,
                    )
                }
                is NarratorBookSource.PlainText -> {
                    val passages = NarratorPassageExtractor.extractFromTxtParagraphs(source.paragraphs)
                    LoadedChapterData(
                        chapterIndex = 0,
                        title = source.title,
                        totalChapters = 1,
                        passages = passages,
                    )
                }
            }
        }

    internal var audioFocusHeld: Boolean = false
        private set

    internal val isNoisyReceiverRegistered: Boolean
        get() = noisyReceiverRegistered

    private fun requestAudioFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(TtsAudioSupport.speechAudioAttributes())
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
            .also { focusRequest = it }
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) audioFocusHeld = true
        return granted
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusHeld = false
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                context,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { context.unregisterReceiver(noisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun idleStatusText(state: NarratorUiState): String =
        if (state.activeVoiceEngine == VoiceEngine.NEURAL_PIPER) {
            "${state.activeVoiceName} · Offline"
        } else {
            "${state.activeVoiceName} · Device"
        }

    private data class LoadedChapterData(
        val chapterIndex: Int,
        val title: String,
        val totalChapters: Int,
        val passages: List<NarratorPassage>,
    )
}
