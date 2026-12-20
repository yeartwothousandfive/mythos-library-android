package com.mythos.library.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.mythos.library.core.ui.components.MythosSearchField

private enum class LibraryFilter(val label: String) {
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

    val filtered = remember(allBooks, downloadedBookIds, query, filter) {
        val q = query.trim()
        allBooks.filter { book ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.READING -> book.readingStatus == "reading"
                LibraryFilter.FAVORITES -> book.isFavorite
                LibraryFilter.DOWNLOADED -> book.id in downloadedBookIds
                LibraryFilter.FINISHED -> book.readingStatus == "finished"
            }
            val matchesQuery = q.isEmpty() ||
                book.title.contains(q, ignoreCase = true) ||
                book.authorsDisplay.contains(q, ignoreCase = true) ||
                (book.seriesName?.contains(q, ignoreCase = true) == true)
            matchesFilter && matchesQuery
        }
    }

    PullToRefreshBox(
        isRefreshing = isSyncing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MythosSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "Search title, author, series…",
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { gridView = !gridView }) {
                    Icon(
                        imageVector = if (gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                        contentDescription = "Toggle layout",
                    )
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                items(LibraryFilter.entries) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label) },
                    )
                }
            }

            if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "No matching books",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Try clearing filters or pull down to sync with your server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (gridView) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    contentPadding = PaddingValues(16.dp),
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
