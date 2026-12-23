package com.mythos.library.core.annotations

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * CRUD/error behavior of [AnnotationRepository] against MockWebServer and an in-memory Room DB.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AnnotationRepositoryTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var db: MythosDatabase
    private lateinit var dao: MythosDao
    private lateinit var repository: AnnotationRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
        db = Room.inMemoryDatabaseBuilder(context, MythosDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.mythosDao()
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
            encodeDefaults = true
            coerceInputValues = true
        }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MythosApiService::class.java)
        repository = AnnotationRepository(api, db, dao, AppLogger(context))
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun refreshSuccessReplacesOnlyThatBooksAnnotations() = runBlocking {
        dao.upsertAnnotations(listOf(annotation(5, "bookmark", bookId = 1), annotation(6, "bookmark", bookId = 2)))
        enqueueJson(
            """{"ok":true,"book_id":1,"annotations":{"bookmarks":[{"id":7,"book_id":1,"type":"bookmark","label":"x"}],"highlights":[],"notes":[]}}""",
        )

        assertTrue(repository.refreshBookAnnotations(1).isSuccess)

        assertEquals(listOf(7L), dao.observeAnnotationsForBook(1).first().map { it.id })
        assertEquals(listOf(6L), dao.observeAnnotationsForBook(2).first().map { it.id })
    }

    @Test
    fun refreshHttpFailureKeepsLocalAnnotations() = runBlocking {
        dao.upsertAnnotations(listOf(annotation(5, "bookmark", bookId = 1)))
        enqueueJson("""{"ok":false,"error":"boom"}""", code = 500)

        assertTrue(repository.refreshBookAnnotations(1).isFailure)

        assertEquals(listOf(5L), dao.observeAnnotationsForBook(1).first().map { it.id })
    }

    @Test
    fun refreshWithOkFalseAndEmptyPayloadCurrentlyClearsLocalAnnotations() = runBlocking {
        // Characterization of the Phase 6 (COR-07) bug: `ok` is ignored, so a 200 with an
        // empty payload wipes the notebook entries for the book.
        dao.upsertAnnotations(listOf(annotation(5, "bookmark", bookId = 1)))
        enqueueJson("""{"ok":false,"annotations":{"bookmarks":[],"highlights":[],"notes":[]}}""")

        assertTrue(repository.refreshBookAnnotations(1).isSuccess)

        assertTrue(dao.observeAnnotationsForBook(1).first().isEmpty())
    }

    @Test
    fun createBookmarkSuccessUpsertsReturnedEntity() = runBlocking {
        enqueueJson(
            """{"ok":true,"bookmark":{"id":11,"book_id":1,"type":"bookmark","label":"Chapter 1","position":{"chapter":1}}}""",
        )

        val result = repository.createBookmark(
            bookId = 1,
            fileId = null,
            format = "EPUB",
            label = "Chapter 1",
            positionJson = """{"chapter":1}""",
            locationLabel = null,
        )

        assertTrue(result.isSuccess)
        assertEquals(11L, result.getOrThrow().id)
        val stored = dao.observeAnnotationsForBook(1).first()
        assertEquals(1, stored.size)
        assertEquals("bookmark", stored[0].type)
        assertEquals("/api/v1/books/1/bookmarks", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
    }

    @Test
    fun createBookmarkErrorResponseLeavesDatabaseUntouched() = runBlocking {
        enqueueJson("""{"ok":false,"error":"nope"}""")

        val result = repository.createBookmark(
            bookId = 1,
            fileId = null,
            format = "EPUB",
            label = "Chapter 1",
            positionJson = """{"chapter":1}""",
            locationLabel = null,
        )

        assertTrue(result.isFailure)
        assertEquals("nope", result.exceptionOrNull()?.message)
        assertTrue(dao.observeAllAnnotations().first().isEmpty())
    }

    @Test
    fun deleteBookmarkTreats404AsAlreadyDeleted() = runBlocking {
        dao.upsertAnnotations(listOf(annotation(5, "bookmark")))
        enqueueJson("""{"ok":false,"error":"not found"}""", code = 404)

        assertTrue(repository.deleteBookmark(bookId = 1, bookmarkId = 5).isSuccess)

        assertTrue(dao.observeAllAnnotations().first().isEmpty())
    }

    @Test
    fun deleteBookmarkHttpFailureKeepsRow() = runBlocking {
        dao.upsertAnnotations(listOf(annotation(5, "bookmark")))
        enqueueJson("""{"ok":false}""", code = 500)

        assertTrue(repository.deleteBookmark(bookId = 1, bookmarkId = 5).isFailure)

        assertEquals(listOf(5L), dao.observeAllAnnotations().first().map { it.id })
    }

    @Test
    fun deleteAnnotationRoutesByType() = runBlocking {
        dao.upsertAnnotations(listOf(annotation(2, "highlight")))
        enqueueJson("""{"ok":true,"deleted_id":2}""")

        assertTrue(repository.deleteAnnotation(annotation(2, "highlight")).isSuccess)

        assertEquals("/api/v1/books/1/highlights/2", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
        assertTrue(dao.observeAllAnnotations().first().isEmpty())
    }

    private fun annotation(id: Long, type: String, bookId: Long = 1L) =
        AnnotationEntity(id = id, bookId = bookId, type = type)

    private fun enqueueJson(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body),
        )
    }
}
