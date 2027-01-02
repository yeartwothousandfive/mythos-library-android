package com.mythos.library.feature.reader.tts

import java.net.URI

enum class VoiceQuality(
    val badge: String,
) {
    MEDIUM("GOOD"),
    HIGH("HIGH"),
    SYSTEM("DEVICE"),
}

enum class VoiceEngine {
    NEURAL_PIPER,
    ANDROID_SYSTEM,
}

data class NarratorVoice(
    val id: String,
    val displayName: String,
    val accentAndGender: String,
    val description: String,
    val quality: VoiceQuality,
    val downloadSizeMb: Double,
    val downloadUrl: String?,
    val sampleUrl: String?,
    val sampleText: String,
    val engine: VoiceEngine,
    val systemVoiceName: String? = null,
    val sha256: String? = null,
)

/**
 * Curated offline neural narrator voices powered by Piper VITS models (via Sherpa-ONNX).
 * Models are downloaded on demand from the official k2-fsa/sherpa-onnx release channel so the
 * base APK stays lean while enabling fully offline audiobook narration.
 */
object NarratorVoiceCatalog {
    const val SYSTEM_DEFAULT_ID = "system:default"

    private const val ALLOWED_MODEL_HOST = "github.com"
    private const val ALLOWED_MODEL_PATH_PREFIX = "/k2-fsa/sherpa-onnx/releases/download/tts-models/"
    private const val ALLOWED_SAMPLE_HOST = "rhasspy.github.io"
    private const val ALLOWED_SAMPLE_PATH_PREFIX = "/piper-samples/samples/"

    private const val MODEL_BASE_URL =
        "https://$ALLOWED_MODEL_HOST/k2-fsa/sherpa-onnx/releases/download/tts-models"
    private const val SAMPLE_BASE_URL =
        "https://$ALLOWED_SAMPLE_HOST/piper-samples/samples"

