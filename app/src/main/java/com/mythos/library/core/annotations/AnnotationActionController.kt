package com.mythos.library.core.annotations

import com.mythos.library.core.database.AnnotationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Reusable ViewModel delegate that executes annotation CRUD operations with unified
 * saving state and user-facing notice messages across MainShell and BookDetail screens.
 */
class AnnotationActionController(
    private val scope: CoroutineScope,
    private val repository: AnnotationRepository,
    private val onNotice: (String) -> Unit,
) {
    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    fun createManualHighlight(
        bookId: Long,
        selectedText: String,
        color: HighlightColor,
        note: String?,
        locationLabel: String?,
        onDone: () -> Unit,
    ) = runSaving(
        successMessage = "Highlight saved",
        fallbackError = "Could not save highlight",
        onDone = onDone,
    ) {
        repository.createHighlight(
            bookId = bookId,
            fileId = null,
            format = null,
            selectedText = selectedText,
            color = color,
            note = note,
            positionJson = null,
            locationLabel = locationLabel,
        )
    }

    fun updateHighlight(
        item: AnnotationEntity,
        color: HighlightColor,
        note: String,
        onDone: () -> Unit,
    ) = runSaving(
        successMessage = "Highlight updated",
        fallbackError = "Could not update highlight",
        onDone = onDone,
    ) {
        repository.updateHighlight(item.bookId, item.id, color, note)
    }

    fun createNote(
        bookId: Long,
        title: String?,
        body: String,
        onDone: () -> Unit,
    ) = runSaving(
        successMessage = "Note saved",
        fallbackError = "Could not save note",
        onDone = onDone,
    ) {
        repository.createNote(
            bookId = bookId,
            fileId = null,
            format = null,
            title = title,
            body = body,
            positionJson = null,
            locationLabel = null,
        )
    }

    fun updateNote(
        item: AnnotationEntity,
        title: String,
        body: String,
        onDone: () -> Unit,
    ) = runSaving(
        successMessage = "Note updated",
        fallbackError = "Could not update note",
        onDone = onDone,
    ) {
        repository.updateNote(item.bookId, item.id, title, body)
    }

    fun updateBookmark(
        item: AnnotationEntity,
        label: String,
        onDone: () -> Unit,
    ) = runSaving(
        successMessage = "Bookmark renamed",
        fallbackError = "Could not rename bookmark",
        onDone = onDone,
    ) {
        repository.updateBookmark(item.bookId, item.id, label)
    }

    fun deleteAnnotation(item: AnnotationEntity) {
        scope.launch {
            repository.deleteAnnotation(item)
                .onSuccess {
                    onNotice(
                        when (item.type) {
                            AnnotationType.HIGHLIGHT -> "Highlight deleted"
                            AnnotationType.NOTE -> "Note deleted"
                            else -> "Bookmark removed"
                        },
                    )
                }
                .onFailure { err ->
                    onNotice(err.localizedMessage ?: "Could not delete annotation")
                }
        }
    }

    private fun <T> runSaving(
        successMessage: String,
        fallbackError: String,
        onDone: () -> Unit,
        block: suspend () -> Result<T>,
    ) {
        scope.launch {
            _isSaving.value = true
            block()
                .onSuccess {
                    _isSaving.value = false
                    onNotice(successMessage)
                    onDone()
                }
                .onFailure { err ->
                    _isSaving.value = false
                    onNotice(err.localizedMessage ?: fallbackError)
                }
        }
    }
}
