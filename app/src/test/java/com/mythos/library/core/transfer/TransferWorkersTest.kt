package com.mythos.library.core.transfer

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import com.mythos.library.core.common.toHexString
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiInterceptor
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.ServerStatusTracker
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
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
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TransferWorkersTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var server: MockWebServer
    private lateinit var db: MythosDatabase
    private lateinit var dao: MythosDao
    private lateinit var authStore: SecureAuthStore
    private lateinit var logger: AppLogger
    private lateinit var apiClient: OkHttpClient
    private lateinit var storageClient: OkHttpClient
    private lateinit var api: MythosApiService
    private lateinit var syncManager: SyncManager
    private lateinit var transferManager: TransferManager

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
            encodeDefaults = true
            coerceInputValues = true
        }

    @Before
    fun setUp() =
        runBlocking {
            context = ApplicationProvider.getApplicationContext()
            server = MockWebServer().apply { start() }
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            db =
                Room
                    .inMemoryDatabaseBuilder(context, MythosDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            dao = db.mythosDao()
            logger = AppLogger(context)
            dataStore = testDataStore(context, scope)
            authStore = SecureAuthStore(dataStore, FakeStringCipher(), logger)
            authStore.saveCredentials(
                serverUrl = server.url("/").toString(),
                bearerToken = "mythos_m1_testtoken",
                tokenId = 1L,
                deviceName = "test",
                expiresAt = "2027-01-01 00:00:00",
            )

            apiClient =
                OkHttpClient
                    .Builder()
                    .addInterceptor(
                        MythosApiInterceptor(
                            serverUrlProvider = { authStore.snapshotServerUrl() },
                            bearerTokenProvider = { authStore.snapshotBearerToken() },
                            userAgent = "MythosAndroid/test",
                            statusTracker = ServerStatusTracker(),
                        ),
                    ).build()
            storageClient = OkHttpClient.Builder().build()
            api =
                Retrofit
                    .Builder()
                    .baseUrl(MythosApiInterceptor.PLACEHOLDER_BASE_URL)
                    .client(apiClient)
                    .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                    .build()
                    .create(MythosApiService::class.java)
            syncManager = SyncManager(context, api, db, dao, authStore, json, logger)
            transferManager = TransferManager(context, dao, logger)
        }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test
    fun downloadWorkerRetriesTransient500AndSucceedsOn200() =
        runBlocking {
            val payload = "ebook-binary-content".toByteArray()
            val sha = MessageDigest.getInstance("SHA-256").digest(payload).toHexString()

            val input =
                Data
                    .Builder()
                    .putLong(DownloadBookWorker.KEY_BOOK_ID, 10L)
                    .putLong(DownloadBookWorker.KEY_FILE_ID, 20L)
                    .putString(DownloadBookWorker.KEY_FORMAT, "epub")
                    .putString(DownloadBookWorker.KEY_TITLE, "Dune")
                    .putString(DownloadBookWorker.KEY_EXPECTED_SHA, sha)
                    .putLong(DownloadBookWorker.KEY_TOTAL_BYTES, payload.size.toLong())
                    .build()

            // First attempt: 500 -> Result.retry() + STATUS_QUEUED
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"ok": false}"""))
            val firstResult =
                DownloadBookWorker.execute(
                    inputData = input,
                    attemptId = "attempt-1",
                    runAttemptCount = 0,
                    api = api,
                    apiClient = apiClient,
                    storageClient = storageClient,
                    authStore = authStore,
                    dao = dao,
                    transferManager = transferManager,
                    logger = logger,
                )
            assertEquals(ListenableWorker.Result.retry(), firstResult)
            assertEquals(TransferManager.STATUS_QUEUED, dao.getDownloadByFileId(20L)?.status)

            // Second attempt: 200 -> Result.success() + file on disk
            val storageUrl = server.url("/r2/book.epub").toString()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"ok": true, "url": "$storageUrl", "requires_auth": false, "size": ${payload.size}, "sha256": "$sha"}""",
                    ),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))

            val secondResult =
                DownloadBookWorker.execute(
                    inputData = input,
                    attemptId = "attempt-1",
                    runAttemptCount = 1,
                    api = api,
                    apiClient = apiClient,
                    storageClient = storageClient,
                    authStore = authStore,
                    dao = dao,
                    transferManager = transferManager,
                    logger = logger,
                )
            assertEquals(ListenableWorker.Result.success(), secondResult)
            val download = dao.getDownloadByFileId(20L)!!
            assertEquals(TransferManager.STATUS_COMPLETED, download.status)
            assertTrue(File(download.localPath).exists())
            assertEquals("ebook-binary-content", File(download.localPath).readText())
        }

    @Test
    fun uploadWorkerKeepsStagedFileOnTransient503AndDeletesOnTerminal422() =
        runBlocking {
            val stagedFile =
                File(context.cacheDir, "stage_test_${System.nanoTime()}.epub").apply {
                    writeText("staged-book-bytes")
                }
            val sha = MessageDigest.getInstance("SHA-256").digest(stagedFile.readBytes()).toHexString()
            val input =
                Data
                    .Builder()
                    .putString(UploadBookWorker.KEY_CACHE_PATH, stagedFile.absolutePath)
                    .putString(UploadBookWorker.KEY_FILENAME, "dune.epub")
                    .putLong(UploadBookWorker.KEY_SIZE_BYTES, stagedFile.length())
                    .putString(UploadBookWorker.KEY_SHA256, sha)
                    .build()

            // Transient 503 on uploadInit -> Result.retry() and staged file MUST remain on disk
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"ok": false}"""))
            val retryResult =
                UploadBookWorker.execute(
                    inputData = input,
                    runAttemptCount = 0,
                    api = api,
                    apiClient = apiClient,
                    storageClient = storageClient,
                    authStore = authStore,
                    syncManager = syncManager,
                    logger = logger,
                )
            assertEquals(ListenableWorker.Result.retry(), retryResult)
            assertTrue("Staged upload must survive transient failure", stagedFile.exists())

            // Terminal 422 on uploadInit -> Result.failure() and staged file is cleaned up
            server.enqueue(MockResponse().setResponseCode(422).setBody("""{"ok": false, "error": "Unsupported"}"""))
            val failResult =
                UploadBookWorker.execute(
                    inputData = input,
                    runAttemptCount = 1,
                    api = api,
                    apiClient = apiClient,
                    storageClient = storageClient,
                    authStore = authStore,
                    syncManager = syncManager,
                    logger = logger,
                )
            assertTrue(failResult is ListenableWorker.Result.Failure)
            assertFalse("Staged upload should be deleted on definitive 4xx abort", stagedFile.exists())
        }

    @Test
    fun removeLocalDownloadDeletesPerAttemptPartFilesAndMarksRemoved() =
        runBlocking {
            if (!WorkManager.isInitialized()) {
                WorkManager.initialize(context, Configuration.Builder().build())
            }
            val target = transferManager.localBookFile(bookId = 5L, fileId = 99L, format = "epub")
            target.writeText("completed-data")
            val legacyPart = File("${target.absolutePath}.part").apply { writeText("legacy") }
            val attemptPart = File("${target.absolutePath}.abc-123_0.part").apply { writeText("attempt") }
            val entity =
                DownloadEntity(
                    fileId = 99L,
                    bookId = 5L,
                    format = "epub",
                    localPath = target.absolutePath,
                    sha256 = "",
                    totalBytes = 14L,
                    downloadedBytes = 14L,
                    status = TransferManager.STATUS_COMPLETED,
                )
            dao.upsertDownload(entity)

            transferManager.removeLocalDownload(entity)

            assertFalse(target.exists())
            assertFalse(legacyPart.exists())
            assertFalse(attemptPart.exists())
            assertEquals(TransferManager.STATUS_REMOVED, dao.getDownloadByFileId(99L)?.status)
        }
}
