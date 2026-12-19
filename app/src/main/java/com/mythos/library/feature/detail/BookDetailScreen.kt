package com.mythos.library.feature.detail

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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.feature.library.BookCoverArtwork
import com.mythos.library.feature.library.formatStatusLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

private val STATUS_OPTIONS = listOf("not_started", "reading", "paused", "finished", "abandoned")

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val dao: MythosDao,
    private val syncManager: SyncManager,
    val transferManager: TransferManager,
    private val logger: AppLogger,
) : ViewModel() {

    fun observeBook(bookId: Long): Flow<BookEntity?> = dao.observeBook(bookId)
    fun observeFiles(bookId: Long): Flow<List<BookFileEntity>> = dao.observeFilesForBook(bookId)
    fun observeAnnotations(bookId: Long): Flow<List<AnnotationEntity>> = dao.observeAnnotationsForBook(bookId)
    fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeDownloads()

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
        logger.w("Book", "Failed to open .$format externally: ${err.localizedMessage ?: err.javaClass.simpleName}")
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    bookId: Long,
    serverUrl: String,
    onBack: () -> Unit,
    onOpenReader: (bookId: Long, fileId: Long) -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val book by viewModel.observeBook(bookId).collectAsStateWithLifecycle(initialValue = null)
    val files by viewModel.observeFiles(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val annotations by viewModel.observeAnnotations(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val allDownloads by viewModel.observeDownloads().collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadsByFile = allDownloads.associateBy { it.fileId }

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
                val localFile = dl?.takeIf { it.status == TransferManager.STATUS_COMPLETED }?.let { File(it.localPath) }
                val isReadyOffline = localFile != null && localFile.exists()

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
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
                            val progress = if (dl.totalBytes > 0L) {
                                (dl.downloadedBytes.toFloat() / dl.totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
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
                                    onClick = { onOpenReader(currentBook.id, file.id) },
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

            if (annotations.isNotEmpty()) {
                item {
                    Text(
                        text = "Annotations (${annotations.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(annotations, key = { "${it.type}_${it.id}" }) { ann ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "${ann.type.uppercase()}${ann.locationLabel?.let { " · $it" }.orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = ann.selectedText ?: ann.body ?: ann.label ?: ann.title.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (!ann.note.isNullOrBlank()) {
                                Text(
                                    text = ann.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
