package com.mythos.library.feature.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookFormat
import com.mythos.library.feature.reader.engine.Chapter
import com.mythos.library.feature.reader.engine.ResourceLoader
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.tts.VoiceModelRepository
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ReaderViewModelLifecycleTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var db: MythosDatabase
    private lateinit var dao: MythosDao
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: ReaderViewModel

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
        dao = db.mythosDao()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val logger = AppLogger(context)
        val json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                explicitNulls = false
                encodeDefaults = true
                coerceInputValues = true
            }
        val api =
            Retrofit
                .Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MythosApiService::class.java)
        val authStore = SecureAuthStore(testDataStore(context, scope), FakeStringCipher(), logger)
        val annotationRepo = AnnotationRepository(api, db, dao, logger)
        val syncManager = SyncManager(context, api, db, dao, authStore, json, logger)
        val transferManager = TransferManager(context, dao, logger)
        val voiceRepo =
            VoiceModelRepository(
                context = context,
                httpClient = OkHttpClient(),
                logger = logger,
                prefsDataStore = testDataStore(context, scope),
                discoverSystemVoicesOnInit = false,
            )
        viewModel =
            ReaderViewModel(
                appContext = context,
                dao = dao,
                api = api,
                authStore = authStore,
                annotationRepository = annotationRepo,
                syncManager = syncManager,
                transferManager = transferManager,
                voiceModelRepository = voiceRepo,
                json = json,
                logger = logger,
            )
    }

    @After
    fun tearDown() {
        viewModel.closeReader()
        db.close()
        server.shutdown()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    @Test
    fun rapidLoadCancelsPriorSessionAndKeepsNewestBookState() {
        runBlocking {
            val file1 = seedBook(bookId = 1L, fileId = 10L, title = "Book One")
            val file2 = seedBook(bookId = 2L, fileId = 20L, title = "Book Two")
            assertTrue(file1.exists() && file2.exists())

            // Enqueue empty annotation refresh payloads for both books.
            repeat(2) {
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"annotations":{"bookmarks":[],"highlights":[],"notes":[]}}"""),
                )
            }

            viewModel.load(bookId = 1L, fileId = 10L)
            viewModel.load(bookId = 2L, fileId = 20L)

            withTimeout(5_000L) {
                while (viewModel.uiState.value.let { it.isLoading || it.book?.id != 2L }) {
                    delay(20L)
                }
            }

            val finalState = viewModel.uiState.value
            assertEquals(2L, finalState.book?.id)
            assertEquals(20L, finalState.file?.id)
        }
    }

    @Test
    fun onReaderDisposedKeepsSessionForRotationWhileCloseReaderReleasesBookAndNarrator() {
        runBlocking {
            seedBook(bookId = 1L, fileId = 10L, title = "Rotatable Book")
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"ok":true,"annotations":{"bookmarks":[],"highlights":[],"notes":[]}}"""),
            )

            viewModel.load(bookId = 1L, fileId = 10L)
            withTimeout(5_000L) {
                while (viewModel.uiState.value.isLoading) {
                    delay(20L)
                }
            }

            val content = sampleBookContent("Rotatable Book")
            viewModel.onReflowableBookLoaded(content)
            viewModel.onPositionChanged(
                positionJson = """{"type":"cfi","chapter":0,"fraction":0.42}""",
                percent = 42.0,
                label = "Chapter 1",
            )
            assertTrue(viewModel.hasLoadedBookContent())
            assertTrue(viewModel.narrator.hasAttachedBook())

            // Simulate config change disposal: must NOT clear loadedBookContent or detach narrator.
            viewModel.onReaderDisposed()
            assertTrue(viewModel.hasLoadedBookContent())
            assertTrue(viewModel.narrator.hasAttachedBook())

            // Re-entering load() with the same session key updates initialPositionJson to latest position.
            viewModel.load(bookId = 1L, fileId = 10L)
            assertEquals("""{"type":"cfi","chapter":0,"fraction":0.42}""", viewModel.uiState.value.initialPositionJson)
            assertTrue(viewModel.narrator.hasAttachedBook())

            // Explicit close releases book graph and narrator bookSource.
            viewModel.closeReader()
            assertFalse("closeReader must clear loadedBookContent", viewModel.hasLoadedBookContent())
            assertFalse("closeReader must clear narrator.bookSource", viewModel.narrator.hasAttachedBook())
            assertNull(viewModel.uiState.value.book)
        }
    }

    private suspend fun seedBook(
        bookId: Long,
        fileId: Long,
        title: String,
    ): File {
        val localFile = File(context.filesDir, "book_${bookId}_$fileId.epub").apply { writeText("placeholder") }
        dao.upsertBooks(listOf(BookEntity(id = bookId, title = title)))
        dao.upsertBookFiles(
            listOf(
                BookFileEntity(
                    id = fileId,
                    bookId = bookId,
                    format = "epub",
                    originalFilename = localFile.name,
                    mimeType = "application/epub+zip",
                    fileSizeBytes = localFile.length(),
                    sha256Checksum = "abc",
                    isPrimary = true,
                ),
            ),
        )
        dao.upsertDownload(
            DownloadEntity(
                fileId = fileId,
                bookId = bookId,
                format = "epub",
                localPath = localFile.absolutePath,
                sha256 = "abc",
                totalBytes = localFile.length(),
                downloadedBytes = localFile.length(),
                status = TransferManager.STATUS_COMPLETED,
            ),
        )
        return localFile
    }

    private fun sampleBookContent(title: String): BookContent =
        BookContent(
            title = title,
            format = BookFormat.EPUB,
            chapters =
                listOf(
                    Chapter(
                        index = 0,
                        href = "ch1.xhtml",
                        blocks = listOf(Block.Text(RichText("First chapter content for lifecycle verification."))),
                        title = "Chapter 1",
                    ),
                ),
            toc = emptyList(),
            resources = ResourceLoader { null },
        )
}
