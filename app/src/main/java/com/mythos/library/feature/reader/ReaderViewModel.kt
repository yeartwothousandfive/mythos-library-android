package com.mythos.library.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.ReadingProgressEntity
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.network.CreateBookmarkRequestDto
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.ReadingProgressDto
import com.mythos.library.core.network.SaveProgressRequestDto
import com.mythos.library.core.network.SaveProgressResponseDto
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.sync.SyncMappers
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
    val statusNotice: String? = null,
    val jumpPositionJson: String? = null,
)

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val dao: MythosDao,
    private val api: MythosApiService,
    private val syncManager: SyncManager,
    val transferManager: TransferManager,
    private val json: Json,
    private val logger: AppLogger,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var saveJob: Job? = null

    fun load(bookId: Long, fileId: Long) {
        // This ViewModel is Activity-scoped and reused across reader sessions: drop the previous
        // book's state (file, position, bookmarks) so its renderer never flashes for the new book.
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
            val annotations = dao.observeAnnotationsForBook(bookId).first()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    book = book,
                    file = file,
                    localFile = localFile,
                    initialPositionJson = savedProgress?.positionJson,
                    currentPositionJson = savedProgress?.positionJson,
                    currentPercent = savedProgress?.progressPercent ?: 0.0,
                    currentLabel = savedProgress?.locationLabel.orEmpty(),
                    baseUpdatedAt = savedProgress?.updatedAt,
                    bookmarks = annotations.filter { a -> a.type == "bookmark" },
                )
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

    fun jumpToBookmark(bookmark: AnnotationEntity) {
        val pos = bookmark.positionJson ?: return
        _uiState.update { it.copy(jumpPositionJson = pos) }
    }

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

    fun addBookmarkHere() {
        val state = _uiState.value
        val book = state.book ?: return
        val file = state.file ?: return
        val posJson = state.currentPositionJson ?: return
        val posObj = runCatching { json.decodeFromString<JsonObject>(posJson) }.onFailure { err ->
            logger.w("Reader", "Skipping progress persist for bookId=${book.id}: invalid position JSON", err)
        }.getOrNull() ?: return
        val label = state.currentLabel.ifBlank { "${state.currentPercent.toInt()}%" }

        viewModelScope.launch {
            runCatching {
                api.createBookmark(
                    bookId = book.id,
                    body = CreateBookmarkRequestDto(
                        fileId = file.id,
                        format = file.format,
                        label = label,
                        position = posObj,
                        locationLabel = label,
                    ),
                )
            }.onSuccess { resp ->
                val created = resp.body()?.bookmark
                if (resp.isSuccessful && created != null) {
                    val entity = SyncMappers.toAnnotationEntity(created, "bookmark")
                    dao.upsertAnnotations(listOf(entity))
                    logger.i("Reader", "Saved bookmark for bookId=${book.id}: '$label'")
                    _uiState.update {
                        it.copy(
                            bookmarks = listOf(entity) + it.bookmarks,
                            statusNotice = "Bookmark saved: $label",
                        )
                    }
                } else {
                    logger.w("Reader", "Could not save bookmark for bookId=${book.id} (HTTP ${resp.code()})")
                    _uiState.update { it.copy(statusNotice = "Could not save bookmark online.") }
                }
            }.onFailure { err ->
                logger.w("Reader", "Bookmark save failed for bookId=${book.id}: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
                _uiState.update { it.copy(statusNotice = "Offline — bookmark requires connection right now.") }
            }
        }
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