    private val SAFE_VOICE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,80}$")
    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

    val NEURAL_VOICES: List<NarratorVoice> =
        listOf(
            NarratorVoice(
                id = "en_US-bryce-medium-int8",
                displayName = "Bryce",
                accentAndGender = "American English, male",
                description = "Mid-size model: warm, clear narration with a smaller download.",
                quality = VoiceQuality.MEDIUM,
                downloadSizeMb = 19.9,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_US-bryce-medium-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_US/bryce/medium/speaker_0.mp3",
                sampleText = "The sea mist rolled across the harbor as the lanterns flickered to life.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "89cd4f464c91579440565927bfca9d26555f577c4e37431167568c934fdb82f6",
            ),
            NarratorVoice(
                id = "en_GB-cori-high-int8",
                displayName = "Cori",
                accentAndGender = "British English, female",
                description = "Highest-detail model: rich inflection and crisp audiobook pacing.",
                quality = VoiceQuality.HIGH,
                downloadSizeMb = 33.4,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_GB-cori-high-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_GB/cori/high/speaker_0.mp3",
                sampleText = "She turned the yellowed page, listening to the distant hum of the storm.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "115adb9000159c3a90076fff8ba75ae4d26ccbbc749a444a24dc277b0dad872b",
            ),
            NarratorVoice(
                id = "en_GB-jenny_dioco-medium-int8",
                displayName = "Jenny",
                accentAndGender = "British English, female",
                description = "Mid-size model: expressive, natural cadence and quick to download.",
                quality = VoiceQuality.MEDIUM,
                downloadSizeMb = 20.0,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_GB-jenny_dioco-medium-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_GB/jenny_dioco/medium/speaker_0.mp3",
                sampleText = "Beneath the library dome, every whispered story waited to be found.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "db7ed4edd3c1e28b1afdecd9a77f5cb44db326f687632ffd364be513ec6a11e6",
            ),
            NarratorVoice(
                id = "en_US-kristin-medium-int8",
                displayName = "Kristin",
                accentAndGender = "American English, female",
                description = "Mid-size model: steady, balanced voice ideal for long reading sessions.",
                quality = VoiceQuality.MEDIUM,
                downloadSizeMb = 19.9,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_US-kristin-medium-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_US/kristin/medium/speaker_0.mp3",
                sampleText = "Beyond the ridge, a silver city glimmered beneath the waking stars.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "16289d7ee8e6b2311a0a0af6531a55f498f82499644a1bb6fddb991fe6fa950c",
            ),
            NarratorVoice(
                id = "en_US-ryan-high-int8",
                displayName = "Ryan",
                accentAndGender = "American English, male",
                description = "Highest-detail model: deep, resonant narrator well suited for fiction.",
                quality = VoiceQuality.HIGH,
                downloadSizeMb = 32.9,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_US-ryan-high-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_US/ryan/high/speaker_0.mp3",
                sampleText = "The compass needle spun once, then pointed straight into the unknown.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "df13fc140db80fd586e98834cad703a8988c1004748daa068dd07a59e502013e",
            ),
            NarratorVoice(
                id = "en_US-lessac-high-int8",
                displayName = "Lessac",
                accentAndGender = "American English, female",
                description = "Highest-detail model: studio-clear diction for novels and non-fiction.",
                quality = VoiceQuality.HIGH,
                downloadSizeMb = 33.4,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_US-lessac-high-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_US/lessac/high/speaker_0.mp3",
                sampleText = "Every great voyage begins the moment you step beyond the familiar shore.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "f06e85ae07ca11adae6d3b8cedff4b600fa1181a354f1f86779866b86b2fdb33",
            ),
            NarratorVoice(
                id = "en_GB-alba-medium-int8",
                displayName = "Alba",
                accentAndGender = "Scottish English, female",
                description = "Mid-size model: distinctive Scottish narrator with a light footprint.",
                quality = VoiceQuality.MEDIUM,
                downloadSizeMb = 20.1,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_GB-alba-medium-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_GB/alba/medium/speaker_0.mp3",
                sampleText = "The highland wind carried the scent of pine and rain across the valley.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "f7581d123ae977f64f3032bb247d4deeac8440e881d918d36fdd36d8f1030fb7",
            ),
            NarratorVoice(
                id = "en_US-amy-medium-int8",
                displayName = "Amy",
                accentAndGender = "American English, female",
                description = "Mid-size model: friendly, crisp narration with fast synthesis.",
                quality = VoiceQuality.MEDIUM,
                downloadSizeMb = 20.1,
                downloadUrl = "$MODEL_BASE_URL/vits-piper-en_US-amy-medium-int8.tar.bz2",
                sampleUrl = "$SAMPLE_BASE_URL/en/en_US/amy/medium/speaker_0.mp3",
                sampleText = "A single spark drifted upward, illuminating the ancient hall in gold.",
                engine = VoiceEngine.NEURAL_PIPER,
                sha256 = "bd23c0aa629eb3719448582f45ede49e8fa6a679061fed5eab16a6a6fd8e7e82",
            ),
        )

    val SYSTEM_DEFAULT_VOICE =
        NarratorVoice(
            id = SYSTEM_DEFAULT_ID,
            displayName = "System Narrator",
            accentAndGender = "Device default",
            description = "Built-in Android text-to-speech voice. Ready immediately with no download.",
            quality = VoiceQuality.SYSTEM,
            downloadSizeMb = 0.0,
            downloadUrl = null,
            sampleUrl = null,
            sampleText = "Mythos Library is ready to read aloud using your device's built-in voice.",
            engine = VoiceEngine.ANDROID_SYSTEM,
            systemVoiceName = null,
        )

    fun findNeuralById(voiceId: String): NarratorVoice? = NEURAL_VOICES.firstOrNull { it.id == voiceId }

    fun isSafeVoiceId(voiceId: String): Boolean =
        SAFE_VOICE_ID_REGEX.matches(voiceId) &&
            voiceId != "." &&
            voiceId != ".." &&
            !voiceId.contains("..")

    fun isAllowedDownloadUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.userInfo == null &&
            uri.host.equals(ALLOWED_MODEL_HOST, ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) &&
            uri.rawPath.orEmpty().startsWith(ALLOWED_MODEL_PATH_PREFIX)
    }

    fun isAllowedSampleUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.userInfo == null &&
            uri.host.equals(ALLOWED_SAMPLE_HOST, ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) &&
            uri.rawPath.orEmpty().startsWith(ALLOWED_SAMPLE_PATH_PREFIX)
    }

    /** Fails closed when [expectedSha256] is missing/malformed or does not match [actualSha256]. */
    fun verifyArchiveSha256(
        actualSha256: String,
        expectedSha256: String?,
    ): Boolean {
        if (expectedSha256.isNullOrBlank() || !SHA256_HEX_REGEX.matches(expectedSha256)) return false
        if (!SHA256_HEX_REGEX.matches(actualSha256)) return false
        return actualSha256.equals(expectedSha256, ignoreCase = true)
    }
}

