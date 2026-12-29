package com.mythos.library.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosSectionHeader
import com.mythos.library.core.ui.components.MythosStatusPill
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import com.mythos.library.feature.library.BookCoverArtwork
import com.mythos.library.feature.library.BookGridCard
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    serverUrl: String,
    allBooks: List<BookEntity>,
    continueReading: List<BookEntity>,
    downloadedBookIds: Set<Long>,
    pendingMutations: Int,
    isSyncing: Boolean,
    lastSyncError: String?,
    onRefresh: () -> Unit,
    onBookClick: (Long) -> Unit,
    onOpenLogs: () -> Unit = {},
) {
    val recentlyAdded = remember(allBooks) { allBooks.take(12) }
    val heroBook = continueReading.firstOrNull()
    val secondaryContinue =
        remember(continueReading) {
            if (continueReading.size > 1) continueReading.drop(1) else emptyList()
        }

    PullToRefreshBox(
        isRefreshing = isSyncing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier =
                    Modifier
                        .widthIn(max = MythosLayout.contentMaxWidth)
                        .fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        horizontal = MythosSpacing.md,
                        vertical = MythosSpacing.md,
                    ),
                verticalArrangement = Arrangement.spacedBy(MythosSpacing.lg),
            ) {
                if (!lastSyncError.isNullOrBlank()) {
                    item(key = "sync_error") {
                        MythosSurfaceCard(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.45f),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = MythosSpacing.md, top = 10.dp, bottom = 10.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(MythosIconSize.md),
                                )
                                Text(
                                    text = "Sync notice: $lastSyncError",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onOpenLogs) {
                                    Text(
                                        text = "Logs",
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "stats_strip") {
                    LibraryStatsStrip(
                        totalBooks = allBooks.size,
                        offlineBooks = downloadedBookIds.size,
                        pendingMutations = pendingMutations,
                    )
                }

                if (heroBook != null) {
                    item(key = "continue_reading") {
                        Column(verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm)) {
                            MythosSectionHeader(
                                title = "Continue Reading",
                                count = continueReading.size,
                            )

                            ContinueReadingHeroCard(
                                book = heroBook,
                                serverUrl = serverUrl,
                                isDownloaded = heroBook.id in downloadedBookIds,
                                onClick = { onBookClick(heroBook.id) },
                            )

                            if (secondaryContinue.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(MythosSpacing.xxs))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm)) {
                                    items(secondaryContinue, key = { it.id }) { book ->
                                        BookGridCard(
                                            book = book,
                                            serverUrl = serverUrl,
                                            isDownloaded = book.id in downloadedBookIds,
                                            onClick = { onBookClick(book.id) },
                                            modifier = Modifier.width(146.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "recently_added") {
                    Column(verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm)) {
                        MythosSectionHeader(
                            title = "Recently Added",
                            count = recentlyAdded.size.takeIf { it > 0 },
                        )

                        if (recentlyAdded.isEmpty()) {
                            EmptyStateCard(
                                title = "Your Shelf Is Waiting",
                                message =
                                    "Pull down to sync with your Mythos server, or upload books " +
                                        "from the Downloads tab or Share sheet.",
                                icon = Icons.Rounded.AutoStories,
                                actionLabel = "Refresh Library",
                                onAction = onRefresh,
                            )
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm)) {
                                items(recentlyAdded, key = { it.id }) { book ->
                                    BookGridCard(
                                        book = book,
                                        serverUrl = serverUrl,
                                        isDownloaded = book.id in downloadedBookIds,
                                        onClick = { onBookClick(book.id) },
                                        modifier = Modifier.width(140.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryStatsStrip(
    totalBooks: Int,
    offlineBooks: Int,
    pendingMutations: Int,
) {
    MythosSurfaceCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatSegment(
                icon = Icons.Rounded.AutoStories,
                value = totalBooks.toString(),
                label = "Books",
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
            StatSegment(
                icon = Icons.Rounded.DownloadDone,
                value = offlineBooks.toString(),
                label = "Offline",
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
            StatSegment(
                icon = if (pendingMutations > 0) Icons.Rounded.CloudUpload else Icons.Rounded.CloudDone,
                value = if (pendingMutations > 0) pendingMutations.toString() else "Up to date",
                label = if (pendingMutations > 0) "Queued" else "Sync",
                compactValue = pendingMutations == 0,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StatSegment(
    icon: ImageVector,
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    compactValue: Boolean = false,
) {
    Column(
        modifier = modifier.padding(horizontal = MythosSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(MythosIconSize.sm),
        )
        Text(
            text = value,
            style =
                if (compactValue) {
                    MaterialTheme.typography.titleSmall
                } else {
                    MaterialTheme.typography.headlineSmall.tabularFigures()
                },
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun ContinueReadingHeroCard(
    book: BookEntity,
    serverUrl: String,
    isDownloaded: Boolean,
    onClick: () -> Unit,
) {
    val pct = (book.progressPercent ?: 0.0).coerceIn(0.0, 100.0)
    val pctInt = pct.roundToInt()

    MythosSurfaceCard(
        onClick = onClick,
        shape = RoundedCornerShape(MythosRadius.lg),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(MythosSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(MythosSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCoverArtwork(
                serverUrl = serverUrl,
                book = book,
                cornerRadius = MythosRadius.sm,
                modifier =
                    Modifier
                        .width(94.dp)
                        .aspectRatio(2f / 3f)
                        .shadow(6.dp, RoundedCornerShape(MythosRadius.sm)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MythosStatusPill(
                        label = "In Progress",
                        icon = Icons.Rounded.MenuBook,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    if (isDownloaded) {
                        MythosStatusPill(
                            label = "Offline",
                            icon = Icons.Rounded.DownloadDone,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }

                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                if (book.authorsDisplay.isNotBlank()) {
                    Text(
                        text = book.authorsDisplay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!book.seriesName.isNullOrBlank()) {
                    val vol = book.seriesVolume?.let { " #$it" }.orEmpty()
                    Text(
                        text = "${book.seriesName}$vol",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (pctInt > 0) "$pctInt% completed" else "Ready to resume",
                        style = MaterialTheme.typography.labelMedium.tabularFigures(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                    strokeCap = StrokeCap.Round,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}
