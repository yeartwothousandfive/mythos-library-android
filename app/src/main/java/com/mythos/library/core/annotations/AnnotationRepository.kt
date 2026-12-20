package com.mythos.library.core.annotations

import androidx.room.withTransaction
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.AnnotationItemDto
import com.mythos.library.core.network.CreateBookmarkRequestDto
import com.mythos.library.core.network.CreateHighlightRequestDto
import com.mythos.library.core.network.CreateNoteRequestDto
import com.mythos.library.core.network.DeleteAnnotationResponseDto
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.UpdateBookmarkRequestDto
import com.mythos.library.core.network.UpdateHighlightRequestDto
import com.mythos.library.core.network.UpdateNoteRequestDto
import com.mythos.library.core.sync.SyncMappers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import retrofit2.Response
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
    private val logger: AppLogger,
) {

    suspend fun refreshBookAnnotations(bookId: Long): Result<Unit> = runCatching {
        val response = api.listBookAnnotations(bookId)
        if (!response.isSuccessful) {
            error("HTTP ${response.code()}")
        }
        val payload = response.body()?.annotations ?: error("Empty annotations payload")
        val entities = SyncMappers.toAnnotationEntities(payload)
        db.withTransaction {
            dao.deleteAnnotationsForBook(bookId)
            if (entities.isNotEmpty()) {
                dao.upsertAnnotations(entities)
            }
        }
        logger.d("Annotations", "Refreshed ${entities.size} annotation(s) for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Could not refresh annotations for bookId=$bookId: ${err.shortMessage()}")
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
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.BOOKMARK,
        actionLabel = "save bookmark",
        logContext = "Create bookmark failed for bookId=$bookId",
        onSuccessLog = { entity -> "Created bookmark id=${entity.id} for bookId=$bookId" },
        call = {
            val posObj = AnnotationHelpers.parsePositionObject(positionJson)
                ?: error("Bookmark position is unavailable.")
            val cleanLabel = label.trim().take(AnnotationType.MAX_LABEL_CHARS)
                .ifEmpty { locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS).orEmpty().ifEmpty { "Bookmark" } }
            val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }
            api.createBookmark(
                bookId = bookId,
                body = CreateBookmarkRequestDto(
                    fileId = fileId,
                    format = format,
                    label = cleanLabel,
                    position = posObj,
                    locationLabel = cleanLoc,
                ),
            )
        },
        extractItem = { it?.bookmark },
        extractError = { it?.error },
    )

    suspend fun updateBookmark(
        bookId: Long,
        bookmarkId: Long,
        label: String,
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.BOOKMARK,
        actionLabel = "rename bookmark",
        logContext = "Update bookmark id=$bookmarkId failed",
        onSuccessLog = { entity -> "Updated bookmark id=${entity.id} for bookId=$bookId" },
        call = {
            val cleanLabel = label.trim().take(AnnotationType.MAX_LABEL_CHARS)
            require(cleanLabel.isNotEmpty()) { "Bookmark label cannot be empty." }
            api.updateBookmark(
                bookId = bookId,
                itemId = bookmarkId,
                body = UpdateBookmarkRequestDto(label = cleanLabel),
            )
        },
        extractItem = { it?.bookmark },
        extractError = { it?.error },
    )

    suspend fun deleteBookmark(bookId: Long, bookmarkId: Long): Result<Unit> = executeDelete(
        type = AnnotationType.BOOKMARK,
        itemId = bookmarkId,
        bookId = bookId,
        call = { api.deleteBookmark(bookId = bookId, itemId = bookmarkId) },
    )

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
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.HIGHLIGHT,
        actionLabel = "save highlight",
        logContext = "Create highlight failed for bookId=$bookId",
        onSuccessLog = { entity -> "Created ${color.key} highlight id=${entity.id} for bookId=$bookId" },
        call = {
            val cleanText = selectedText.trim().take(AnnotationType.MAX_SELECTED_TEXT_CHARS)
            require(cleanText.isNotEmpty()) { "Highlight passage cannot be empty." }
            val posObj = AnnotationHelpers.parsePositionObject(positionJson)
                ?: JsonObject(mapOf("manual" to JsonPrimitive(true)))
            val cleanNote = note?.trim()?.take(AnnotationType.MAX_NOTE_CHARS)?.ifEmpty { null }
            val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }
            api.createHighlight(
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
        },
        extractItem = { it?.highlight },
        extractError = { it?.error },
    )

    suspend fun updateHighlight(
        bookId: Long,
        highlightId: Long,
        color: HighlightColor,
        note: String?,
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.HIGHLIGHT,
        actionLabel = "update highlight",
        logContext = "Update highlight id=$highlightId failed",
        onSuccessLog = { entity -> "Updated highlight id=${entity.id} (color=${color.key}) for bookId=$bookId" },
        call = {
            val cleanNote = note?.trim()?.take(AnnotationType.MAX_NOTE_CHARS).orEmpty()
            api.updateHighlight(
                bookId = bookId,
                itemId = highlightId,
                body = UpdateHighlightRequestDto(color = color.key, note = cleanNote),
            )
        },
        extractItem = { it?.highlight },
        extractError = { it?.error },
    )

    suspend fun deleteHighlight(bookId: Long, highlightId: Long): Result<Unit> = executeDelete(
        type = AnnotationType.HIGHLIGHT,
        itemId = highlightId,
        bookId = bookId,
        call = { api.deleteHighlight(bookId = bookId, itemId = highlightId) },
    )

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
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.NOTE,
        actionLabel = "save note",
        logContext = "Create note failed for bookId=$bookId",
        onSuccessLog = { entity -> "Created note id=${entity.id} for bookId=$bookId" },
        call = {
            val cleanBody = body.trim().take(AnnotationType.MAX_NOTE_CHARS)
            require(cleanBody.isNotEmpty()) { "Note text cannot be empty." }
            val cleanTitle = title?.trim()?.take(AnnotationType.MAX_TITLE_CHARS)?.ifEmpty { null }
            val cleanLoc = locationLabel?.trim()?.take(AnnotationType.MAX_LABEL_CHARS)?.ifEmpty { null }
            val posObj = AnnotationHelpers.parsePositionObject(positionJson)
            api.createNote(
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
        },
        extractItem = { it?.note },
        extractError = { it?.error },
    )

    suspend fun updateNote(
        bookId: Long,
        noteId: Long,
        title: String?,
        body: String,
    ): Result<AnnotationEntity> = executeUpsert(
        fallbackType = AnnotationType.NOTE,
        actionLabel = "update note",
        logContext = "Update note id=$noteId failed",
        onSuccessLog = { entity -> "Updated note id=${entity.id} for bookId=$bookId" },
        call = {
            val cleanBody = body.trim().take(AnnotationType.MAX_NOTE_CHARS)
            require(cleanBody.isNotEmpty()) { "Note text cannot be empty." }
            val cleanTitle = title?.trim()?.take(AnnotationType.MAX_TITLE_CHARS).orEmpty()
            api.updateNote(
                bookId = bookId,
                itemId = noteId,
                body = UpdateNoteRequestDto(title = cleanTitle, body = cleanBody),
            )
        },
        extractItem = { it?.note },
        extractError = { it?.error },
    )

    suspend fun deleteNote(bookId: Long, noteId: Long): Result<Unit> = executeDelete(
        type = AnnotationType.NOTE,
        itemId = noteId,
        bookId = bookId,
        call = { api.deleteNote(bookId = bookId, itemId = noteId) },
    )

    suspend fun deleteAnnotation(item: AnnotationEntity): Result<Unit> = when (item.type) {
        AnnotationType.HIGHLIGHT -> deleteHighlight(item.bookId, item.id)
        AnnotationType.NOTE -> deleteNote(item.bookId, item.id)
        else -> deleteBookmark(item.bookId, item.id)
    }

    // -------------------------------------------------------------------------
    // Shared CRUD execution helpers
    // -------------------------------------------------------------------------

    private suspend fun <Resp> executeUpsert(
        fallbackType: String,
        actionLabel: String,
        logContext: String,
        onSuccessLog: (AnnotationEntity) -> String,
        call: suspend () -> Response<Resp>,
        extractItem: (Resp?) -> AnnotationItemDto?,
        extractError: (Resp?) -> String?,
    ): Result<AnnotationEntity> = runCatching {
        val response = call()
        val body = response.body()
        val item = extractItem(body)
        if (!response.isSuccessful || item == null) {
            error(extractError(body) ?: "Could not $actionLabel (HTTP ${response.code()})")
        }
        val entity = SyncMappers.toAnnotationEntity(item, fallbackType)
        dao.upsertAnnotations(listOf(entity))
        logger.i("Annotations", onSuccessLog(entity))
        entity
    }.onFailure { err ->
        logger.w("Annotations", "$logContext: ${err.shortMessage()}", err)
    }

    private suspend fun executeDelete(
        type: String,
        itemId: Long,
        bookId: Long,
        call: suspend () -> Response<DeleteAnnotationResponseDto>,
    ): Result<Unit> = runCatching {
        val response = call()
        if (!response.isSuccessful && response.code() != 404) {
            error(response.body()?.error ?: "Could not delete $type (HTTP ${response.code()})")
        }
        dao.deleteAnnotation(type, itemId)
        logger.i("Annotations", "Deleted $type id=$itemId for bookId=$bookId")
    }.onFailure { err ->
        logger.w("Annotations", "Delete $type id=$itemId failed: ${err.shortMessage()}", err)
    }
}