sealed interface VoiceInstallState {
    data object NotInstalled : VoiceInstallState

    data class Downloading(
        val progress: Float,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : VoiceInstallState

    data object Extracting : VoiceInstallState

    data class Installed(
        val sizeBytes: Long,
        val modelPath: String,
        val tokensPath: String,
        val dataDirPath: String,
    ) : VoiceInstallState

    data class Failed(
        val message: String,
    ) : VoiceInstallState
}

enum class SleepTimerOption(
    val label: String,
    val durationMs: Long?,
) {
    OFF("Off", null),
    MIN_5("5 min", 5 * 60_000L),
    MIN_10("10 min", 10 * 60_000L),
    MIN_15("15 min", 15 * 60_000L),
    MIN_30("30 min", 30 * 60_000L),
    MIN_60("60 min", 60 * 60_000L),
    END_OF_CHAPTER("End of chapter", null),
}

/** A speakable unit inside a chapter, anchored back to the exact block & character range. */
data class NarratorPassage(
    val index: Int,
    val chapterIndex: Int,
    val blockIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val text: String,
    val wordCount: Int,
)

/** Live highlight range forwarded to the normal reader while narration plays minimized. */
data class SpokenTextSpan(
    val chapterIndex: Int,
    val blockIndex: Int,
    val charStart: Int,
    val charEnd: Int,
)

data class ChapterTiming(
    val elapsedMs: Long,
    val remainingMs: Long,
    val totalMs: Long,
    val fraction: Float,
)

data class NarratorPreferences(
    val selectedVoiceId: String = NarratorVoiceCatalog.SYSTEM_DEFAULT_ID,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val autoAdvanceChapters: Boolean = true,
)

data class NarratorUiState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isPreparing: Boolean = false,
    val statusText: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val totalChapters: Int = 0,
    val passages: List<NarratorPassage> = emptyList(),
    val currentPassageIndex: Int = 0,
    val currentPassageProgress: Float = 0f,
    val timing: ChapterTiming = ChapterTiming(0L, 0L, 0L, 0f),
    val activeVoiceId: String = NarratorVoiceCatalog.SYSTEM_DEFAULT_ID,
    val activeVoiceName: String = NarratorVoiceCatalog.SYSTEM_DEFAULT_VOICE.displayName,
    val activeVoiceEngine: VoiceEngine = VoiceEngine.ANDROID_SYSTEM,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val autoAdvanceChapters: Boolean = true,
    val sleepTimer: SleepTimerOption = SleepTimerOption.OFF,
    val sleepRemainingMs: Long? = null,
    val errorMessage: String? = null,
) {
    val shouldKeepScreenAwake: Boolean
        get() = isActive && (isPlaying || isPreparing)

    val activeSpokenSpan: SpokenTextSpan?
        get() {
            if (!isActive) return null
            val passage = passages.getOrNull(currentPassageIndex) ?: return null
            return SpokenTextSpan(
                chapterIndex = passage.chapterIndex,
                blockIndex = passage.blockIndex,
                charStart = passage.charStart,
                charEnd = passage.charEnd,
            )
        }
}
