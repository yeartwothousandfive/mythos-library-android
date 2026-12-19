package com.mythos.library.feature.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.CollectionEntity
import com.mythos.library.core.database.SeriesEntity
import com.mythos.library.core.database.SmartShelfEntity

private enum class BrowseSection(val label: String) {
    COLLECTIONS("Collections"),
    SERIES("Series"),
    SMART_SHELVES("Smart Shelves"),
    NOTEBOOK("Notebook"),
}

@Composable
fun BrowseScreen(
    collections: List<CollectionEntity>,
    series: List<SeriesEntity>,
    smartShelves: List<SmartShelfEntity>,
    annotations: List<AnnotationEntity>,
    onOpenBook: (Long) -> Unit,
) {
    var section by rememberSaveable { mutableStateOf(BrowseSection.COLLECTIONS) }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(BrowseSection.entries) { item ->
                FilterChip(
                    selected = section == item,
                    onClick = { section = item },
                    label = { Text(item.label) },
                )
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            when (section) {
                BrowseSection.COLLECTIONS -> {
                    if (collections.isEmpty()) {
                        item { EmptyBrowseNotice("No collections synced yet.") }
                    } else {
                        items(collections, key = { it.id }) { col ->
                            BrowseCard(title = col.name, subtitle = col.description, count = "${col.bookCount} books")
                        }
                    }
                }
                BrowseSection.SERIES -> {
                    if (series.isEmpty()) {
                        item { EmptyBrowseNotice("No series synced yet.") }
                    } else {
                        items(series, key = { it.id }) { s ->
                            BrowseCard(title = s.name, subtitle = s.description, count = "${s.bookCount} books")
                        }
                    }
                }
                BrowseSection.SMART_SHELVES -> {
                    if (smartShelves.isEmpty()) {
                        item { EmptyBrowseNotice("No smart shelves configured yet.") }
                    } else {
                        items(smartShelves, key = { it.id }) { shelf ->
                            BrowseCard(title = shelf.name, subtitle = shelf.description, count = "${shelf.bookCount} matches")
                        }
                    }
                }
                BrowseSection.NOTEBOOK -> {
                    if (annotations.isEmpty()) {
                        item { EmptyBrowseNotice("Your highlights, bookmarks, and notes will appear here.") }
                    } else {
                        items(annotations, key = { "${it.type}_${it.id}" }) { ann ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBook(ann.bookId) },
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "${ann.type.uppercase()}${ann.locationLabel?.let { " · $it" }.orEmpty()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    val primaryText = ann.selectedText ?: ann.body ?: ann.label ?: ann.title.orEmpty()
                                    Text(
                                        text = primaryText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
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
    }
}

@Composable
private fun BrowseCard(title: String, subtitle: String?, count: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = count,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun EmptyBrowseNotice(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}
