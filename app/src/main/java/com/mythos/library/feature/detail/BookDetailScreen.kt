package com.mythos.library.feature.detail

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import com.mythos.library.core.ui.components.formatStatusLabel
import com.mythos.library.feature.annotations.AnnotationEditorHost
import com.mythos.library.feature.annotations.AnnotationEditorMode
import com.mythos.library.feature.annotations.BookDetailNotebookSection
import com.mythos.library.feature.annotations.toEditMode
import com.mythos.library.feature.library.BookCoverArtwork
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

private val STATUS_OPTIONS = listOf("not_started", "reading", "paused", "finished", "abandoned")

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val dao: MythosDao,
    private val annotationRepository: AnnotationRepository,
    private val syncManager: SyncManager,
    val transferManager: TransferManager,
    private val logger: AppLogger,
) : ViewModel() {

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val annotationActions = AnnotationActionController(
        scope = viewModelScope,
        repository = annotationRepository,
        onNotice = { _notice.value = it },
    )
    val isSavingAnnotation: StateFlow<Boolean> = annotationActions.isSaving

    fun observeBook(bookId: Long): Flow<BookEntity?> = dao.observeBook(bookId)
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

    fun setStatus(bookId: Long, status: String) {
        viewModelScope.launch {
            logger.d("Book", "Updated status bookId=$bookId -> $status")
            dao.updateBookStatus(bookId, status)
            syncManager.enqueueStatusChange(bookId, status)
        }
    }

    fun setRating(bookId: Long, rating: Int?) {
        viewModelScope.launch {
            logger.d("Book", "Updated rating bookId=$bookId -> ${rating ?: "none"}")
            dao.updateBookRating(bookId, rating)
            syncManager.enqueueRatingChange(bookId, rating)
        }
    }

    fun logExternalOpenFailure(format: String, err: Throwable) {
        logger.w("Book", "Failed to open .$format externally: ${err.shortMessage()}")
    }

    fun downloadFile(book: BookEntity, file: BookFileEntity) {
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

    fun updateHighlight(item: AnnotationEntity, color: HighlightColor, note: String, onDone: () -> Unit) =
        annotationActions.updateHighlight(item, color, note, onDone)

    fun createNote(bookId: Long, title: String?, body: String, onDone: () -> Unit) =
        annotationActions.createNote(bookId, title, body, onDone)

    fun updateNote(item: AnnotationEntity, title: String, body: String, onDone: () -> Unit) =
        annotationActions.updateNote(item, title, body, onDone)

    fun updateBookmark(item: AnnotationEntity, label: String, onDone: () -> Unit) =
        annotationActions.updateBookmark(item, label, onDone)

    fun deleteAnnotation(item: AnnotationEntity) =
        annotationActions.deleteAnnotation(item)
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
    val bookFlow = remember(bookId) { viewModel.observeBook(bookId) }
    val filesFlow = remember(bookId) { viewModel.observeFiles(bookId) }
    val annotationsFlow = remember(bookId) { viewModel.observeAnnotations(bookId) }
    val downloadsFlow = remember(bookId) { viewModel.observeDownloadsForBook(bookId) }

    val book by bookFlow.collectAsStateWithLifecycle(initialValue = null)
    val files by filesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val annotations by annotationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val bookDownloads by downloadsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val isSavingAnnotation by viewModel.isSavingAnnotation.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val downloadsByFile = remember(bookDownloads) { bookDownloads.associateBy { it.fileId } }

    var editorMode by remember { mutableStateOf<AnnotationEditorMode?>(null) }
    var pendingDelete by remember { mutableStateOf<AnnotationEntity?>(null) }

    LaunchedEffect(bookId) {
        viewModel.refreshAnnotations(bookId)
    }

    LaunchedEffect(notice) {
        notice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeNotice()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(book?.title ?: "Book Details", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    book?.let { b ->
                        IconButton(onClick = { viewModel.toggleFavorite(b) }) {
                            Icon(
                                imageVector = if (b.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "Toggle favorite",
                                tint = if (b.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        val currentBook = book
        if (currentBook == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Book not found locally.", style = MaterialTheme.typography.titleMedium)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    BookCoverArtwork(
                        serverUrl = serverUrl,
                        book = currentBook,
                        modifier = Modifier
                            .width(120.dp)
                            .aspectRatio(2f / 3f),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = currentBook.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (!currentBook.subtitle.isNullOrBlank()) {
                            Text(
                                text = currentBook.subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (currentBook.authorsDisplay.isNotBlank()) {
                            Text(
                                text = currentBook.authorsDisplay,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (!currentBook.seriesName.isNullOrBlank()) {
                            val vol = currentBook.seriesVolume?.let { " #$it" }.orEmpty()
                            Text(
                                text = "${currentBook.seriesName}$vol",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            (1..5).forEach { star ->
                                val active = (currentBook.personalRating ?: 0) >= star
                                IconButton(
                                    onClick = {
                                        val next = if (currentBook.personalRating == star) null else star
                                        viewModel.setRating(currentBook.id, next)
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = if (active) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                        contentDescription = "Rate $star stars",
                                        tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text("Reading Status", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(STATUS_OPTIONS) { status ->
                        FilterChip(
                            selected = currentBook.readingStatus == status,
                            onClick = { viewModel.setStatus(currentBook.id, status) },
                            label = { Text(formatStatusLabel(status)) },
                        )
                    }
                }
            }

            item {
                Text("Formats & Offline Files", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }

            items(files, key = { it.id }) { file ->
                val dl = downloadsByFile[file.id]
                val localFile = remember(dl?.status, dl?.localPath) {
                    dl?.takeIf { it.status == TransferManager.STATUS_COMPLETED }
                        ?.let { File(it.localPath) }
                        ?.takeIf { it.exists() }
                }
                val isReadyOffline = localFile != null

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${file.format.uppercase()} · ${SyncMappers.formatBytes(file.fileSizeBytes)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = file.originalFilename,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            if (isReadyOffline && dl != null) {
                                IconButton(onClick = { viewModel.removeLocalFile(dl) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove offline copy")
                                }
                            }
                        }

                        if (dl?.status == TransferManager.STATUS_DOWNLOADING || dl?.status == TransferManager.STATUS_QUEUED) {
                            val progress = TransferManager.downloadProgressFraction(dl.downloadedBytes, dl.totalBytes)
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "Downloading… ${SyncMappers.formatBytes(dl.downloadedBytes)} / ${SyncMappers.formatBytes(dl.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (dl?.status == TransferManager.STATUS_FAILED) {
                            Text(
                                text = "Download failed: ${dl.errorMessage ?: "Unknown error"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isReadyOffline && localFile != null) {
                                Button(
                                    onClick = { onOpenReader(currentBook.id, file.id, null) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.AutoStories, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Read")
                                }
                                OutlinedButton(
                                    onClick = {
                                        runCatching {
                                            val intent = viewModel.transferManager.buildExternalOpenIntent(localFile, file.mimeType)
                                            context.startActivity(intent)
                                        }.onFailure { err ->
                                            viewModel.logExternalOpenFailure(file.format, err)
                                            Toast.makeText(context, "No external app found for .${file.format}", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("External")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { viewModel.downloadFile(currentBook, file) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Download for Offline Reading")
                                }
                            }
                        }
                    }
                }
            }

            if (!currentBook.description.isNullOrBlank()) {
                item {
                    Text("Synopsis", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = currentBook.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                BookDetailNotebookSection(
                    annotations = annotations,
                    onExportMarkdown = {
                        val markdown = AnnotationHelpers.exportBookMarkdown(
                            bookTitle = currentBook.title,
                            authorsDisplay = currentBook.authorsDisplay,
                            annotations = annotations,
                        )
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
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
                        editorMode = AnnotationEditorMode.CreateHighlight(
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
                        editorMode = AnnotationEditorMode.CreateNote(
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
                            Toast.makeText(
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
