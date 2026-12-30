package com.mythos.library.core.sync

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.database.ReadingProgressEntity
import com.mythos.library.core.database.SyncOutboxEntity
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiInterceptor
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.SaveProgressRequestDto
import com.mythos.library.core.network.ServerStatusTracker
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import java.util.concurrent.TimeUnit

/**
 * Characterization tests for [SyncManager] pull-merge and outbox-drain behavior.
 *
 * Uses the real Room database, real DataStore-backed [SecureAuthStore] and the real
 * Retrofit/MythosApiInterceptor stack against MockWebServer.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SyncManagerTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var server: MockWebServer
    private lateinit var db: MythosDatabase
    private lateinit var dao: MythosDao
    private lateinit var authStore: SecureAuthStore
    private lateinit var syncManager: SyncManager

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
            dataStore = testDataStore(context, scope)
            authStore = SecureAuthStore(dataStore, FakeStringCipher(), AppLogger(context))
            authStore.saveCredentials(
                serverUrl = server.url("/").toString(),
                bearerToken = "mythos_m1_testtoken",
                tokenId = 1L,
                deviceName = "test",
                expiresAt = "2027-01-01 00:00:00",
            )

            val client =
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
            val api =
                Retrofit
                    .Builder()
                    .baseUrl(MythosApiInterceptor.PLACEHOLDER_BASE_URL)
                    .client(client)
                    .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                    .build()
                    .create(MythosApiService::class.java)

            syncManager = SyncManager(context, api, db, dao, authStore, json, AppLogger(context))
        }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    // ---- Pull / merge ----

    @Test
    fun syncDeletesBooksMissingFromExistingBookIds() =
        runBlocking {
            dao.upsertBooks(listOf(book(1), book(2)))
            enqueueJson(syncJson(existingIds = "[1]"))

            assertTrue(syncManager.syncNow().isSuccess)

            assertEquals(listOf(1L), dao.observeAllBooks().first().map { it.id })
        }

    @Test
    fun syncClearsLibraryWhenServerReportsNoBooks() =
        runBlocking {
            dao.upsertBooks(listOf(book(1), book(2)))
            enqueueJson(syncJson(existingIds = "[]"))

            assertTrue(syncManager.syncNow().isSuccess)

            assertTrue(dao.observeAllBooks().first().isEmpty())
        }

    @Test
    fun syncWithoutExistingBookIdsOrFullSyncSkipsDestructiveBranches() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertAnnotations(listOf(annotation(1, "bookmark")))
            enqueueJson("""{"ok": true, "books": []}""")

            assertTrue(syncManager.syncNow().isSuccess)

            assertEquals(listOf(1L), dao.observeAllBooks().first().map { it.id })
            assertEquals(1, dao.observeAllAnnotations().first().size)
        }

    @Test
    fun syncRejectsOkFalsePayloadWithoutModifyingLocalData() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertAnnotations(listOf(annotation(1, "bookmark")))
            enqueueJson("""{"ok": false, "error": "maintenance", "full_sync": true, "existing_book_ids": []}""")

            val result = syncManager.syncNow()

            assertTrue(result.isFailure)
            assertEquals(listOf(1L), dao.observeAllBooks().first().map { it.id })
            assertEquals(1, dao.observeAllAnnotations().first().size)
        }

    @Test
    fun fullSyncClearsAnnotationsBeforeUpserting() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertAnnotations(listOf(annotation(9, "bookmark")))
            enqueueJson(
                syncJson(
                    existingIds = "[1]",
                    fullSync = true,
                    annotationsJson = """{"bookmarks":[],"highlights":[{"id":9,"book_id":1,"type":"highlight","selected_text":"hi"}],"notes":[]}""",
                ),
            )

            assertTrue(syncManager.syncNow().isSuccess)

            val annotations = dao.observeAllAnnotations().first()
            assertEquals(1, annotations.size)
            assertEquals("highlight", annotations[0].type)
            assertEquals("hi", annotations[0].selectedText)
        }

    @Test
    fun incrementalSyncKeepsLocalAnnotationsAndUpsertsNewOnes() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertAnnotations(listOf(annotation(9, "bookmark")))
            enqueueJson(
                syncJson(
                    existingIds = "[1]",
                    fullSync = false,
                    annotationsJson = """{"bookmarks":[],"highlights":[],"notes":[{"id":10,"book_id":1,"type":"note","body":"n"}]}""",
                ),
            )

            assertTrue(syncManager.syncNow().isSuccess)

            assertEquals(
                setOf("bookmark" to 9L, "note" to 10L),
                dao
                    .observeAllAnnotations()
                    .first()
                    .map { it.type to it.id }
                    .toSet(),
            )
        }

    @Test
    fun staleServerSnapshotDoesNotOverwriteNewerLocalProgress() {
        runBlocking {
            dao.upsertBooks(listOf(book(42)))
            dao.upsertBookFiles(
                listOf(
                    BookFileEntity(
                        id = 100L,
                        bookId = 42L,
                        format = "EPUB",
                        originalFilename = "dune.epub",
                        mimeType = "application/epub+zip",
                        fileSizeBytes = 1024L,
                        sha256Checksum = "abc",
                    ),
                ),
            )
            dao.upsertReadingProgress(
                listOf(
                    progress(42, "2026-12-20 11:16:39", """{"chapter":9}"""),
                    ReadingProgressEntity(
                        bookId = 42L,
                        format = "PDF",
                        positionJson = """{"page":14}""",
                        updatedAt = "2026-12-20 11:16:39",
                    ),
                ),
            )
            enqueueJson(
                syncJson(
                    existingIds = "[42]",
                    booksJson = "[${bookWithProgressJson(42, "2026-12-20 11:16:35")}]",
                ),
            )

            assertTrue(syncManager.syncNow().isSuccess)

            val afterEpub = dao.getProgressForBookFormat(42, "EPUB")!!
            assertEquals("2026-12-20 11:16:39", afterEpub.updatedAt)
            assertEquals("""{"chapter":9}""", afterEpub.positionJson)
            val afterPdf = dao.getProgressForBookFormat(42, "PDF")!!
            assertEquals("""{"page":14}""", afterPdf.positionJson)
            assertEquals(1, dao.observeFilesForBook(42).first().size)
        }
    }

    @Test
    fun syncHandlesMoreThan999ExistingAndStaleBookIds() {
        runBlocking {
            val keptBooks = (1L..1000L).map { book(it) }
            val staleBooks = (2001L..3005L).map { book(it) }
            dao.upsertBooks(keptBooks + staleBooks)
            val existingIdsJson = (1L..1500L).joinToString(prefix = "[", postfix = "]")
            enqueueJson(syncJson(existingIds = existingIdsJson))

            assertTrue(syncManager.syncNow().isSuccess)

            val remaining = dao.listAllBookIds().toSet()
            assertEquals((1L..1000L).toSet(), remaining)
        }
    }

    // ---- Outbox drain ----

    @Test
    fun progressMutationSuccessDeletesRowAndWritesServerTimestamp() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertReadingProgress(listOf(progress(1, "2026-12-20 11:16:35")))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_PROGRESS, 1L, progressPayload()))
            enqueueJson("""{"ok": true, "updated_at": "2026-12-23 20:00:00"}""")

            assertTrue(syncManager.drainOutbox())

            val request = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals("/api/v1/books/1/progress", request.path)
            assertTrue(dao.listPendingMutations().isEmpty())
            assertEquals("2026-12-23 20:00:00", dao.getProgressForBookFormat(1, "EPUB")!!.updatedAt)
        }

    @Test
    fun progressConflictDropsMutation() =
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_PROGRESS, 1L, progressPayload()))
            enqueueJson("""{"ok": false, "conflict": true, "error": "conflict"}""", code = 409)

            assertTrue(syncManager.drainOutbox())

            assertTrue(dao.listPendingMutations().isEmpty())
        }

    @Test
    fun bookDeleteDropsMutationOn404() =
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_BOOK_DELETE, 1L, "{}"))
            enqueueJson("""{"ok": false}""", code = 404)

            assertTrue(syncManager.drainOutbox())

            assertTrue(dao.listPendingMutations().isEmpty())
        }

    @Test
    fun unknownMutationTypeIsDroppedWithoutNetwork() =
        runBlocking {
            dao.enqueueMutation(outbox("FUTURE_MUTATION", 5L, "{}"))

            assertTrue(syncManager.drainOutbox())

            assertTrue(dao.listPendingMutations().isEmpty())
            assertEquals(0, server.requestCount)
        }

    @Test
    fun failedMutationRecordsRetryAndDropsAtRetryCap() =
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_STATUS, 1L, """{"status":"reading"}"""))
            enqueueJson("""{"ok": false}""", code = 500)

            assertFalse(syncManager.drainOutbox())

            val queued = dao.listPendingMutations()
            assertEquals(1, queued.size)
            assertEquals(1, queued[0].retryCount)
            assertEquals("HTTP 500", queued[0].lastError)

            // Advance row to the final allowed attempt; next 500 drops it so worker isn't wedged.
            dao.recordMutationFailure(queued[0].id, SyncManager.MAX_OUTBOX_RETRIES - 1, "HTTP 500")
            enqueueJson("""{"ok": false}""", code = 500)

            assertTrue(syncManager.drainOutbox())
            assertTrue(dao.listPendingMutations().isEmpty())
        }

    @Test
    fun malformedAndTerminal4xxMutationsAreDroppedWithoutWedgingOutbox() =
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_PROGRESS, 1L, "not-json"))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_STATUS, 2L, """{"status":"reading"}"""))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_RATING, 3L, """{"rating":5}"""))
            enqueueJson("""{"ok": false}""", code = 404)
            enqueueJson("""{"ok": false}""", code = 422)

            assertTrue(syncManager.drainOutbox())

            assertTrue(dao.listPendingMutations().isEmpty())
            assertEquals(2, server.requestCount)
        }

    @Test
    fun offlineProgressSavesCoalesceToNewestAndRebaseOnceOn409() =
        runBlocking {
            dao.upsertBooks(listOf(book(1)))
            dao.upsertReadingProgress(listOf(progress(1, "2026-12-20 11:00:00")))
            dao.enqueueMutation(
                outbox(SyncManager.MUTATION_PROGRESS, 1L, progressPayload(chapter = 1, base = "2026-12-20 11:00:00")),
            )
            dao.enqueueMutation(
                outbox(SyncManager.MUTATION_PROGRESS, 1L, progressPayload(chapter = 2, base = "2026-12-20 11:00:00")),
            )
            dao.enqueueMutation(
                outbox(SyncManager.MUTATION_PROGRESS, 1L, progressPayload(chapter = 3, base = "2026-12-20 11:00:00")),
            )

            enqueueJson(
                """
                {
                  "ok": false,
                  "conflict": true,
                  "server_progress": {
                    "format": "EPUB",
                    "position": {"chapter": 2},
                    "updated_at": "2026-12-23 19:50:00"
                  }
                }
                """.trimIndent(),
                code = 409,
            )
            enqueueJson("""{"ok": true, "updated_at": "2026-12-23 20:00:00"}""")

            assertTrue(syncManager.drainOutbox())

            assertEquals(2, server.requestCount)
            val firstBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
            val secondBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
            assertTrue("First attempt should send coalesced newest position C", firstBody.contains("\"chapter\":3"))
            assertTrue(
                "Rebased retry should carry server_progress.updated_at",
                secondBody.contains("2026-12-23 19:50:00"),
            )
            assertTrue("Rebased retry should still send newest position C", secondBody.contains("\"chapter\":3"))
            assertTrue(dao.listPendingMutations().isEmpty())
            assertEquals("2026-12-23 20:00:00", dao.getProgressForBookFormat(1, "EPUB")!!.updatedAt)
        }

    @Test
    fun statusRatingAndFavoriteMutationsCoalescePerEntity() =
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_STATUS, 1L, """{"status":"reading"}"""))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_STATUS, 1L, """{"status":"finished"}"""))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_RATING, 1L, """{"rating":3}"""))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_RATING, 1L, """{"rating":5}"""))
            // Two favorite toggles on book 2 cancel out (0 HTTP calls); three on book 3 collapse to 1 call.
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 2L, "{}"))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 2L, "{}"))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 3L, "{}"))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 3L, "{}"))
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 3L, "{}"))

            enqueueJson("""{"ok": true}""")
            enqueueJson("""{"ok": true}""")
            enqueueJson("""{"ok": true}""")

            assertTrue(syncManager.drainOutbox())

            assertEquals(3, server.requestCount)
            val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
            val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
            val req3 = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/api/v1/books/1/status", req1.path)
            assertTrue(req1.body.readUtf8().contains("finished"))
            assertEquals("/api/v1/books/1/rating", req2.path)
            assertTrue(req2.body.readUtf8().contains("5"))
            assertEquals("/api/v1/books/3/favorite", req3.path)
            assertTrue(dao.listPendingMutations().isEmpty())
        }

    @Test
    fun concurrentDrainOutboxCallsDoNotDuplicateMutations() {
        runBlocking {
            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 7L, "{}"))
            val delayed =
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBodyDelay(150, TimeUnit.MILLISECONDS)
                    .setBody("""{"ok": true}""")
            server.enqueue(delayed)

            val first = async(Dispatchers.IO) { syncManager.drainOutbox() }
            val second = async(Dispatchers.IO) { syncManager.drainOutbox() }
            val results = awaitAll(first, second)

            assertEquals(listOf(true, true), results)
            assertEquals(1, server.requestCount)
            assertTrue(dao.listPendingMutations().isEmpty())
        }
    }

    @Test
    fun drainOutboxHydratesColdAuthStoreFromDataStore() {
        runBlocking {
            val coldAuthStore = SecureAuthStore(dataStore, FakeStringCipher(), AppLogger(context))
            assertEquals("", coldAuthStore.snapshotServerUrl())
            assertEquals("", coldAuthStore.snapshotBearerToken())

            val coldInterceptor =
                MythosApiInterceptor(
                    serverUrlProvider = { coldAuthStore.snapshotServerUrl() },
                    bearerTokenProvider = { coldAuthStore.snapshotBearerToken() },
                    userAgent = "MythosAndroid/test",
                    statusTracker = ServerStatusTracker(),
                )
            val coldClient = OkHttpClient.Builder().addInterceptor(coldInterceptor).build()
            val converter = json.asConverterFactory("application/json".toMediaType())
            val coldApi =
                Retrofit
                    .Builder()
                    .baseUrl(MythosApiInterceptor.PLACEHOLDER_BASE_URL)
                    .client(coldClient)
                    .addConverterFactory(converter)
                    .build()
                    .create(MythosApiService::class.java)
            val coldSyncManager =
                SyncManager(context, coldApi, db, dao, coldAuthStore, json, AppLogger(context))

            dao.enqueueMutation(outbox(SyncManager.MUTATION_FAVORITE, 9L, "{}"))
            enqueueJson("""{"ok": true}""")

            assertTrue(coldSyncManager.drainOutbox())

            val request = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("Bearer mythos_m1_testtoken", request.getHeader("Authorization"))
            assertEquals("/api/v1/books/9/favorite", request.path)
            assertTrue(dao.listPendingMutations().isEmpty())
        }
    }

    // ---- Helpers ----

    private fun book(
        id: Long,
        title: String = "Book $id",
    ) = BookEntity(id = id, title = title)

    private fun progress(
        bookId: Long,
        updatedAt: String,
        position: String = """{"chapter":1}""",
    ) = ReadingProgressEntity(
        bookId = bookId,
        format = "EPUB",
        positionJson = position,
        updatedAt = updatedAt,
    )

    private fun annotation(
        id: Long,
        type: String,
        bookId: Long = 1L,
    ) = AnnotationEntity(id = id, bookId = bookId, type = type)

    private fun outbox(
        type: String,
        entityId: Long,
        payload: String,
    ) = SyncOutboxEntity(mutationType = type, entityId = entityId, payloadJson = payload)

    private fun progressPayload(
        chapter: Int = 1,
        base: String? = null,
    ): String =
        Json.encodeToString(
            SaveProgressRequestDto.serializer(),
            SaveProgressRequestDto(
                format = "EPUB",
                position = buildJsonObject { put("chapter", chapter) },
                baseUpdatedAt = base,
            ),
        )

    private fun bookWithProgressJson(
        id: Long,
        updatedAt: String,
        percent: Double = 10.0,
    ) = """
        {"id": $id, "title": "Dune", "progress_by_format": {"EPUB": {"format": "EPUB",
        "position": {"chapter": 2}, "updated_at": "$updatedAt", "progress_percent": $percent}}}
        """.trimIndent()

    private fun syncJson(
        existingIds: String,
        fullSync: Boolean = false,
        booksJson: String = "[]",
        annotationsJson: String = """{"bookmarks":[],"highlights":[],"notes":[]}""",
    ) = """
        {"ok": true, "full_sync": $fullSync, "server_time_utc": "2026-12-23 21:00:00",
        "existing_book_ids": $existingIds, "books": $booksJson, "annotations": $annotationsJson,
        "storage": {"used_bytes": 100, "quota_bytes": 1000}}
        """.trimIndent()

    private fun enqueueJson(
        body: String,
        code: Int = 200,
    ) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body),
        )
    }
}
