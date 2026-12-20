package com.mythos.library.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.ReadingProgressEntity
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.ReadingProgressDto
import com.mythos.library.core.network.SaveProgressRequestDto
import com.mythos.library.core.network.SaveProgressResponseDto
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.transfer.TransferManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject

enum class ReaderTheme(
    val label: String,
    val bgHex: String,
    val fgHex: String,
    val bgArgb: Long,
    val fgArgb: Long,
) {
    LIGHT("Paper", "#F9F4EC", "#141E25", 0xFFF9F4EC, 0xFF141E25),
    SEPIA("Parchment", "#E5D5B8", "#141E25", 0xFFE5D5B8, 0xFF141E25),
    DARK("Void Night", "#141E25", "#E5D5B8", 0xFF141E25, 0xFFE5D5B8),
    AMOLED("AMOLED", "#000000", "#E5D5B8", 0xFF000000, 0xFFE5D5B8),
}

data class ReaderUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val book: BookEntity? = null,
    val file: BookFileEntity? = null,
    val localFile: File? = null,
    val initialPositionJson: String? = null,
    val currentPositionJson: String? = null,
    val currentPercent: Double = 0.0,
    val currentLabel: String = "",
    val baseUpdatedAt: String? = null,
    val conflictProgress: ReadingProgressDto? = null,
    val theme: ReaderTheme = ReaderTheme.DARK,
    val fontSizeSp: Int = 18,
    val continuousScroll: Boolean = false,
    val comicRtl: Boolean = false,
    val bookmarks: List<AnnotationEntity> = emptyList(),
    val highlights: List<AnnotationEntity> = emptyList(),
    val notes: List<AnnotationEntity> = emptyList(),
    val isSavingAnnotation: Boolean = false,
    val statusNotice: String? = null,
    val jumpPositionJson: String? = null,
) {
    val totalAnnotationsCount: Int
        get() = bookmarks.size + highlights.size + notes.size

    val isNearCurrentBookmark: Boolean
        get() = bookmarks.any { bm ->
            AnnotationHelpers.isNearBookmark(
                bookmarkPositionJson = bm.positionJson,
                currentPositionJson = currentPositionJson,
                currentFraction = currentPercent / 100.0,
            )
        }
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val dao: MythosDao,
    private val api: MythosApiService,
    private val annotationRepository: AnnotationRepository,
    private val syncManager: SyncManager,
    val transferManager: TransferManager,
    private val json: Json,
    private val logger: AppLogger,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var saveJob: Job? = null
    private var annotationsJob: Job? = null

    fun load(bookId: Long, fileId: Long, initialTargetPositionJson: String? = null) {
        annotationsJob?.cancel()
        // This ViewModel is Activity-scoped and reused across reader sessions: drop the previous
        // book's state (file, position, annotations) so its renderer never flashes for the new book.
        // Reader appearance preferences are kept.
        _uiState.update {
            ReaderUiState(
                isLoading = true,
                theme = it.theme,
                fontSizeSp = it.fontSizeSp,
                continuousScroll = it.continuousScroll,
                comicRtl = it.comicRtl,
            )
        }
        viewModelScope.launch {
            val book = dao.observeBook(bookId).first()
            val file = dao.getFileById(fileId)
            val download = dao.getDownloadByFileId(fileId)
            val localFile = download?.takeIf { it.status == TransferManager.STATUS_COMPLETED }?.let { File(it.localPath) }

            if (book == null || file == null || localFile == null || !localFile.exists()) {
                logger.w("Reader", "Cannot open reader for bookId=$bookId fileId=$fileId: local file missing")
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = "Download this file first before opening the built-in reader.",
                    )
                }
                return@launch
            }
            logger.i("Reader", "Opened bookId=$bookId fileId=$fileId (${file.format.uppercase()})")

            val savedProgress = dao.getProgressForBookFormat(bookId, file.format)
            val startPosJson = initialTargetPositionJson?.takeIf { it.isNotBlank() } ?: savedProgress?.positionJson
            val initialAnnotations = dao.observeAnnotationsForBook(bookId).first()
            val (bms, hls, nts) = partitionAnnotationsForFormat(initialAnnotations, file.format)

            _uiState.update {
                it.copy(
                    isLoading = false,
                    book = book,
                    file = file,
                    localFile = localFile,
                    initialPositionJson = startPosJson,
                    currentPositionJson = startPosJson,
                    currentPercent = savedProgress?.progressPercent ?: 0.0,
                    currentLabel = savedProgress?.locationLabel.orEmpty(),
                    baseUpdatedAt = savedProgress?.updatedAt,
                    bookmarks = bms,
                    highlights = hls,
                    notes = nts,
                )
            }

            // Live-observe Room annotations for this book so edits and syncs reflect immediately.
            annotationsJob = viewModelScope.launch {
                dao.observeAnnotationsForBook(bookId).collect { list ->
                    val (liveBms, liveHls, liveNts) = partitionAnnotationsForFormat(list, file.format)
                    _uiState.update {
                        it.copy(
                            bookmarks = liveBms,
                            highlights = liveHls,
                            notes = liveNts,
                        )
                    }
                }
            }

            // Refresh book annotations from server in the background when online.
            viewModelScope.launch {
                annotationRepository.refreshBookAnnotations(bookId)
            }
        }
    }

    fun onPositionChanged(positionJson: String, percent: Double, label: String) {
        val clampedPercent = percent.coerceIn(0.0, 100.0)
        _uiState.update {
            it.copy(
                currentPositionJson = positionJson,
                currentPercent = clampedPercent,
                currentLabel = label,
            )
        }

        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(2_000L)
            persistProgress(force = false)
        }
    }

    fun logEngineEvent(level: LogLevel, message: String, throwable: Throwable? = null) {
        logger.log(level, "Reader", message, throwable)
    }

    fun flushProgressNow() {
        saveJob?.cancel()
        viewModelScope.launch {
            logger.d("Reader", "Flushing reading progress")
            persistProgress(force = false)
        }
    }

    fun acceptServerConflictPosition() {
        val server = _uiState.value.conflictProgress ?: return
        val posJson = server.position?.toString() ?: return
        logger.i("Reader", "Accepted remote conflict position (${server.progressPercent?.toInt() ?: 0}%)")
        _uiState.update {
            it.copy(
                conflictProgress = null,
                currentPositionJson = posJson,
                currentPercent = server.progressPercent ?: it.currentPercent,
                currentLabel = server.locationLabel ?: it.currentLabel,
                baseUpdatedAt = server.updatedAt,
                jumpPositionJson = posJson,
                statusNotice = "Jumped to latest device position",
            )
        }
    }

    fun keepLocalConflictPosition() {
        logger.i("Reader", "Kept local position over remote conflict; force-saving")
        _uiState.update { it.copy(conflictProgress = null) }
        viewModelScope.launch {
            persistProgress(force = true)
        }
    }

    fun consumeJumpPosition() {
        _uiState.update { it.copy(jumpPositionJson = null) }
    }

    fun jumpToAnnotation(annotation: AnnotationEntity) {
        if (!AnnotationHelpers.isJumpablePosition(annotation.positionJson)) return
        val pos = annotation.positionJson ?: return
        _uiState.update { it.copy(jumpPositionJson = pos) }
    }

    fun findHighlightById(highlightId: Long): AnnotationEntity? =
        _uiState.value.highlights.firstOrNull { it.id == highlightId }

    fun setTheme(theme: ReaderTheme) {
        _uiState.update { it.copy(theme = theme) }
    }

    fun adjustFontSize(delta: Int) {
        _uiState.update { it.copy(fontSizeSp = (it.fontSizeSp + delta).coerceIn(13, 30)) }
    }

    fun setContinuousScroll(enabled: Boolean) {
        _uiState.update { it.copy(continuousScroll = enabled) }
    }

    fun toggleComicRtl() {
        _uiState.update { it.copy(comicRtl = !it.comicRtl) }
    }

    fun consumeNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun notifyCopiedToClipboard() {
        _uiState.update { it.copy(statusNotice = "Copied to clipboard") }
    }

    // -------------------------------------------------------------------------
    // Bookmarks, Highlights & Notes CRUD
    // -------------------------------------------------------------------------

    fun addBookmarkHere(customLabel: String = "") {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file ?: return
        val posJson = state.currentPositionJson
        if (posJson.isNullOrBlank()) {
            _uiState.update { it.copy(statusNotice = "Wait for the book to finish loading") }
            return
        }
        val locLabel = state.currentLabel.ifBlank { "${state.currentPercent.toInt()}%" }
        val finalLabel = customLabel.trim().ifEmpty { locLabel }

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.createBookmark(
                bookId = book.id,
                fileId = file.id,
                format = file.format,
                label = finalLabel,
                positionJson = posJson,
                locationLabel = locLabel,
            ).onSuccess { saved ->
                _uiState.update {
                    it.copy(
                        isSavingAnnotation = false,
                        statusNotice = "Bookmarked: ${saved.label ?: finalLabel}",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSavingAnnotation = false,
                        statusNotice = err.localizedMessage ?: "Could not save bookmark",
                    )
                }
            }
        }
    }

    fun updateBookmark(bookmark: AnnotationEntity, label: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.updateBookmark(bookmark.bookId, bookmark.id, label)
                .onSuccess {
                    _uiState.update { it.copy(isSavingAnnotation = false, statusNotice = "Bookmark renamed") }
                    onDone()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSavingAnnotation = false,
                            statusNotice = err.localizedMessage ?: "Could not rename bookmark",
                        )
                    }
                }
        }
    }

    fun deleteBookmark(bookmark: AnnotationEntity) {
        viewModelScope.launch {
            annotationRepository.deleteBookmark(bookmark.bookId, bookmark.id)
                .onSuccess {
                    _uiState.update { it.copy(statusNotice = "Bookmark removed") }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(statusNotice = err.localizedMessage ?: "Could not delete bookmark")
                    }
                }
        }
    }

    fun createHighlight(
        selectedText: String,
        color: HighlightColor,
        note: String?,
        positionJson: String?,
        locationLabel: String?,
        onDone: () -> Unit = {},
    ) {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file
        val effectivePos = positionJson?.takeIf { it.isNotBlank() } ?: state.currentPositionJson
        val effectiveLoc = locationLabel?.takeIf { it.isNotBlank() }
            ?: state.currentLabel.takeIf { it.isNotBlank() }

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.createHighlight(
                bookId = book.id,
                fileId = file?.id,
                format = file?.format,
                selectedText = selectedText,
                color = color,
                note = note,
                positionJson = effectivePos,
                locationLabel = effectiveLoc,
            ).onSuccess {
                _uiState.update { it.copy(isSavingAnnotation = false, statusNotice = "Highlight saved") }
                onDone()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSavingAnnotation = false,
                        statusNotice = err.localizedMessage ?: "Could not save highlight",
                    )
                }
            }
        }
    }

    fun updateHighlight(
        highlight: AnnotationEntity,
        color: HighlightColor,
        note: String,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.updateHighlight(highlight.bookId, highlight.id, color, note)
                .onSuccess {
                    _uiState.update { it.copy(isSavingAnnotation = false, statusNotice = "Highlight updated") }
                    onDone()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSavingAnnotation = false,
                            statusNotice = err.localizedMessage ?: "Could not update highlight",
                        )
                    }
                }
        }
    }

    fun deleteHighlight(highlight: AnnotationEntity) {
        viewModelScope.launch {
            annotationRepository.deleteHighlight(highlight.bookId, highlight.id)
                .onSuccess {
                    _uiState.update { it.copy(statusNotice = "Highlight deleted") }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(statusNotice = err.localizedMessage ?: "Could not delete highlight")
                    }
                }
        }
    }

    fun createNote(title: String?, body: String, onDone: () -> Unit = {}) {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file
        val locLabel = state.currentLabel.takeIf { it.isNotBlank() }

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.createNote(
                bookId = book.id,
                fileId = file?.id,
                format = file?.format,
                title = title,
                body = body,
                positionJson = state.currentPositionJson,
                locationLabel = locLabel,
            ).onSuccess {
                _uiState.update { it.copy(isSavingAnnotation = false, statusNotice = "Note saved") }
                onDone()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSavingAnnotation = false,
                        statusNotice = err.localizedMessage ?: "Could not save note",
                    )
                }
            }
        }
    }

    fun updateNote(
        note: AnnotationEntity,
        title: String,
        body: String,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAnnotation = true) }
            annotationRepository.updateNote(note.bookId, note.id, title, body)
                .onSuccess {
                    _uiState.update { it.copy(isSavingAnnotation = false, statusNotice = "Note updated") }
                    onDone()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSavingAnnotation = false,
                            statusNotice = err.localizedMessage ?: "Could not update note",
                        )
                    }
                }
        }
    }

    fun deleteNote(note: AnnotationEntity) {
        viewModelScope.launch {
            annotationRepository.deleteNote(note.bookId, note.id)
                .onSuccess {
                    _uiState.update { it.copy(statusNotice = "Note deleted") }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(statusNotice = err.localizedMessage ?: "Could not delete note")
                    }
                }
        }
    }

    fun deleteAnnotation(annotation: AnnotationEntity) {
        when (annotation.type) {
            AnnotationType.BOOKMARK -> deleteBookmark(annotation)
            AnnotationType.HIGHLIGHT -> deleteHighlight(annotation)
            AnnotationType.NOTE -> deleteNote(annotation)
        }
    }

    private fun partitionAnnotationsForFormat(
        all: List<AnnotationEntity>,
        format: String,
    ): Triple<List<AnnotationEntity>, List<AnnotationEntity>, List<AnnotationEntity>> {
        val matchingFormat = all.filter { ann ->
            ann.format == null || ann.format.equals(format, ignoreCase = true)
        }
        return Triple(
            matchingFormat.filter { it.type == AnnotationType.BOOKMARK },
            matchingFormat.filter { it.type == AnnotationType.HIGHLIGHT },
            matchingFormat.filter { it.type == AnnotationType.NOTE },
        )
    }

    private suspend fun persistProgress(force: Boolean) {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file ?: return
        val posJson = state.currentPositionJson ?: return
        val posObj = runCatching { json.decodeFromString<JsonObject>(posJson) }.onFailure { err ->
            logger.w("Reader", "Skipping progress persist for bookId=${book.id}: invalid position JSON", err)
        }.getOrNull() ?: return
        val nowUtc = UTC_FMT.format(Instant.now())

        dao.upsertReadingProgress(
            listOf(
                ReadingProgressEntity(
                    bookId = book.id,
                    bookFileId = file.id,
                    format = file.format,
                    positionJson = posJson,
                    locationLabel = state.currentLabel.ifBlank { null },
                    progressPercent = state.currentPercent,
                    updatedAt = nowUtc,
                ),
            ),
        )
        dao.updateBookProgressPercent(book.id, state.currentPercent)

        val request = SaveProgressRequestDto(
            fileId = file.id,
            format = file.format,
            position = posObj,
            label = state.currentLabel.ifBlank { null },
            percent = state.currentPercent,
            baseUpdatedAt = state.baseUpdatedAt,
            force = force,
        )

        runCatching {
            api.saveProgress(book.id, request)
        }.onSuccess { response ->
            when {
                response.isSuccessful -> {
                    val serverUpdatedAt = response.body()?.updatedAt ?: nowUtc
                    logger.d("Reader", "Saved remote progress for bookId=${book.id} (${state.currentPercent.toInt()}%, force=$force)")
                    _uiState.update { it.copy(baseUpdatedAt = serverUpdatedAt) }
                }
                response.code() == 409 -> {
                    logger.w("Reader", "Progress conflict (HTTP 409) for bookId=${book.id}")
                    val conflictBody = response.errorBody()?.string()?.let { raw ->
                        runCatching { json.decodeFromString<SaveProgressResponseDto>(raw) }
                            .onFailure { err -> logger.w("Reader", "Failed to parse 409 conflict payload", err) }
                            .getOrNull()
                    }
                    if (conflictBody?.serverProgress != null) {
                        _uiState.update { it.copy(conflictProgress = conflictBody.serverProgress) }
                    }
                }
                else -> {
                    logger.w("Reader", "Progress save HTTP ${response.code()} for bookId=${book.id}; queued in outbox")
                    syncManager.enqueueProgressSave(book.id, request)
                }
            }
        }.onFailure { err ->
            logger.w("Reader", "Progress save offline/failed for bookId=${book.id}; queued in outbox (${err.localizedMessage ?: err.javaClass.simpleName})")
            syncManager.enqueueProgressSave(book.id, request)
        }
    }

    private companion object {
        val UTC_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneOffset.UTC)
    }
}
