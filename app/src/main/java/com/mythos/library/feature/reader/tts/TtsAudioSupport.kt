package com.mythos.library.feature.reader.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.speech.tts.TextToSpeech
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Shared Sherpa-ONNX, PCM AudioTrack, and Android TextToSpeech helpers reused across
 * [VoiceModelRepository] (voice samples/discovery) and [NarratorController] (audiobook playback).
 */
internal object TtsAudioSupport {
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.5f
    const val MIN_PITCH = 0.75f
    const val MAX_PITCH = 1.5f

    fun clampSpeed(speed: Float): Float = speed.coerceIn(MIN_SPEED, MAX_SPEED)

    fun clampPitch(pitch: Float): Float = pitch.coerceIn(MIN_PITCH, MAX_PITCH)

    fun buildPiperTtsConfig(installed: VoiceInstallState.Installed): OfflineTtsConfig =
        OfflineTtsConfig(
            model =
                OfflineTtsModelConfig(
                    vits =
                        OfflineTtsVitsModelConfig(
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

    fun speechAudioAttributes(): AudioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    fun createFloatPcmAudioTrack(
        sampleRate: Int,
        pitch: Float = 1.0f,
    ): AudioTrack {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val minBuf =
            AudioTrack
                .getMinBufferSize(
                    safeRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                ).coerceAtLeast(4096)

        return AudioTrack
            .Builder()
            .setAudioAttributes(speechAudioAttributes())
            .setAudioFormat(
                AudioFormat
                    .Builder()
                    .setSampleRate(safeRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            ).setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { track ->
                if (abs(pitch - 1.0f) > 0.02f) {
                    runCatching {
                        track.playbackParams = PlaybackParams().setPitch(clampPitch(pitch))
                    }
                }
            }
    }

    fun stopAndReleaseAudioTrack(track: AudioTrack?) {
        if (track == null) return
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    fun applySystemVoice(
        engine: TextToSpeech,
        voiceName: String?,
    ) {
        if (voiceName.isNullOrBlank()) return
        val matched = runCatching { engine.voices }.getOrNull()?.firstOrNull { it.name == voiceName }
        if (matched != null) {
            engine.voice = matched
        }
    }

    /**
     * Race-safe Android [TextToSpeech] initializer. Handles both asynchronous and synchronous
     * [TextToSpeech.OnInitListener] callbacks without leaking an un-shutdown engine on failure
     * or coroutine cancellation.
     */
    suspend fun initSystemTextToSpeech(
        context: Context,
        createEngine: (Context, TextToSpeech.OnInitListener) -> TextToSpeech = ::TextToSpeech,
    ): TextToSpeech =
        suspendCancellableCoroutine { cont ->
            val lock = Any()
            var engine: TextToSpeech? = null
            var initStatus: Int? = null
            var completed = false

            fun tryComplete() {
                val targetEngine: TextToSpeech
                val status: Int
                synchronized(lock) {
                    if (completed) return
                    val e = engine ?: return
                    val s = initStatus ?: return
                    completed = true
                    targetEngine = e
                    status = s
                }
                if (status == TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resume(targetEngine)
                } else {
                    runCatching { targetEngine.shutdown() }
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IOException("Android Text-to-Speech engine unavailable on this device"),
                        )
                    }
                }
            }

            val created =
                createEngine(context) { status ->
                    synchronized(lock) {
                        initStatus = status
                    }
                    tryComplete()
                }
            synchronized(lock) {
                engine = created
            }
            tryComplete()

            cont.invokeOnCancellation {
                val toShutdown =
                    synchronized(lock) {
                        if (completed) {
                            null
                        } else {
                            completed = true
                            engine
                        }
                    }
                runCatching { toShutdown?.shutdown() }
            }
        }
}
