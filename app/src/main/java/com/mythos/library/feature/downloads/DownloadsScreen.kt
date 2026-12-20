package com.mythos.library.feature.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.core.ui.components.EmptyStateCard

@Composable
fun DownloadsScreen(
    downloads: List<DownloadEntity>,
    booksById: Map<Long, BookEntity>,
    onOpenBook: (Long) -> Unit,
    onRemoveDownload: (DownloadEntity) -> Unit,
    onPickUploadFile: () -> Unit,
) {
    val (activeOrSaved, completedCount, totalOfflineBytes) = remember(downloads) {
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

    Scaffold(
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onPickUploadFile,
                icon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                text = { Text("Upload Book") },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Offline Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${SyncMappers.formatBytes(totalOfflineBytes)} stored privately on device · $completedCount file(s) ready offline",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (activeOrSaved.isEmpty()) {
                item {
                    EmptyStateCard(
                        "No offline books downloaded yet. Open any book to download it for offline reading, or tap Upload Book to add EPUB, PDF, CBZ, CBR, MOBI, or TXT files directly to your cloud library.",
                    )
                }
            } else {
                items(activeOrSaved, key = { it.fileId }) { dl ->
                    val book = booksById[dl.bookId]
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenBook(dl.bookId) },
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = book?.title ?: "Book #${dl.bookId}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = "${dl.format.uppercase()} · ${SyncMappers.formatBytes(dl.totalBytes)} · ${dl.status}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onRemoveDownload(dl) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove download")
                                }
                            }

                            if (dl.status == TransferManager.STATUS_DOWNLOADING || dl.status == TransferManager.STATUS_QUEUED) {
                                val pct = TransferManager.downloadProgressFraction(dl.downloadedBytes, dl.totalBytes)
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                            } else if (dl.status == TransferManager.STATUS_FAILED && !dl.errorMessage.isNullOrBlank()) {
                                Text(
                                    text = dl.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
