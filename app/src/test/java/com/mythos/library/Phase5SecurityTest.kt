package com.mythos.library

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.database.SyncOutboxEntity
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.transfer.IncomingUploadIntentParser
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.feature.auth.AuthViewModel
import com.mythos.library.feature.reader.tts.VoiceModelRepository
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class Phase5SecurityTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var db: MythosDatabase
    private lateinit var dao: MythosDao
    private lateinit var logger: AppLogger
    private lateinit var serverA: MockWebServer
    private lateinit var serverB: MockWebServer
    private lateinit var json: Json
    private lateinit var api: MythosApiService
    private lateinit var authStore: SecureAuthStore
    private lateinit var syncManager: SyncManager
    private lateinit var transferManager: TransferManager

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        db =
            Room
                .inMemoryDatabaseBuilder(context, MythosDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.mythosDao()
        logger = AppLogger(context)
        serverA = MockWebServer().apply { start() }
        serverB = MockWebServer().apply { start() }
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
                .baseUrl(serverA.url("/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MythosApiService::class.java)
        authStore = SecureAuthStore(testDataStore(context, scope), FakeStringCipher(), logger)
        syncManager = SyncManager(context, api, db, dao, authStore, json, logger)
        transferManager = TransferManager(context, dao, logger)
    }

    @After
    fun tearDown() {
        db.close()
        serverA.shutdown()
        serverB.shutdown()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    @Test
    fun incomingIntentParserRejectsFileSchemeMissingGrantSelfProviderAndCapsCount() {
        val pkg = "com.mythos.library"

        val fileIntent =
            Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("file:///sdcard/book.epub")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        assertTrue(IncomingUploadIntentParser.extract(fileIntent, pkg).isEmpty())

        val noGrantIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/epub+zip"
                putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.docs/book.epub"))
            }
        assertTrue(IncomingUploadIntentParser.extract(noGrantIntent, pkg).isEmpty())

        val selfProviderIntent =
            Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("content://$pkg.fileprovider/books/1.epub")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        assertTrue(IncomingUploadIntentParser.extract(selfProviderIntent, pkg).isEmpty())

        val manyUris = ArrayList((1..25).map { Uri.parse("content://com.example.docs/book_$it.epub") })
        val bulkIntent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/epub+zip"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, manyUris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        val extracted = IncomingUploadIntentParser.extract(bulkIntent, pkg)
        assertEquals(IncomingUploadIntentParser.MAX_INCOMING_URIS, extracted.size)
    }

    @Test
    fun transferManagerRejectsFileUriStagingAndUsesAllowlistedExternalMimeTypes() =
        runBlocking {
            val fileUri = Uri.parse("file:///etc/hosts")
            val stageResult = transferManager.stageContentUriForUpload(fileUri, "text/plain")
            assertTrue(stageResult.isFailure)
            assertTrue(stageResult.exceptionOrNull() is SecurityException)

            assertEquals("application/epub+zip", TransferManager.externalMimeTypeForFormat("EPUB"))
            assertEquals("application/pdf", TransferManager.externalMimeTypeForFormat(".pdf"))
            assertEquals("application/x-mobi8-ebook", TransferManager.externalMimeTypeForFormat("azw3"))
            assertEquals(
                "application/octet-stream",
                TransferManager.externalMimeTypeForFormat("application/vnd.android.package-archive"),
            )
            assertEquals("application/octet-stream", TransferManager.externalMimeTypeForFormat("apk"))
        }

    @Test
    fun switchingServersOnLoginWipesPriorServerRoomOutboxCursorAndFiles() =
        runBlocking {
            val urlA = serverA.url("/").toString().trimEnd('/')
            val urlB = serverB.url("/").toString().trimEnd('/')

            authStore.saveCredentials(
                serverUrl = urlA,
                bearerToken = "mythos_m1_a",
                tokenId = 1L,
                deviceName = "Test",
                expiresAt = "2027-01-01",
            )
            authStore.updateLastSyncUtc("2026-12-30 12:00:00")
            dao.upsertBooks(
                listOf(
                    BookEntity(
                        id = 1L,
                        title = "Server A Book",
                        subtitle = null,
                        authorsDisplay = "Author A",
                        description = null,
                        seriesName = null,
                        seriesVolume = null,
                        readingStatus = "reading",
                        personalRating = 5,
                        isFavorite = true,
                        hasCover = false,
                        coverUrl = null,
                        coverHash = null,
                        progressPercent = 40.0,
                        lastOpenedAt = null,
                        createdAt = null,
                        updatedAt = null,
                    ),
                ),
            )
            dao.enqueueMutation(
                SyncOutboxEntity(
                    type = SyncManager.MUTATION_FAVORITE,
                    entityId = 1L,
                    payloadJson = "{}",
                    createdAtEpochMs = 1L,
                ),
            )
            val bookFile = transferManager.localBookFile(1L, 10L, "epub").apply { writeText("offline-a") }
            val stagedFile = File(transferManager.uploadStagingDir(), "stage_a.epub").apply { writeText("staged-a") }
            dao.upsertDownload(
                DownloadEntity(
                    fileId = 10L,
                    bookId = 1L,
                    format = "epub",
                    localPath = bookFile.absolutePath,
                    sha256 = "abc",
                    totalBytes = 9L,
                    downloadedBytes = 9L,
                    status = TransferManager.STATUS_COMPLETED,
                    errorMessage = null,
                    updatedAtEpochMs = 1L,
                ),
            )

            // Sign out of Server A and sign into Server B via AuthViewModel.
            authStore.clearTokenOnly()
            val vm = AuthViewModel(api, authStore, syncManager, json, logger)
            vm.onServerUrlChanged(urlB)

            serverB.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))
            serverB.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"ok":true,"token":"mythos_m1_b","token_id":2,"device_name":"Test","expires_at":"2027-01-01"}""",
                ),
            )

            vm.verifyServer()
            withTimeout(5_000L) {
                while (vm.uiState.value.isBusy) delay(15L)
            }
            "123456".forEach { vm.onPinDigit(it) }
            withTimeout(5_000L) {
                while (vm.uiState.value.isBusy || serverB.requestCount < 2) delay(15L)
            }

            assertTrue("Prior server books must be wiped", dao.observeAllBooks().first().isEmpty())
            assertTrue("Prior server outbox must be wiped", dao.listPendingMutations().isEmpty())
            assertTrue("Prior server downloads must be wiped", dao.observeDownloads().first().isEmpty())
            assertFalse("Prior offline book file must be deleted", bookFile.exists())
            assertFalse("Prior staged upload must be deleted", stagedFile.exists())
            val session = authStore.currentSession()
            assertEquals(urlB, session.serverUrl)
            assertEquals(null, session.lastSyncUtc)
        }

    @Test
    fun voiceModelRepositoryRejectsTraversalIdsOnLookupAndDelete() =
        runBlocking {
            val repo =
                VoiceModelRepository(
                    context = context,
                    httpClient = OkHttpClient.Builder().build(),
                    logger = logger,
                    prefsDataStore = testDataStore(context, scope),
                    discoverSystemVoicesOnInit = false,
                )
            val canaryDir = File(context.filesDir, "canary_keep").apply { mkdirs() }
            val canaryFile = File(canaryDir, "important.txt").apply { writeText("keep") }

            var threw = false
            try {
                repo.voiceDir("../canary_keep")
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Traversal voiceId must be rejected by voiceDir()", threw)

            repo.removeVoice("../canary_keep")
            delay(100L)
            assertTrue("Traversal removeVoice must never delete sibling directory", canaryFile.exists())
            assertEquals(null, repo.getInstalledNeuralModel("system:default"))

            canaryDir.deleteRecursively()
        }
}
