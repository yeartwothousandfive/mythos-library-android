package com.mythos.library.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosSearchField
import com.mythos.library.core.ui.components.RoundedSquareIconButton
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures

private enum class LibraryFilter(
    val label: String,
) {
    ALL("All"),
    READING("Reading"),
    FAVORITES("Favorites"),
    DOWNLOADED("Offline"),
    FINISHED("Finished"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    serverUrl: String,
    allBooks: List<BookEntity>,
    downloadedBookIds: Set<Long>,
    isSyncing: Boolean,
    onRefresh: () -> Unit,
    onBookClick: (Long) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var gridView by rememberSaveable { mutableStateOf(true) }

    val filterCounts =
        remember(allBooks, downloadedBookIds) {
            mapOf(
                LibraryFilter.ALL to allBooks.size,
                LibraryFilter.READING to allBooks.count { it.readingStatus == "reading" },
                LibraryFilter.FAVORITES to allBooks.count { it.isFavorite },
                LibraryFilter.DOWNLOADED to allBooks.count { it.id in downloadedBookIds },
                LibraryFilter.FINISHED to allBooks.count { it.readingStatus == "finished" },
            )
        }

    val filtered =
        remember(allBooks, downloadedBookIds, query, filter) {
            val q = query.trim()
            allBooks.filter { book ->
                val matchesFilter =
                    when (filter) {
                        LibraryFilter.ALL -> true
                        LibraryFilter.READING -> book.readingStatus == "reading"
                        LibraryFilter.FAVORITES -> book.isFavorite
                        LibraryFilter.DOWNLOADED -> book.id in downloadedBookIds
                        LibraryFilter.FINISHED -> book.readingStatus == "finished"
                    }
                val matchesQuery =
                    q.isEmpty() ||
                        book.title.contains(q, ignoreCase = true) ||
                        book.authorsDisplay.contains(q, ignoreCase = true) ||
                        (book.seriesName?.contains(q, ignoreCase = true) == true)
                matchesFilter && matchesQuery
            }
        }

    val hasActiveFilter = filter != LibraryFilter.ALL || query.isNotBlank()

    PullToRefreshBox(
        isRefreshing = isSyncing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = MythosLayout.contentMaxWidth)
                        .fillMaxSize(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = MythosSpacing.md,
                                end = MythosSpacing.sm,
                                top = MythosSpacing.sm,
                                bottom = MythosSpacing.xs,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                ) {
                    MythosSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Search title, author, series…",
                        modifier = Modifier.weight(1f),
                    )
                    RoundedSquareIconButton(
                        icon = if (gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                        contentDescription = if (gridView) "Switch to list view" else "Switch to grid view",
                        onClick = { gridView = !gridView },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
                        size = 44.dp,
                    )
                }

                LazyRow(
                    contentPadding = PaddingValues(horizontal = MythosSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                    modifier = Modifier.padding(bottom = MythosSpacing.xs),
                ) {
                    items(LibraryFilter.entries) { f ->
                        val count = filterCounts[f] ?: 0
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = {
                                Text(
                                    text = "${f.label} · $count",
                                    style = MaterialTheme.typography.labelLarge.tabularFigures(),
                                )
                            },
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(MythosSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyStateCard(
                            title = if (hasActiveFilter) "No Matching Books" else "No Books Yet",
                            message =
                                if (hasActiveFilter) {
                                    "Try clearing your search or switching filters to browse the rest of your library."
                                } else {
                                    "Pull down to sync with your Mythos server or upload books from the Downloads tab."
                                },
                            icon = Icons.Rounded.SearchOff,
                            actionLabel = if (hasActiveFilter) "Clear Filters" else "Sync Now",
                            onAction = {
                                if (hasActiveFilter) {
                                    query = ""
                                    filter = LibraryFilter.ALL
                                } else {
                                    onRefresh()
                                }
                            },
                        )
                    }
                } else if (gridView) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 152.dp),
                        contentPadding =
                            PaddingValues(
                                horizontal = MythosSpacing.md,
                                vertical = MythosSpacing.sm,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(filtered, key = { it.id }) { book ->
                            BookGridCard(
                                book = book,
                                serverUrl = serverUrl,
                                isDownloaded = book.id in downloadedBookIds,
                                onClick = { onBookClick(book.id) },
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding =
                            PaddingValues(
                                horizontal = MythosSpacing.md,
                                vertical = MythosSpacing.sm,
                            ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(filtered, key = { it.id }) { book ->
                            BookListRow(
                                book = book,
                                serverUrl = serverUrl,
                                isDownloaded = book.id in downloadedBookIds,
                                onClick = { onBookClick(book.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}
