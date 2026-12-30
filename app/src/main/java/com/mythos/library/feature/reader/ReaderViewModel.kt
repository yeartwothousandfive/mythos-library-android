package com.mythos.library.feature.reader

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.crypto.SecureAuthStore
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
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.ReaderChapterItem
import com.mythos.library.feature.reader.engine.ReaderTocBuilder
import com.mythos.library.feature.reader.tts.NarratorBookSource
import com.mythos.library.feature.reader.tts.NarratorController
import com.mythos.library.feature.reader.tts.NarratorUiState
import com.mythos.library.feature.reader.tts.VoiceModelRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import javax.inject.Inject

enum class ReaderTheme(
    val label: String,
    val bgArgb: Long,
    val fgArgb: Long,
) {
    LIGHT("Paper", 0xFFF9F4EC, 0xFF141E25),
    SEPIA("Parchment", 0xFFE5D5B8, 0xFF141E25),
    DARK("Void Night", 0xFF141E25, 0xFFE5D5B8),
    AMOLED("AMOLED", 0xFF000000, 0xFFE5D5B8),
}

private data class ReaderSessionKey(
    val bookId: Long,
    val fileId: Long,
    val initialTargetPositionJson: String?,
)

data class ReaderUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val serverUrl: String = "",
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
    val chapters: List<ReaderChapterItem> = emptyList(),
    val activeChapterIndex: Int = -1,
    val totalPages: Int = 0,
    val currentPageIndex: Int = 0,
    val isSavingAnnotation: Boolean = false,
    val statusNotice: String? = null,
    val jumpPositionJson: String? = null,
) {
    val totalAnnotationsCount: Int
        get() = bookmarks.size + highlights.size + notes.size

    val canGoPrevChapter: Boolean
        get() = when {
            chapters.isNotEmpty() -> activeChapterIndex > 0
            totalPages > 1 -> currentPageIndex > 0
            else -> false
        }

    val canGoNextChapter: Boolean
        get() = when {
            chapters.isNotEmpty() -> activeChapterIndex in 0 until chapters.lastIndex
            totalPages > 1 -> currentPageIndex in 0 until (totalPages - 1)
            else -> false
        }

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
    @ApplicationContext appContext: Context,
    private val dao: MythosDao,
    private val api: MythosApiService,
    private val authStore: SecureAuthStore,
    private val annotationRepository: AnnotationRepository,
    private val syncManager: SyncManager,
    val transferManager: TransferManager,
    val voiceModelRepository: VoiceModelRepository,
    private val json: Json,
    private val logger: AppLogger,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    val narrator: NarratorController = NarratorController(
        context = appContext,
        scope = viewModelScope,
        voiceRepository = voiceModelRepository,
        logger = logger,
        onSyncPosition = { posJson, percent, label, jumpReader ->
            onPositionChanged(posJson, percent, label)
            if (jumpReader) {
                _uiState.update { it.copy(jumpPositionJson = posJson) }
            }
        },
    )

    val narratorState: StateFlow<NarratorUiState> = narrator.state

    private val progressCoordinator: ProgressSaveCoordinator = ProgressSaveCoordinator(
        scope = viewModelScope,
        onWorkStarted = { syncManager.acquireProgressSaveToken() },
        persist = ::persistProgress,
    )
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L
    private var activeSessionKey: ReaderSessionKey? = null
    private var attachedNarratorFileId: Long? = null
    private var loadedBookContent: BookContent? = null
    private var currentLocator: Locator? = null
    private var currentTxtParagraphIndex: Int = 0

    internal fun hasLoadedBookContent(): Boolean = loadedBookContent != null

    override fun onCleared() {
        flushProgressNow()
        loadJob?.cancel()
        loadJob = null
        activeSessionKey = null
        attachedNarratorFileId = null
        loadedBookContent = null
        narrator.release()
        super.onCleared()
    }

    fun onReaderDisposed() {
        flushProgressNow()
    }

    fun closeReader() {
        flushProgressNow()
        loadJob?.cancel()
        loadJob = null
        loadGeneration += 1
        activeSessionKey = null
        attachedNarratorFileId = null
        narrator.detachBook()
        loadedBookContent = null
        currentLocator = null
        currentTxtParagraphIndex = 0
        _uiState.update {
            ReaderUiState(
                isLoading = true,
                serverUrl = it.serverUrl,
                theme = it.theme,
                fontSizeSp = it.fontSizeSp,
                continuousScroll = it.continuousScroll,
                comicRtl = it.comicRtl,
            )
        }
    }

    fun load(bookId: Long, fileId: Long, initialTargetPositionJson: String? = null) {
        val requestedKey = ReaderSessionKey(bookId, fileId, initialTargetPositionJson)
        val current = _uiState.value
        val isSameSession =
            activeSessionKey == requestedKey &&
                current.error == null &&
                (loadJob?.isActive == true || (current.book?.id == bookId && current.file?.id == fileId))
        if (isSameSession) {
            // Preserve live narration and session state across config changes while reopening
            // recreated reader views at the latest position.
            val latestPos = current.currentPositionJson?.takeIf { it.isNotBlank() }
            if (latestPos != null && latestPos != current.initialPositionJson) {
                _uiState.update { it.copy(initialPositionJson = latestPos) }
            }
            return
        }

        progressCoordinator.cancelPendingDebounce()
        loadJob?.cancel()
        val generation = ++loadGeneration
        activeSessionKey = requestedKey
        attachedNarratorFileId = null
        narrator.detachBook()
        loadedBookContent = null
        currentLocator = null
        currentTxtParagraphIndex = 0
        // This ViewModel is Activity-scoped and reused across reader sessions: drop the previous
        // book's state (file, position, annotations) so its renderer never flashes for the new book.
        // Reader appearance preferences are kept.
        val serverUrl = authStore.snapshotServerUrl()
        _uiState.update {
            ReaderUiState(
                isLoading = true,
                serverUrl = serverUrl,
                theme = it.theme,
                fontSizeSp = it.fontSizeSp,
                continuousScroll = it.continuousScroll,
                comicRtl = it.comicRtl,
            )
        }
        loadJob =
            viewModelScope.launch {
                val book = dao.observeBook(bookId).first()
                val file = dao.getFileById(fileId)
                val download = dao.getDownloadByFileId(fileId)
                val localFile =
                    download
                        ?.takeIf { it.status == TransferManager.STATUS_COMPLETED }
                        ?.let { File(it.localPath) }
                if (loadGeneration != generation) return@launch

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
                val savedBaseUpdatedAt = savedProgress?.updatedAt?.takeIf { it.isNotBlank() }
                val startPosJson = initialTargetPositionJson?.takeIf { it.isNotBlank() } ?: savedProgress?.positionJson
                val initialAnnotations = dao.observeAnnotationsForBook(bookId).first()
                if (loadGeneration != generation) return@launch

                if (savedProgress != null && savedBaseUpdatedAt != null && initialTargetPositionJson.isNullOrBlank()) {
                    progressCoordinator.markSynced(bookId, fileId, savedProgress.positionJson)
                }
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
                        baseUpdatedAt = savedBaseUpdatedAt,
                        bookmarks = bms,
                        highlights = hls,
                        notes = nts,
                    )
                }

                // Live-observe Room annotations for this book so edits and syncs reflect immediately.
                launch {
                    dao.observeAnnotationsForBook(bookId).collect { list ->
                        if (loadGeneration != generation) return@collect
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
                launch {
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
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file ?: return
        progressCoordinator.schedule(
            ProgressSnapshot(
                bookId = book.id,
                fileId = file.id,
                format = file.format,
                positionJson = positionJson,
                percent = clampedPercent,
                label = label,
                force = false,
            ),
        )
    }

    fun logEngineEvent(level: LogLevel, message: String, throwable: Throwable? = null) {
        logger.log(level, "Reader", message, throwable)
    }

    fun flushProgressNow() {
        val snapshot = currentProgressSnapshot(force = false)
        if (snapshot == null) {
            progressCoordinator.cancelPendingDebounce()
            return
        }
        logger.d("Reader", "Flushing reading progress")
        progressCoordinator.flushNow(snapshot)
    }

    fun acceptServerConflictPosition() {
        val state = _uiState.value
        val server = state.conflictProgress ?: return
        val posJson = server.position?.toString() ?: return
        val book = state.book
        val file = state.file
        val acceptedPercent = server.progressPercent ?: state.currentPercent
        val acceptedLabel = server.locationLabel ?: state.currentLabel
        val acceptedUpdatedAt = server.updatedAt.takeIf { it.isNotBlank() }

        logger.i("Reader", "Accepted remote conflict position (${server.progressPercent?.toInt() ?: 0}%)")
        progressCoordinator.cancelPendingDebounce()
        if (book != null && file != null) {
            progressCoordinator.markSynced(book.id, file.id, posJson)
        }
        _uiState.update {
            it.copy(
                conflictProgress = null,
                currentPositionJson = posJson,
                currentPercent = acceptedPercent,
                currentLabel = acceptedLabel,
                baseUpdatedAt = acceptedUpdatedAt,
                jumpPositionJson = posJson,
                statusNotice = "Jumped to latest device position",
            )
        }
        if (book != null && file != null) {
            viewModelScope.launch {
                dao.upsertReadingProgress(
                    listOf(
                        ReadingProgressEntity(
                            bookId = book.id,
                            bookFileId = server.bookFileId ?: file.id,
                            format = file.format,
                            positionJson = posJson,
                            locationLabel = acceptedLabel.ifBlank { null },
                            progressPercent = acceptedPercent,
                            updatedAt = acceptedUpdatedAt.orEmpty(),
                        ),
                    ),
                )
                dao.updateBookProgressPercent(book.id, acceptedPercent)
            }
        }
    }

    fun keepLocalConflictPosition() {
        logger.i("Reader", "Kept local position over remote conflict; force-saving")
        _uiState.update { it.copy(conflictProgress = null) }
        val snapshot = currentProgressSnapshot(force = true) ?: return
        progressCoordinator.flushNow(snapshot)
    }

    private fun currentProgressSnapshot(force: Boolean): ProgressSnapshot? {
        val state = _uiState.value
        val book = state.book ?: return null
        val file = state.file ?: return null
        val posJson = state.currentPositionJson?.takeIf { it.isNotBlank() } ?: return null
        return ProgressSnapshot(
            bookId = book.id,
            fileId = file.id,
            format = file.format,
            positionJson = posJson,
            percent = state.currentPercent,
            label = state.currentLabel,
            force = force,
        )
    }

    fun consumeJumpPosition() {
        _uiState.update { it.copy(jumpPositionJson = null) }
    }

    fun jumpToAnnotation(annotation: AnnotationEntity) {
        if (!AnnotationHelpers.isJumpablePosition(annotation.positionJson)) return
        val pos = annotation.positionJson ?: return
        _uiState.update { it.copy(jumpPositionJson = pos) }
    }

    // -------------------------------------------------------------------------
    // Table of Contents, Progress Scrubber & Audiobook Listen Mode
    // -------------------------------------------------------------------------

    fun onReflowableBookLoaded(content: BookContent) {
        loadedBookContent = content
        val tocItems = ReaderTocBuilder.build(content)
        val activeIdx = currentLocator?.let { loc ->
            ReaderTocBuilder.activeItemIndex(tocItems, loc, content)
        } ?: if (tocItems.isNotEmpty()) 0 else -1
        val currentFileId = _uiState.value.file?.id
        val preserveSession = currentFileId != null && attachedNarratorFileId == currentFileId
        attachedNarratorFileId = currentFileId
        narrator.attachBook(NarratorBookSource.Reflowable(content), preserveSession = preserveSession)
        _uiState.update {
            it.copy(
                chapters = tocItems,
                activeChapterIndex = activeIdx,
            )
        }
    }

    fun onReflowableLocatorChanged(locator: Locator) {
        currentLocator = locator
        val state = _uiState.value
        val activeIdx = ReaderTocBuilder.activeItemIndex(state.chapters, locator, loadedBookContent)
        if (activeIdx != state.activeChapterIndex) {
            _uiState.update { it.copy(activeChapterIndex = activeIdx) }
        }
    }

    fun onTxtBookLoaded(paragraphs: List<String>) {
        val state = _uiState.value
        val title = state.book?.title ?: "Text Book"
        val currentFileId = state.file?.id
        val preserveSession = currentFileId != null && attachedNarratorFileId == currentFileId
        attachedNarratorFileId = currentFileId
        narrator.attachBook(NarratorBookSource.PlainText(paragraphs, title), preserveSession = preserveSession)
        _uiState.update { it.copy(totalPages = paragraphs.size) }
    }

    fun onPageMetaUpdated(totalPages: Int, currentIndex: Int) {
        currentTxtParagraphIndex = currentIndex
        _uiState.update {
            it.copy(
                totalPages = totalPages,
                currentPageIndex = currentIndex,
            )
        }
    }

    fun jumpToChapter(item: ReaderChapterItem) {
        val jumpJson = ReaderTocBuilder.encodeTocJumpJson(item)
        _uiState.update { it.copy(jumpPositionJson = jumpJson) }
        if (narrator.state.value.isActive) {
            narrator.jumpToChapter(item.chapterIndex, item.anchor)
        }
    }

    fun jumpToPrevChapter() {
        val state = _uiState.value
        if (state.chapters.isNotEmpty()) {
            val loc = currentLocator ?: Locator(0, 0, 0)
            val prev = ReaderTocBuilder.previousTarget(state.chapters, loc, loadedBookContent)
                ?: state.chapters.getOrNull(state.activeChapterIndex - 1)
                ?: return
            jumpToChapter(prev)
            return
        }
        val format = state.file?.format?.lowercase() ?: return
        if (state.totalPages > 1 && state.currentPageIndex > 0) {
            jumpToFixedPage(format, state.currentPageIndex - 1, state.totalPages)
        }
    }

    fun jumpToNextChapter() {
        val state = _uiState.value
        if (state.chapters.isNotEmpty()) {
            val loc = currentLocator ?: Locator(0, 0, 0)
            val next = ReaderTocBuilder.nextTarget(state.chapters, loc, loadedBookContent)
                ?: state.chapters.getOrNull(state.activeChapterIndex + 1)
                ?: return
            jumpToChapter(next)
            return
        }
        val format = state.file?.format?.lowercase() ?: return
        if (state.totalPages > 1 && state.currentPageIndex < state.totalPages - 1) {
            jumpToFixedPage(format, state.currentPageIndex + 1, state.totalPages)
        }
    }

    fun jumpToScrubFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f).toDouble()
        val content = loadedBookContent
        if (content != null) {
            val jumpJson = ReaderTocBuilder.encodeFractionJumpJson(content, clamped)
            _uiState.update { it.copy(jumpPositionJson = jumpJson) }
            return
        }
        val state = _uiState.value
        val format = state.file?.format?.lowercase() ?: return
        if (state.totalPages > 0) {
            val targetIdx = ((state.totalPages - 1) * clamped).roundToInt().coerceIn(0, state.totalPages - 1)
            jumpToFixedPage(format, targetIdx, state.totalPages)
        }
    }

    fun previewLabelForScrubFraction(fraction: Float): String {
        val clamped = fraction.coerceIn(0f, 1f).toDouble()
        val state = _uiState.value
        val content = loadedBookContent
        if (content != null) {
            return ReaderTocBuilder.labelForFraction(content, state.chapters, clamped)
        }
        if (state.totalPages > 0) {
            val targetIdx = ((state.totalPages - 1) * clamped).roundToInt().coerceIn(0, state.totalPages - 1)
            val unit = if (state.file?.format?.equals("txt", ignoreCase = true) == true) "Para" else "Page"
            return "$unit ${targetIdx + 1} / ${state.totalPages}"
        }
        return state.currentLabel
    }

    fun openAudiobookListenMode() {
        val state = _uiState.value
        val format = state.file?.format?.lowercase()
        val startLocator = when {
            loadedBookContent != null -> currentLocator ?: Locator(0, 0, 0)
            format == "txt" -> Locator(0, currentTxtParagraphIndex.coerceAtLeast(0), 0)
            else -> {
                _uiState.update { it.copy(statusNotice = "Listen mode is available for EPUB, MOBI, AZW3, and TXT books.") }
                return
            }
        }
        if (narrator.state.value.isActive) {
            if (!narrator.state.value.isPlaying) {
                narrator.play()
            }
        } else {
            narrator.openAtLocator(startLocator, startPlaying = true)
        }
    }

    private fun jumpToFixedPage(format: String, targetIndex: Int, totalCount: Int) {
        val safeIdx = targetIndex.coerceIn(0, (totalCount - 1).coerceAtLeast(0))
        val fraction = if (totalCount > 1) safeIdx.toDouble() / (totalCount - 1) else 1.0
        val posJson = when (format) {
            "pdf" -> ReaderHelpers.encodePdfPosition(safeIdx + 1)
            "cbz" -> ReaderHelpers.encodeCbzPosition(safeIdx, fraction)
            "txt" -> ReaderHelpers.encodeTxtPosition(safeIdx, fraction)
            else -> return
        }
        _uiState.update { it.copy(jumpPositionJson = posJson) }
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

    private fun <T> runAnnotationMutation(
        trackSaving: Boolean = true,
        fallbackError: String,
        onSuccessNotice: (T) -> String,
        onDone: () -> Unit = {},
        block: suspend () -> Result<T>,
    ) {
        viewModelScope.launch {
            if (trackSaving) _uiState.update { it.copy(isSavingAnnotation = true) }
            block()
                .onSuccess { value ->
                    _uiState.update {
                        it.copy(
                            isSavingAnnotation = if (trackSaving) false else it.isSavingAnnotation,
                            statusNotice = onSuccessNotice(value),
                        )
                    }
                    onDone()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSavingAnnotation = if (trackSaving) false else it.isSavingAnnotation,
                            statusNotice = err.localizedMessage ?: fallbackError,
                        )
                    }
                }
        }
    }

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

        runAnnotationMutation(
            fallbackError = "Could not save bookmark",
            onSuccessNotice = { saved -> "Bookmarked: ${saved.label ?: finalLabel}" },
        ) {
            annotationRepository.createBookmark(
                bookId = book.id,
                fileId = file.id,
                format = file.format,
                label = finalLabel,
                positionJson = posJson,
                locationLabel = locLabel,
            )
        }
    }

    fun updateBookmark(bookmark: AnnotationEntity, label: String, onDone: () -> Unit = {}) {
        runAnnotationMutation(
            fallbackError = "Could not rename bookmark",
            onSuccessNotice = { "Bookmark renamed" },
            onDone = onDone,
        ) {
            annotationRepository.updateBookmark(bookmark.bookId, bookmark.id, label)
        }
    }

    fun deleteBookmark(bookmark: AnnotationEntity) {
        runAnnotationMutation(
            trackSaving = false,
            fallbackError = "Could not delete bookmark",
            onSuccessNotice = { "Bookmark removed" },
        ) {
            annotationRepository.deleteBookmark(bookmark.bookId, bookmark.id)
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

        runAnnotationMutation(
            fallbackError = "Could not save highlight",
            onSuccessNotice = { "Highlight saved" },
            onDone = onDone,
        ) {
            annotationRepository.createHighlight(
                bookId = book.id,
                fileId = file?.id,
                format = file?.format,
                selectedText = selectedText,
                color = color,
                note = note,
                positionJson = effectivePos,
                locationLabel = effectiveLoc,
            )
        }
    }

    fun updateHighlight(
        highlight: AnnotationEntity,
        color: HighlightColor,
        note: String,
        onDone: () -> Unit = {},
    ) {
        runAnnotationMutation(
            fallbackError = "Could not update highlight",
            onSuccessNotice = { "Highlight updated" },
            onDone = onDone,
        ) {
            annotationRepository.updateHighlight(highlight.bookId, highlight.id, color, note)
        }
    }

    fun deleteHighlight(highlight: AnnotationEntity) {
        runAnnotationMutation(
            trackSaving = false,
            fallbackError = "Could not delete highlight",
            onSuccessNotice = { "Highlight deleted" },
        ) {
            annotationRepository.deleteHighlight(highlight.bookId, highlight.id)
        }
    }

    fun createNote(title: String?, body: String, onDone: () -> Unit = {}) {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file
        val locLabel = state.currentLabel.takeIf { it.isNotBlank() }

        runAnnotationMutation(
            fallbackError = "Could not save note",
            onSuccessNotice = { "Note saved" },
            onDone = onDone,
        ) {
            annotationRepository.createNote(
                bookId = book.id,
                fileId = file?.id,
                format = file?.format,
                title = title,
                body = body,
                positionJson = state.currentPositionJson,
                locationLabel = locLabel,
            )
        }
    }

    fun updateNote(
        note: AnnotationEntity,
        title: String,
        body: String,
        onDone: () -> Unit = {},
    ) {
        runAnnotationMutation(
            fallbackError = "Could not update note",
            onSuccessNotice = { "Note updated" },
            onDone = onDone,
        ) {
            annotationRepository.updateNote(note.bookId, note.id, title, body)
        }
    }

    fun deleteNote(note: AnnotationEntity) {
        runAnnotationMutation(
            trackSaving = false,
            fallbackError = "Could not delete note",
            onSuccessNotice = { "Note deleted" },
        ) {
            annotationRepository.deleteNote(note.bookId, note.id)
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

    private suspend fun persistProgress(snapshot: ProgressSnapshot): Boolean {
        val posObj = runCatching { json.decodeFromString<JsonObject>(snapshot.positionJson) }.onFailure { err ->
            logger.w("Reader", "Skipping progress persist for bookId=${snapshot.bookId}: invalid position JSON", err)
        }.getOrNull() ?: return false

        val existingRoom = dao.getProgressForBookFormat(snapshot.bookId, snapshot.format)
        val currentState = _uiState.value
        val stateBaseUpdatedAt = if (
            currentState.book?.id == snapshot.bookId &&
            currentState.file?.id == snapshot.fileId
        ) {
            currentState.baseUpdatedAt
        } else {
            null
        }
        val baseUpdatedAt = SyncMappers.latestTimestamp(existingRoom?.updatedAt, stateBaseUpdatedAt)

        // Preserve the last server-confirmed updatedAt in Room rather than overwriting it with
        // the device clock; the authentic server updated_at is written once HTTP 200 returns.
        dao.upsertReadingProgress(
            listOf(
                ReadingProgressEntity(
                    bookId = snapshot.bookId,
                    bookFileId = snapshot.fileId,
                    format = snapshot.format,
                    positionJson = snapshot.positionJson,
                    locationLabel = snapshot.label.ifBlank { null },
                    progressPercent = snapshot.percent,
                    updatedAt = baseUpdatedAt.orEmpty(),
                ),
            ),
        )
        dao.updateBookProgressPercent(snapshot.bookId, snapshot.percent)

        val request = SaveProgressRequestDto(
            fileId = snapshot.fileId,
            format = snapshot.format,
            position = posObj,
            label = snapshot.label.ifBlank { null },
            percent = snapshot.percent,
            baseUpdatedAt = baseUpdatedAt,
            force = snapshot.force,
        )

        val response = try {
            api.saveProgress(snapshot.bookId, request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.w(
                "Reader",
                "Progress save offline/failed for bookId=${snapshot.bookId}; queued in outbox (${err.shortMessage()})",
            )
            syncManager.enqueueProgressSave(snapshot.bookId, request)
            return false
        }

        return when {
            response.isSuccessful -> {
                val serverUpdatedAt = response.body()?.updatedAt?.takeIf { it.isNotBlank() }
                logger.d(
                    "Reader",
                    "Saved remote progress for bookId=${snapshot.bookId} (${snapshot.percent.toInt()}%, force=${snapshot.force})",
                )
                if (serverUpdatedAt != null) {
                    dao.updateProgressUpdatedAt(snapshot.bookId, snapshot.format, serverUpdatedAt)
                    _uiState.update { st ->
                        if (st.book?.id == snapshot.bookId && st.file?.id == snapshot.fileId) {
                            st.copy(baseUpdatedAt = serverUpdatedAt)
                        } else {
                            st
                        }
                    }
                }
                true
            }
            response.code() == 409 -> {
                logger.w("Reader", "Progress conflict (HTTP 409) for bookId=${snapshot.bookId}")
                val conflictBody = response.errorBody()?.string()?.let { raw ->
                    runCatching { json.decodeFromString<SaveProgressResponseDto>(raw) }
                        .onFailure { err -> logger.w("Reader", "Failed to parse 409 conflict payload", err) }
                        .getOrNull()
                }
                if (conflictBody?.serverProgress != null) {
                    _uiState.update { st ->
                        if (st.book?.id == snapshot.bookId && st.file?.id == snapshot.fileId) {
                            st.copy(conflictProgress = conflictBody.serverProgress)
                        } else {
                            st
                        }
                    }
                }
                false
            }
            SyncManager.isTerminalClientError(response.code()) -> {
                logger.w(
                    "Reader",
                    "Progress save rejected with terminal HTTP ${response.code()} for bookId=${snapshot.bookId}; not queueing",
                )
                false
            }
            else -> {
                logger.w("Reader", "Progress save HTTP ${response.code()} for bookId=${snapshot.bookId}; queued in outbox")
                syncManager.enqueueProgressSave(snapshot.bookId, request)
                false
            }
        }
    }
}
