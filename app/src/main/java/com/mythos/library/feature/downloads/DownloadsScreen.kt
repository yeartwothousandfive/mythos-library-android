package com.mythos.library.feature.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.core.ui.components.ConfirmActionDialog
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosStatusPill
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import com.mythos.library.feature.library.BookCoverArtwork

@Composable
fun DownloadsScreen(
    downloads: List<DownloadEntity>,
    booksById: Map<Long, BookEntity>,
    onOpenBook: (Long) -> Unit,
    onRemoveDownload: (DownloadEntity) -> Unit,
    onPickUploadFile: () -> Unit,
    serverUrl: String = "",
) {
    var pendingDelete by remember { mutableStateOf<DownloadEntity?>(null) }

    val (activeOrSaved, completedCount, totalOfflineBytes) =
        remember(downloads) {
            val visible = downloads.filter { it.status != TransferManager.STATUS_REMOVED }
            var count = 0
            var bytes = 0L
            for (dl in visible) {
                if (dl.status == TransferManager.STATUS_COMPLETED) {
                    count++
                    bytes += dl.totalBytes
                }
            }
            Triple(visible, count, bytes)
        }

    val toRemove = pendingDelete
    if (toRemove != null) {
        val bookTitle = booksById[toRemove.bookId]?.title ?: "Book #${toRemove.bookId}"
        ConfirmActionDialog(
            title = "Remove offline copy?",
            message = "Delete the downloaded .${toRemove.format.uppercase()} file for \"$bookTitle\" from this device?",
            confirmLabel = "Remove",
            isDestructive = true,
            onConfirm = {
                onRemoveDownload(toRemove)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onPickUploadFile,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                text = { Text("Upload Book", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier =
                    Modifier
                        .widthIn(max = MythosLayout.contentMaxWidth)
                        .fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        start = MythosSpacing.md,
                        end = MythosSpacing.md,
                        top = MythosSpacing.md,
                        bottom = 96.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
            ) {
                item(key = "storage_summary") {
                    MythosSurfaceCard(
                        shape = RoundedCornerShape(MythosRadius.lg),
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(MythosSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MythosSpacing.md),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadForOffline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(MythosIconSize.lg),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "Offline Storage",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = SyncMappers.formatBytes(totalOfflineBytes),
                                    style = MaterialTheme.typography.headlineSmall.tabularFigures(),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val fileUnit = if (completedCount == 1) "file" else "files"
                                Text(
                                    text = "$completedCount $fileUnit stored privately on device",
                                    style = MaterialTheme.typography.bodySmall.tabularFigures(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (activeOrSaved.isEmpty()) {
                    item(key = "empty") {
                        EmptyStateCard(
                            title = "No Offline Books Yet",
                            message =
                                "Open any book to save it for offline reading, or upload " +
                                    "EPUB, PDF, CBZ, CBR, MOBI, or TXT files directly to your cloud library.",
                            icon = Icons.Rounded.CloudDownload,
                            actionLabel = "Upload Book",
                            onAction = onPickUploadFile,
                        )
                    }
                } else {
                    items(activeOrSaved, key = { it.fileId }) { dl ->
                        val book = booksById[dl.bookId]
                        DownloadRowCard(
                            download = dl,
                            book = book,
                            serverUrl = serverUrl,
                            onOpenBook = { onOpenBook(dl.bookId) },
                            onRequestRemove = { pendingDelete = dl },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRowCard(
    download: DownloadEntity,
    book: BookEntity?,
    serverUrl: String,
    onOpenBook: () -> Unit,
    onRequestRemove: () -> Unit,
) {
    MythosSurfaceCard(
        onClick = onOpenBook,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(MythosSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
            ) {
                if (book != null) {
                    BookCoverArtwork(
                        serverUrl = serverUrl,
                        book = book,
                        cornerRadius = 8.dp,
                        modifier =
                            Modifier
                                .width(46.dp)
                                .aspectRatio(2f / 3f),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = book?.title ?: "Book #${download.bookId}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(MythosRadius.xs),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border =
                                BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                ),
                        ) {
                            Text(
                                text = download.format.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Text(
                            text = SyncMappers.formatBytes(download.totalBytes),
                            style = MaterialTheme.typography.labelSmall.tabularFigures(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DownloadStatusPill(status = download.status)
                    }
                }

                IconButton(onClick = onRequestRemove) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remove download",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (download.status == TransferManager.STATUS_DOWNLOADING ||
                download.status == TransferManager.STATUS_QUEUED
            ) {
                val pct = TransferManager.downloadProgressFraction(download.downloadedBytes, download.totalBytes)
                LinearProgressIndicator(
                    progress = { pct },
                    strokeCap = StrokeCap.Round,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                )
            } else if (download.status == TransferManager.STATUS_FAILED && !download.errorMessage.isNullOrBlank()) {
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
                        text = download.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadStatusPill(status: String) {
    when (status) {
        TransferManager.STATUS_COMPLETED ->
            MythosStatusPill(
                label = "Ready",
                icon = Icons.Rounded.CheckCircle,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        TransferManager.STATUS_DOWNLOADING ->
            MythosStatusPill(
                label = "Downloading",
                icon = Icons.Rounded.CloudDownload,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        TransferManager.STATUS_QUEUED ->
            MythosStatusPill(
                label = "Queued",
                icon = Icons.Rounded.Schedule,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        TransferManager.STATUS_FAILED ->
            MythosStatusPill(
                label = "Failed",
                icon = Icons.Rounded.ErrorOutline,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        else ->
            MythosStatusPill(
                label = status.replaceFirstChar { it.uppercase() },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}
