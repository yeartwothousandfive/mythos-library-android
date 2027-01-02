package com.mythos.library

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.transfer.IncomingUploadRequest
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.feature.auth.AuthStep
import com.mythos.library.feature.auth.AuthViewModel
import com.mythos.library.feature.detail.BookDetailLoadState
import com.mythos.library.feature.detail.BookDetailViewModel
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class Phase4LifecycleTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var db: MythosDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var json: Json
    private lateinit var api: MythosApiService
    private lateinit var logger: AppLogger
    private lateinit var authStore: SecureAuthStore

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
        db =
            Room
                .inMemoryDatabaseBuilder(context, MythosDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        logger = AppLogger(context)
        json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                explicitNulls = false
                encodeDefaults = true
                coerceInputValues = true
            }
        api =
            Retrofit
                .Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MythosApiService::class.java)
        authStore = SecureAuthStore(testDataStore(context, scope), FakeStringCipher(), logger)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    @Test
    fun verifyServerGuardsReentryWhileBusyAndLoginClearsInfoMessage() {
        runBlocking {
            val syncManager = com.mythos.library.core.sync.SyncManager(context, api, db, dao, authStore, json, logger)
            val vm = AuthViewModel(api, authStore, syncManager, json, logger)
            val baseUrl = server.url("/").toString().trimEnd('/')
            vm.onServerUrlChanged(baseUrl)

            // Delay health response briefly so a second tap arrives while isBusy == true.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBodyDelay(150, TimeUnit.MILLISECONDS)
                    .setBody("""{"status":"ok"}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"ok":true,"token":"tok_123","token_id":9,"device_name":"Test","expires_at":"2027-01-01"}""",
                    ),
            )

            vm.verifyServer()
            assertTrue(vm.uiState.value.isBusy)
            // Duplicate invocation while busy must be ignored (only 1 /health request issued).
            vm.verifyServer()

            withTimeout(5_000L) {
                while (vm.uiState.value.step != AuthStep.PIN_UNLOCK) {
                    delay(20L)
                }
            }
            assertEquals(1, server.requestCount)
            val connectedInfo = vm.uiState.value.infoMessage
            assertTrue(connectedInfo?.contains("Connected") == true)

            "123456".forEach { vm.onPinDigit(it) }
            withTimeout(5_000L) {
                while (vm.uiState.value.isBusy || server.requestCount < 2) {
                    delay(20L)
                }
            }

            assertNull("Login success must clear stale infoMessage", vm.uiState.value.infoMessage)
            assertEquals("", vm.uiState.value.pin)
        }
    }

    @Test
    fun mainActivitySaveAndRestoreIncomingUploadsPreservesRequests() {
        val original =
            listOf(
                IncomingUploadRequest(Uri.parse("content://example/book1.epub"), "application/epub+zip"),
                IncomingUploadRequest(Uri.parse("content://example/book2.pdf"), null),
            )
        val bundle = Bundle()
        MainActivity.saveIncomingUploads(bundle, original)

        val restored = MainActivity.restoreIncomingUploads(bundle)
        assertEquals(original, restored)
    }

    @Test
    fun bookDetailObserveBookStateDistinguishesLoadedAndNotFound() {
        runBlocking {
            val dao = db.mythosDao()
            val annotationRepo = AnnotationRepository(api, db, dao, logger)
            val syncManager = SyncManager(context, api, db, dao, authStore, json, logger)
            val transferManager = TransferManager(context, dao, logger)
            val vm = BookDetailViewModel(dao, annotationRepo, syncManager, transferManager, logger)

            assertEquals(BookDetailLoadState.NotFound, vm.observeBookState(999L).first())

            val book = BookEntity(id = 42L, title = "Dune")
            dao.upsertBooks(listOf(book))
            assertEquals(BookDetailLoadState.Loaded(book), vm.observeBookState(42L).first())
        }
    }
}
