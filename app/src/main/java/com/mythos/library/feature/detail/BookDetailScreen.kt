package com.mythos.library.feature.detail

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.annotations.AnnotationActionController
import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.core.ui.components.ConfirmActionDialog
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosSectionHeader
import com.mythos.library.core.ui.components.MythosStatusPill
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.components.formatStatusLabel
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import com.mythos.library.feature.annotations.AnnotationEditorHost
import com.mythos.library.feature.annotations.AnnotationEditorMode
import com.mythos.library.feature.annotations.BookDetailNotebookSection
import com.mythos.library.feature.annotations.toEditMode
import com.mythos.library.feature.library.BookCoverArtwork
import com.mythos.library.feature.library.readingStatusIcon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import kotlin.math.roundToInt

private val STATUS_OPTIONS = listOf("not_started", "reading", "paused", "finished", "abandoned")
private const val SYNOPSIS_COLLAPSE_THRESHOLD = 280

internal sealed interface BookDetailLoadState {
    data object Loading : BookDetailLoadState

    data object NotFound : BookDetailLoadState

    data class Loaded(
        val book: BookEntity,
    ) : BookDetailLoadState
}

@HiltViewModel
class BookDetailViewModel
    @Inject
    constructor(
        private val dao: MythosDao,
        private val annotationRepository: AnnotationRepository,
        private val syncManager: SyncManager,
        val transferManager: TransferManager,
        private val logger: AppLogger,
    ) : ViewModel() {
        private val _notice = MutableStateFlow<String?>(null)
        val notice: StateFlow<String?> = _notice.asStateFlow()

        private val annotationActions =
            AnnotationActionController(
                scope = viewModelScope,
                repository = annotationRepository,
                onNotice = { _notice.value = it },
            )
        val isSavingAnnotation: StateFlow<Boolean> = annotationActions.isSaving

        fun observeBook(bookId: Long): Flow<BookEntity?> = dao.observeBook(bookId)

        internal fun observeBookState(bookId: Long): Flow<BookDetailLoadState> =
            dao.observeBook(bookId).map { entity ->
                if (entity != null) BookDetailLoadState.Loaded(entity) else BookDetailLoadState.NotFound
            }

        fun observeFiles(bookId: Long): Flow<List<BookFileEntity>> = dao.observeFilesForBook(bookId)

        fun observeAnnotations(bookId: Long): Flow<List<AnnotationEntity>> = dao.observeAnnotationsForBook(bookId)

        fun observeDownloadsForBook(bookId: Long): Flow<List<DownloadEntity>> = dao.observeDownloadsForBook(bookId)

        fun refreshAnnotations(bookId: Long) {
            viewModelScope.launch {
                annotationRepository.refreshBookAnnotations(bookId)
            }
        }

        fun consumeNotice() {
            _notice.value = null
        }

        fun toggleFavorite(book: BookEntity) {
            viewModelScope.launch {
                val next = !book.isFavorite
                logger.d("Book", "Toggled favorite bookId=${book.id} -> $next")
                dao.updateBookFavorite(book.id, next)
                syncManager.enqueueMutation(SyncManager.MUTATION_FAVORITE, book.id)
            }
        }

        fun setStatus(
            bookId: Long,
            status: String,
        ) {
            viewModelScope.launch {
                logger.d("Book", "Updated status bookId=$bookId -> $status")
                dao.updateBookStatus(bookId, status)
                syncManager.enqueueStatusChange(bookId, status)
            }
        }

        fun setRating(
            bookId: Long,
            rating: Int?,
        ) {
            viewModelScope.launch {
                logger.d("Book", "Updated rating bookId=$bookId -> ${rating ?: "none"}")
                dao.updateBookRating(bookId, rating)
                syncManager.enqueueRatingChange(bookId, rating)
            }
        }

        fun logExternalOpenFailure(
            format: String,
            err: Throwable,
        ) {
            logger.w("Book", "Failed to open .$format externally: ${err.shortMessage()}")
        }

        fun downloadFile(
            book: BookEntity,
            file: BookFileEntity,
        ) {
            viewModelScope.launch {
                transferManager.enqueueDownload(book.id, file, book.title)
            }
        }

        fun removeLocalFile(download: DownloadEntity) {
            viewModelScope.launch {
                transferManager.removeLocalDownload(download)
            }
        }

        fun createManualHighlight(
            bookId: Long,
            selectedText: String,
            color: HighlightColor,
            note: String?,
            locationLabel: String?,
            onDone: () -> Unit,
        ) = annotationActions.createManualHighlight(bookId, selectedText, color, note, locationLabel, onDone)

        fun updateHighlight(
            item: AnnotationEntity,
            color: HighlightColor,
            note: String,
            onDone: () -> Unit,
        ) = annotationActions.updateHighlight(item, color, note, onDone)

        fun createNote(
            bookId: Long,
            title: String?,
            body: String,
            onDone: () -> Unit,
        ) = annotationActions.createNote(bookId, title, body, onDone)

        fun updateNote(
            item: AnnotationEntity,
            title: String,
            body: String,
            onDone: () -> Unit,
        ) = annotationActions.updateNote(item, title, body, onDone)

        fun updateBookmark(
            item: AnnotationEntity,
            label: String,
            onDone: () -> Unit,
        ) = annotationActions.updateBookmark(item, label, onDone)

        fun deleteAnnotation(item: AnnotationEntity) = annotationActions.deleteAnnotation(item)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    bookId: Long,
    serverUrl: String,
    onBack: () -> Unit,
    onOpenReader: (bookId: Long, fileId: Long, targetPositionJson: String?) -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val bookStateFlow = remember(bookId) { viewModel.observeBookState(bookId) }
    val filesFlow = remember(bookId) { viewModel.observeFiles(bookId) }
    val annotationsFlow = remember(bookId) { viewModel.observeAnnotations(bookId) }
    val downloadsFlow = remember(bookId) { viewModel.observeDownloadsForBook(bookId) }

    val bookState by bookStateFlow.collectAsStateWithLifecycle(initialValue = BookDetailLoadState.Loading)
    val book = (bookState as? BookDetailLoadState.Loaded)?.book
    val files by filesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val annotations by annotationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val bookDownloads by downloadsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val isSavingAnnotation by viewModel.isSavingAnnotation.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val downloadsByFile = remember(bookDownloads) { bookDownloads.associateBy { it.fileId } }

    var editorMode by remember { mutableStateOf<AnnotationEditorMode?>(null) }
    var pendingDelete by remember { mutableStateOf<AnnotationEntity?>(null) }
    var pendingDeleteDownload by remember { mutableStateOf<DownloadEntity?>(null) }
    var synopsisExpanded by remember(bookId) { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    val primaryReadyFile =
        remember(files, downloadsByFile) {
            files.firstOrNull { file ->
                val dl = downloadsByFile[file.id]
                dl?.status == TransferManager.STATUS_COMPLETED && File(dl.localPath).exists()
            }
        }

    LaunchedEffect(bookId) {
        viewModel.refreshAnnotations(bookId)
    }

    LaunchedEffect(notice) {
        notice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeNotice()
        }
    }

    val toRemoveDownload = pendingDeleteDownload
    if (toRemoveDownload != null) {
        ConfirmActionDialog(
            title = "Remove offline copy?",
            message =
                "This deletes the downloaded .${toRemoveDownload.format.uppercase()} file " +
                    "from this device. Your cloud copy and reading progress remain safe.",
            confirmLabel = "Remove",
            isDestructive = true,
            onConfirm = {
                viewModel.removeLocalFile(toRemoveDownload)
                pendingDeleteDownload = null
            },
            onDismiss = { pendingDeleteDownload = null },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    title = {
                        Text(
                            text = book?.title ?: "Book Details",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        book?.let { b ->
                            IconButton(onClick = { viewModel.toggleFavorite(b) }) {
                                val favIcon =
                                    if (b.isFavorite) {
                                        Icons.Rounded.Favorite
                                    } else {
                                        Icons.Rounded.FavoriteBorder
                                    }
                                val favDesc =
                                    if (b.isFavorite) {
                                        "Remove from favorites"
                                    } else {
                                        "Add to favorites"
                                    }
                                val favTint =
                                    if (b.isFavorite) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                Icon(
                                    imageVector = favIcon,
                                    contentDescription = favDesc,
                                    tint = favTint,
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            }
        },
    ) { padding ->
        val currentBook =
            when (val loadState = bookState) {
                BookDetailLoadState.Loading -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(padding),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                    return@Scaffold
                }
                BookDetailLoadState.NotFound -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(padding)
                                .padding(MythosSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyStateCard(
                            title = "Book Unavailable",
                            message =
                                "This book was not found in your local cache. " +
                                    "Sync your library and try again.",
                            actionLabel = "Go Back",
                            onAction = onBack,
                        )
                    }
                    return@Scaffold
                }
                is BookDetailLoadState.Loaded -> loadState.book
            }

        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val heroBackdrop =
            Brush.verticalGradient(
                colors =
                    listOf(
                        MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.14f else 0.08f),
                        MaterialTheme.colorScheme.tertiary.copy(alpha = if (isDark) 0.07f else 0.04f),
                        Color.Transparent,
                    ),
            )

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier =
                    Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        start = MythosSpacing.md,
                        end = MythosSpacing.md,
                        top = MythosSpacing.md,
                        bottom = MythosSpacing.xl,
                    ),
                verticalArrangement = Arrangement.spacedBy(MythosSpacing.lg),
            ) {
                // Editorial Hero Card with ambient gradient + prominent primary CTA
                item(key = "hero") {
                    MythosSurfaceCard(
                        shape = RoundedCornerShape(MythosRadius.lg),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .background(heroBackdrop)
                                    .padding(MythosSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(MythosSpacing.md),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MythosSpacing.md),
                                verticalAlignment = Alignment.Top,
                            ) {
                                BookCoverArtwork(
                                    serverUrl = serverUrl,
                                    book = currentBook,
                                    cornerRadius = MythosRadius.sm,
                                    modifier =
                                        Modifier
                                            .width(124.dp)
                                            .aspectRatio(2f / 3f)
                                            .shadow(8.dp, RoundedCornerShape(MythosRadius.sm)),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = currentBook.title,
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (!currentBook.subtitle.isNullOrBlank()) {
                                        Text(
                                            text = currentBook.subtitle,
                                            style =
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontStyle = FontStyle.Italic,
                                                ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (currentBook.authorsDisplay.isNotBlank()) {
                                        Text(
                                            text = currentBook.authorsDisplay,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    if (!currentBook.seriesName.isNullOrBlank()) {
                                        val vol = currentBook.seriesVolume?.let { " #$it" }.orEmpty()
                                        MythosStatusPill(
                                            label = "${currentBook.seriesName}$vol",
                                            icon = Icons.Rounded.Layers,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                        )
                                    }
                                    val pct = currentBook.progressPercent
                                    if (pct != null && pct > 0.0) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "${pct.roundToInt().coerceIn(0, 100)}% completed",
                                            style = MaterialTheme.typography.labelMedium.tabularFigures(),
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        LinearProgressIndicator(
                                            progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                                            strokeCap = StrokeCap.Round,
                                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(5.dp)
                                                    .clip(RoundedCornerShape(3.dp)),
                                        )
                                    }
                                }
                            }

                            // Immediate primary action button
                            val readyFile = primaryReadyFile
                            val firstDownloadable = files.firstOrNull()
                            if (readyFile != null) {
                                val pctInt = currentBook.progressPercent?.roundToInt()?.coerceIn(0, 100) ?: 0
                                Button(
                                    onClick = { onOpenReader(currentBook.id, readyFile.id, null) },
                                    shape = RoundedCornerShape(MythosRadius.md),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(52.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoStories,
                                        contentDescription = null,
                                        modifier = Modifier.size(MythosIconSize.md),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text =
                                            if (pctInt in 1..99) {
                                                "Continue Reading · $pctInt%"
                                            } else {
                                                "Read Now"
                                            },
                                        style = MaterialTheme.typography.labelLarge.tabularFigures(),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            } else if (firstDownloadable != null) {
                                val dl = downloadsByFile[firstDownloadable.id]
                                val isDownloading =
                                    dl?.status == TransferManager.STATUS_DOWNLOADING ||
                                        dl?.status == TransferManager.STATUS_QUEUED
                                FilledTonalButton(
                                    onClick = { viewModel.downloadFile(currentBook, firstDownloadable) },
                                    enabled = !isDownloading,
                                    shape = RoundedCornerShape(MythosRadius.md),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(52.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(MythosIconSize.md),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text =
                                            if (isDownloading) {
                                                "Downloading ${firstDownloadable.format.uppercase()}…"
                                            } else {
                                                "Download ${firstDownloadable.format.uppercase()} to Read Offline"
                                            },
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                // Accessible 48dp Star Rating Card
                item(key = "rating") {
                    MythosSurfaceCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MythosSpacing.md, vertical = MythosSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text(
                                    text = "Your Rating",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = currentBook.personalRating?.let { "$it of 5 stars" } ?: "Tap a star to rate",
                                    style = MaterialTheme.typography.bodySmall.tabularFigures(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                (1..5).forEach { star ->
                                    val active = (currentBook.personalRating ?: 0) >= star
                                    val isCurrentSelection = currentBook.personalRating == star
                                    IconButton(
                                        onClick = {
                                            val next = if (isCurrentSelection) null else star
                                            viewModel.setRating(currentBook.id, next)
                                        },
                                        modifier = Modifier.semantics { selected = active },
                                    ) {
                                        Icon(
                                            imageVector = if (active) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                            contentDescription =
                                                if (isCurrentSelection) {
                                                    "Clear $star star rating"
                                                } else {
                                                    "Rate $star stars"
                                                },
                                            tint =
                                                if (active) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outline
                                                },
                                            modifier = Modifier.size(MythosIconSize.lg),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Reading Status selector with semantic icons
                item(key = "reading_status") {
                    Column(verticalArrangement = Arrangement.spacedBy(MythosSpacing.xs)) {
                        MythosSectionHeader(title = "Reading Status")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs)) {
                            items(STATUS_OPTIONS) { status ->
                                val isSelected = currentBook.readingStatus == status
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { viewModel.setStatus(currentBook.id, status) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = readingStatusIcon(status),
                                            contentDescription = null,
                                            modifier = Modifier.size(MythosIconSize.xs),
                                        )
                                    },
                                    label = { Text(formatStatusLabel(status)) },
                                )
                            }
                        }
                    }
                }

                // Formats & Offline Files
                item(key = "files_header") {
                    MythosSectionHeader(
                        title = "Formats & Offline Files",
                        count = files.size,
                    )
                }

                items(files, key = { it.id }) { file ->
                    val dl = downloadsByFile[file.id]
                    val localFile =
                        remember(dl?.status, dl?.localPath) {
                            dl
                                ?.takeIf { it.status == TransferManager.STATUS_COMPLETED }
                                ?.let { File(it.localPath) }
                                ?.takeIf { it.exists() }
                        }
                    val isReadyOffline = localFile != null

                    MythosSurfaceCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(
                            modifier = Modifier.padding(MythosSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(MythosRadius.xs),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            border =
                                                BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                                ),
                                        ) {
                                            Text(
                                                text = file.format.uppercase(),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                        Text(
                                            text = SyncMappers.formatBytes(file.fileSizeBytes),
                                            style = MaterialTheme.typography.labelMedium.tabularFigures(),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (isReadyOffline) {
                                            MythosStatusPill(
                                                label = "Ready",
                                                icon = Icons.Rounded.CheckCircle,
                                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                            )
                                        }
                                    }
                                    Text(
                                        text = file.originalFilename,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isReadyOffline && dl != null) {
                                    IconButton(onClick = { pendingDeleteDownload = dl }) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Remove offline copy",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            val isTransferActive =
                                dl?.status == TransferManager.STATUS_DOWNLOADING ||
                                    dl?.status == TransferManager.STATUS_QUEUED
                            if (isTransferActive && dl != null) {
                                val progress =
                                    TransferManager.downloadProgressFraction(
                                        downloadedBytes = dl.downloadedBytes,
                                        totalBytes = dl.totalBytes,
                                    )
                                val downloadedLabel = SyncMappers.formatBytes(dl.downloadedBytes)
                                val totalLabel = SyncMappers.formatBytes(dl.totalBytes)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        strokeCap = StrokeCap.Round,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                    )
                                    Text(
                                        text = "Downloading… $downloadedLabel / $totalLabel",
                                        style = MaterialTheme.typography.labelSmall.tabularFigures(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else if (dl?.status == TransferManager.STATUS_FAILED) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Download failed: ${dl.errorMessage ?: "Unknown error"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs)) {
                                if (isReadyOffline && localFile != null) {
                                    Button(
                                        onClick = { onOpenReader(currentBook.id, file.id, null) },
                                        shape = RoundedCornerShape(MythosRadius.sm),
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoStories,
                                            contentDescription = null,
                                            modifier = Modifier.size(MythosIconSize.sm),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Read", fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                val intent =
                                                    viewModel.transferManager.buildExternalOpenIntent(
                                                        localFile,
                                                        file.mimeType,
                                                    )
                                                context.startActivity(intent)
                                            }.onFailure { err ->
                                                viewModel.logExternalOpenFailure(file.format, err)
                                                Toast
                                                    .makeText(
                                                        context,
                                                        "No external app found for .${file.format}",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                            }
                                        },
                                        shape = RoundedCornerShape(MythosRadius.sm),
                                        modifier = Modifier.height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(MythosIconSize.sm),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("External")
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = { viewModel.downloadFile(currentBook, file) },
                                        shape = RoundedCornerShape(MythosRadius.sm),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(MythosIconSize.sm),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Download for Offline Reading", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                // Synopsis with comfortable prose measure & progressive disclosure
                if (!currentBook.description.isNullOrBlank()) {
                    item(key = "synopsis") {
                        val isLongSynopsis = currentBook.description.length > SYNOPSIS_COLLAPSE_THRESHOLD
                        Column(verticalArrangement = Arrangement.spacedBy(MythosSpacing.xs)) {
                            MythosSectionHeader(title = "Synopsis")
                            MythosSurfaceCard(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Column(
                                    modifier =
                                        Modifier
                                            .widthIn(max = MythosLayout.readableProseMaxWidth)
                                            .padding(MythosSpacing.md)
                                            .animateContentSize(),
                                    verticalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                                ) {
                                    Text(
                                        text = currentBook.description,
                                        style =
                                            MaterialTheme.typography.bodyMedium.copy(
                                                lineHeight = 23.sp,
                                            ),
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                                        maxLines = if (synopsisExpanded || !isLongSynopsis) Int.MAX_VALUE else 5,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isLongSynopsis) {
                                        TextButton(
                                            onClick = { synopsisExpanded = !synopsisExpanded },
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = if (synopsisExpanded) "Show less" else "Read full synopsis",
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "notebook") {
                    BookDetailNotebookSection(
                        annotations = annotations,
                        onExportMarkdown = {
                            val markdown =
                                AnnotationHelpers.exportBookMarkdown(
                                    bookTitle = currentBook.title,
                                    authorsDisplay = currentBook.authorsDisplay,
                                    annotations = annotations,
                                )
                            val shareIntent =
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "${currentBook.title} — Mythos Notebook")
                                    putExtra(Intent.EXTRA_TEXT, markdown)
                                }
                            runCatching {
                                context.startActivity(Intent.createChooser(shareIntent, "Export Notebook Markdown"))
                            }.onFailure {
                                Toast.makeText(context, "Could not open share sheet", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onAddManualHighlight = {
                            editorMode =
                                AnnotationEditorMode.CreateHighlight(
                                    bookId = currentBook.id,
                                    fileId = null,
                                    format = null,
                                    quoteText = null,
                                    positionJson = null,
                                    locationLabel = null,
                                    allowLocationEdit = true,
                                )
                        },
                        onAddNote = {
                            editorMode =
                                AnnotationEditorMode.CreateNote(
                                    bookId = currentBook.id,
                                    fileId = null,
                                    format = null,
                                    positionJson = null,
                                    locationLabel = null,
                                )
                        },
                        onJumpToAnnotation = { ann ->
                            val targetDownload = TransferManager.findReadyDownloadForAnnotation(bookDownloads, ann)
                            if (targetDownload != null) {
                                onOpenReader(currentBook.id, targetDownload.fileId, ann.positionJson)
                            } else {
                                Toast
                                    .makeText(
                                        context,
                                        "Download a book file first to jump to this annotation in the reader.",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            }
                        },
                        onEditAnnotation = { ann ->
                            editorMode = ann.toEditMode()
                        },
                        onDeleteAnnotation = { ann ->
                            pendingDelete = ann
                        },
                    )
                }
            }
        }
    }

    AnnotationEditorHost(
        editorMode = editorMode,
        pendingDelete = pendingDelete,
        isSaving = isSavingAnnotation,
        onDismissEditor = { editorMode = null },
        onRequestDelete = { pendingDelete = it },
        onConfirmDelete = viewModel::deleteAnnotation,
        onDismissDelete = { pendingDelete = null },
        onSaveNewHighlight = { mode, text, color, note, locLabel ->
            viewModel.createManualHighlight(
                bookId = mode.bookId,
                selectedText = text,
                color = color,
                note = note,
                locationLabel = locLabel,
                onDone = { editorMode = null },
            )
        },
        onUpdateHighlight = { item, color, note ->
            viewModel.updateHighlight(item, color, note, onDone = { editorMode = null })
        },
        onSaveNewNote = { mode, title, body ->
            viewModel.createNote(mode.bookId, title, body, onDone = { editorMode = null })
        },
        onUpdateNote = { item, title, body ->
            viewModel.updateNote(item, title, body, onDone = { editorMode = null })
        },
        onUpdateBookmark = { item, label ->
            viewModel.updateBookmark(item, label, onDone = { editorMode = null })
        },
    )
}
