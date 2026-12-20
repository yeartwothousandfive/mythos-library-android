package com.mythos.library.core.annotations

import androidx.room.withTransaction
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.CreateBookmarkRequestDto
import com.mythos.library.core.network.CreateHighlightRequestDto
import com.mythos.library.core.network.CreateNoteRequestDto
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.UpdateBookmarkRequestDto
import com.mythos.library.core.network.UpdateHighlightRequestDto
import com.mythos.library.core.network.UpdateNoteRequestDto
import com.mythos.library.core.sync.SyncMappers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth for Bookmark, Highlight, and Note CRUD across the Reader,
 * Book Detail, and Personal Notebook screens.
 */
@Singleton
class AnnotationRepository @Inject constructor(
    private val api: MythosApiService,
    private val db: MythosDatabase,
    private val dao: MythosDao,
    private val json: Json,
    private val logger: AppLogger,
) {

    suspend fun refreshBookAnnotations(bookId: Long): Result<Unit> = runCatching {
        val response = api.listBookAnnotations(bookId)
        if (!response.isSuccessful) {
            error("HTTP ${response.code()}")
        }
        val payload = response.body()?.annotations ?: error("Empty annotations payload")
        val entities = buildList {
            payload.bookmarks.forEach { add(SyncMappers.toAnnotationEntity(it, AnnotationType.BOOKMARK)) }
            payload.highlights.forEach { add(SyncMappers.toAnnotationEntity(it, AnnotationType.HIGHLIGHT)) }
            payload.notes.forEach { add(SyncMappers.toAnnotationEntity(it, AnnotationType.NOTE)) }
        }
        db.withTransaction {
            dao.deleteAnnotationsForBook(bookId)
            if (entities.isNotEmpty()) {
                dao.upsertAnnotations(entities)
            }
        }
        logger.d("Annotations", "Refreshed ${entities.size} annotation(s) for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Could not refresh annotations for bookId=$bookId: ${err.localizedMessage ?: err.javaClass.simpleName}")
    }

    // -------------------------------------------------------------------------
    // Bookmarks
    // -------------------------------------------------------------------------

    suspend fun createBookmark(
        bookId: Long,
        fileId: Long?,
        format: String?,
        label: String,
        positionJson: String,
        locationLabel: String?,
    ): Result<AnnotationEntity> = runCatching {
        val posObj = decodePositionObject(positionJson)
            ?: error("Bookmark position is unavailable.")
        val cleanLabel = label.trim().take(AnnotationType.MAX_LABEL_CHARS)
            .ifEmpty { locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS).orEmpty().ifEmpty { "Bookmark" } }
        val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }

        val response = api.createBookmark(
            bookId = bookId,
            body = CreateBookmarkRequestDto(
                fileId = fileId,
                format = format,
                label = cleanLabel,
                position = posObj,
                locationLabel = cleanLoc,
            ),
        )
        val created = response.body()?.bookmark
        if (!response.isSuccessful || created == null) {
            error(response.body()?.error ?: "Could not save bookmark (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(created, AnnotationType.BOOKMARK)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Created bookmark id=${entity.id} for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Create bookmark failed for bookId=$bookId: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun updateBookmark(
        bookId: Long,
        bookmarkId: Long,
        label: String,
    ): Result<AnnotationEntity> = runCatching {
        val cleanLabel = label.trim().take(AnnotationType.MAX_LABEL_CHARS)
        require(cleanLabel.isNotEmpty()) { "Bookmark label cannot be empty." }

        val response = api.updateBookmark(
            bookId = bookId,
            itemId = bookmarkId,
            body = UpdateBookmarkRequestDto(label = cleanLabel),
        )
        val updated = response.body()?.bookmark
        if (!response.isSuccessful || updated == null) {
            error(response.body()?.error ?: "Could not rename bookmark (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(updated, AnnotationType.BOOKMARK)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Updated bookmark id=${entity.id} for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Update bookmark id=$bookmarkId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun deleteBookmark(bookId: Long, bookmarkId: Long): Result<Unit> = runCatching {
        val response = api.deleteBookmark(bookId = bookId, itemId = bookmarkId)
        if (!response.isSuccessful && response.code() != 404) {
            error(response.body()?.error ?: "Could not delete bookmark (HTTP ${response.code()})")
        }
        dao.deleteAnnotation(AnnotationType.BOOKMARK, bookmarkId)
        logger.i("Annotations", "Deleted bookmark id=$bookmarkId for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Delete bookmark id=$bookmarkId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    // -------------------------------------------------------------------------
    // Highlights
    // -------------------------------------------------------------------------

    suspend fun createHighlight(
        bookId: Long,
        fileId: Long?,
        format: String?,
        selectedText: String,
        color: HighlightColor,
        note: String?,
        positionJson: String?,
        locationLabel: String?,
    ): Result<AnnotationEntity> = runCatching {
        val cleanText = selectedText.trim().take(AnnotationType.MAX_SELECTED_TEXT_CHARS)
        require(cleanText.isNotEmpty()) { "Highlight passage cannot be empty." }

        val posObj = decodePositionObject(positionJson)
            ?: JsonObject(mapOf("manual" to JsonPrimitive(true)))
        val cleanNote = note?.trim()?.take(AnnotationType.MAX_NOTE_CHARS)?.ifEmpty { null }
        val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }

        val response = api.createHighlight(
            bookId = bookId,
            body = CreateHighlightRequestDto(
                fileId = fileId,
                format = format,
                selectedText = cleanText,
                color = color.key,
                note = cleanNote,
                position = posObj,
                locationLabel = cleanLoc,
            ),
        )
        val created = response.body()?.highlight
        if (!response.isSuccessful || created == null) {
            error(response.body()?.error ?: "Could not save highlight (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(created, AnnotationType.HIGHLIGHT)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Created ${color.key} highlight id=${entity.id} for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Create highlight failed for bookId=$bookId: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun updateHighlight(
        bookId: Long,
        highlightId: Long,
        color: HighlightColor,
        note: String?,
    ): Result<AnnotationEntity> = runCatching {
        val cleanNote = note?.trim()?.take(AnnotationType.MAX_NOTE_CHARS).orEmpty()
        val response = api.updateHighlight(
            bookId = bookId,
            itemId = highlightId,
            body = UpdateHighlightRequestDto(
                color = color.key,
                note = cleanNote,
            ),
        )
        val updated = response.body()?.highlight
        if (!response.isSuccessful || updated == null) {
            error(response.body()?.error ?: "Could not update highlight (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(updated, AnnotationType.HIGHLIGHT)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Updated highlight id=${entity.id} (color=${color.key}) for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Update highlight id=$highlightId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun deleteHighlight(bookId: Long, highlightId: Long): Result<Unit> = runCatching {
        val response = api.deleteHighlight(bookId = bookId, itemId = highlightId)
        if (!response.isSuccessful && response.code() != 404) {
            error(response.body()?.error ?: "Could not delete highlight (HTTP ${response.code()})")
        }
        dao.deleteAnnotation(AnnotationType.HIGHLIGHT, highlightId)
        logger.i("Annotations", "Deleted highlight id=$highlightId for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Delete highlight id=$highlightId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    // -------------------------------------------------------------------------
    // Notes
    // -------------------------------------------------------------------------

    suspend fun createNote(
        bookId: Long,
        fileId: Long?,
        format: String?,
        title: String?,
        body: String,
        positionJson: String?,
        locationLabel: String?,
    ): Result<AnnotationEntity> = runCatching {
        val cleanBody = body.trim().take(AnnotationType.MAX_NOTE_CHARS)
        require(cleanBody.isNotEmpty()) { "Note text cannot be empty." }

        val cleanTitle = title?.trim()?.take(AnnotationType.MAX_TITLE_CHARS)?.ifEmpty { null }
        val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }
        val posObj = decodePositionObject(positionJson)

        val response = api.createNote(
            bookId = bookId,
            body = CreateNoteRequestDto(
                fileId = fileId,
                format = format,
                title = cleanTitle,
                body = cleanBody,
                position = posObj,
                locationLabel = cleanLoc,
            ),
        )
        val created = response.body()?.note
        if (!response.isSuccessful || created == null) {
            error(response.body()?.error ?: "Could not save note (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(created, AnnotationType.NOTE)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Created note id=${entity.id} for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Create note failed for bookId=$bookId: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun updateNote(
        bookId: Long,
        noteId: Long,
        title: String?,
        body: String,
    ): Result<AnnotationEntity> = runCatching {
        val cleanBody = body.trim().take(AnnotationType.MAX_NOTE_CHARS)
        require(cleanBody.isNotEmpty()) { "Note text cannot be empty." }
        val cleanTitle = title?.trim()?.take(AnnotationType.MAX_TITLE_CHARS).orEmpty()

        val response = api.updateNote(
            bookId = bookId,
            itemId = noteId,
            body = UpdateNoteRequestDto(
                title = cleanTitle,
                body = cleanBody,
            ),
        )
        val updated = response.body()?.note
        if (!response.isSuccessful || updated == null) {
            error(response.body()?.error ?: "Could not update note (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(updated, AnnotationType.NOTE)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", "Updated note id=${entity.id} for bookId=$bookId")
        entity
    }.onFailure { err ->
        logger.w("Annotations", "Update note id=$noteId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    suspend fun deleteNote(bookId: Long, noteId: Long): Result<Unit> = runCatching {
        val response = api.deleteNote(bookId = bookId, itemId = noteId)
        if (!response.isSuccessful && response.code() != 404) {
            error(response.body()?.error ?: "Could not delete note (HTTP ${response.code()})")
        }
        dao.deleteAnnotation(AnnotationType.NOTE, noteId)
        logger.i("Annotations", "Deleted note id=$noteId for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Delete note id=$noteId failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
    }

    private fun decodePositionObject(positionJson: String?): JsonObject? {
        if (positionJson.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<JsonObject>(positionJson) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }
}
