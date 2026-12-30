package com.mythos.library.feature.reader.tts

import android.app.Application
import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class NarratorControllerTest {
    private lateinit var context: Context
    private lateinit var logger: AppLogger
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var cleanupScope: CoroutineScope
    private lateinit var voiceRepository: VoiceModelRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        logger = AppLogger(context)
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        controllerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        cleanupScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        voiceRepository =
            VoiceModelRepository(
                context = context,
                httpClient = OkHttpClient(),
                logger = logger,
                prefsDataStore = testDataStore(context, dataStoreScope),
                discoverSystemVoicesOnInit = false,
            )
    }

    @After
    fun tearDown() {
        runBlocking {
            controllerScope.coroutineContext[Job]?.cancelAndJoin()
            cleanupScope.coroutineContext[Job]?.cancelAndJoin()
            dataStoreScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun initSystemTextToSpeechThrowsIoExceptionOnInitError() {
        runBlocking {
            val shutdownCalls = AtomicInteger(0)
            try {
                TtsAudioSupport.initSystemTextToSpeech(context) { ctx, listener ->
                    val engine =
                        object : TextToSpeech(ctx, null) {
                            override fun shutdown() {
                                shutdownCalls.incrementAndGet()
                            }
                        }
                    listener.onInit(TextToSpeech.ERROR)
                    engine
                }
                fail("Expected IOException when Android TextToSpeech fails to initialize")
            } catch (ce: CancellationException) {
                fail("Must throw IOException rather than CancellationException: $ce")
            } catch (io: IOException) {
                assertTrue(io.message.orEmpty().contains("unavailable", ignoreCase = true))
            }
            assertEquals(1, shutdownCalls.get())
        }
    }

    @Test
    fun failedSystemTtsInitReleasesAudioFocusNoisyReceiverAndSurfacesError() {
        runBlocking {
            val controller =
                NarratorController(
                    context = context,
                    scope = controllerScope,
                    voiceRepository = voiceRepository,
                    logger = logger,
                    onSyncPosition = { _, _, _, _ -> },
                    piperEngineFactory = { error("Piper should not be invoked for system voice") },
                    systemTtsInitializer = { ctx ->
                        TtsAudioSupport.initSystemTextToSpeech(ctx) { innerCtx, listener ->
                            val engine =
                                object : TextToSpeech(innerCtx, null) {
                                    override fun shutdown() = Unit
                                }
                            listener.onInit(TextToSpeech.ERROR)
                            engine
                        }
                    },
                    cleanupScope = cleanupScope,
                )

            controller.attachBook(
                NarratorBookSource.PlainText(
                    paragraphs = listOf("First readable paragraph for testing failed system TTS initialization."),
                    title = "Sample",
                ),
            )
            controller.openAtLocator(currentLocator = null, startPlaying = true)

            withTimeout(5_000L) {
                while (controller.state.value.errorMessage == null) {
                    delay(20L)
                }
            }

            val st = controller.state.value
            assertFalse(st.isPlaying)
            assertFalse(st.isPreparing)
            assertNotNull(st.errorMessage)
            assertFalse("Audio focus must be abandoned on init failure", controller.audioFocusHeld)
            assertFalse("Noisy receiver must be unregistered on init failure", controller.isNoisyReceiverRegistered)
            controller.release()
        }
    }

    @Test
    fun releaseDuringInFlightPiperGenerateWaitsForInferenceBeforeFree() {
        runBlocking {
            val neuralVoice = NarratorVoiceCatalog.NEURAL_VOICES.first()
            val voiceDir = File(context.filesDir, "tts_voices/${neuralVoice.id}").apply { mkdirs() }
            File(voiceDir, "model.onnx").writeBytes(ByteArray(32) { 1 })
            File(voiceDir, "tokens.txt").writeText("a 1\n")
            File(voiceDir, "espeak-ng-data").apply { mkdirs() }.let { dir ->
                File(dir, "en_dict").writeBytes(ByteArray(8) { 2 })
            }
            voiceRepository.refreshInstalledModels()
            voiceRepository.selectVoice(neuralVoice.id)

            val generateStarted = CountDownLatch(1)
            val allowGenerateReturn = CountDownLatch(1)
            val freeFinished = CountDownLatch(1)
            val inGenerate = AtomicBoolean(false)
            val freedWhileGenerating = AtomicBoolean(false)
            val freeCalls = AtomicInteger(0)

            val controller =
                NarratorController(
                    context = context,
                    scope = controllerScope,
                    voiceRepository = voiceRepository,
                    logger = logger,
                    onSyncPosition = { _, _, _, _ -> },
                    piperEngineFactory = {
                        object : PiperTtsHandle {
                            override fun generate(
                                text: String,
                                sid: Int,
                                speed: Float,
                            ): PiperAudio {
                                inGenerate.set(true)
                                generateStarted.countDown()
                                allowGenerateReturn.await(5, TimeUnit.SECONDS)
                                inGenerate.set(false)
                                return PiperAudio(FloatArray(0), 22050)
                            }

                            override fun free() {
                                if (inGenerate.get()) {
                                    freedWhileGenerating.set(true)
                                }
                                freeCalls.incrementAndGet()
                                freeFinished.countDown()
                            }
                        }
                    },
                    systemTtsInitializer = { error("System TTS should not be used for installed neural voice") },
                    cleanupScope = cleanupScope,
                )

            withTimeout(5_000L) {
                while (controller.state.value.activeVoiceId != neuralVoice.id) {
                    delay(20L)
                }
            }

            controller.attachBook(
                NarratorBookSource.PlainText(
                    paragraphs = listOf("A long enough sentence to trigger neural Piper synthesis."),
                    title = "Neural Test",
                ),
            )
            controller.openAtLocator(currentLocator = null, startPlaying = true)

            assertTrue("Expected generate() to start", generateStarted.await(5, TimeUnit.SECONDS))

            // Simulate ViewModel.onCleared() releasing the controller while native generate() is running.
            controller.release()
            controllerScope.cancel()
            delay(50L)

            assertEquals("free() must wait until generate() returns", 0, freeCalls.get())

            allowGenerateReturn.countDown()
            assertTrue(
                "Expected free() to run on cleanupScope after generate()",
                freeFinished.await(5, TimeUnit.SECONDS),
            )
            assertFalse("free() must never execute concurrently with generate()", freedWhileGenerating.get())
            assertEquals(1, freeCalls.get())
        }
    }

    @Test
    fun openAtLocatorEmptyTextClearsPreparingAndDetachReleasesBookSource() {
        runBlocking {
            val controller =
                NarratorController(
                    context = context,
                    scope = controllerScope,
                    voiceRepository = voiceRepository,
                    logger = logger,
                    onSyncPosition = { _, _, _, _ -> },
                    piperEngineFactory = { error("unused") },
                    systemTtsInitializer = { error("unused") },
                    cleanupScope = cleanupScope,
                )

            controller.attachBook(
                NarratorBookSource.PlainText(
                    paragraphs = listOf("   ", "***"),
                    title = "Empty Book",
                ),
            )
            assertTrue(controller.hasAttachedBook())

            controller.openAtLocator(currentLocator = null, startPlaying = true)
            withTimeout(5_000L) {
                while (controller.state.value.errorMessage == null) {
                    delay(20L)
                }
            }

            val st = controller.state.value
            assertFalse("isPreparing must clear on empty-text error", st.isPreparing)
            assertFalse(st.isPlaying)
            assertNotNull(st.errorMessage)

            controller.detachBook()
            assertFalse("detachBook must clear bookSource reference", controller.hasAttachedBook())
            assertFalse(controller.state.value.isActive)
            controller.release()
        }
    }
}
