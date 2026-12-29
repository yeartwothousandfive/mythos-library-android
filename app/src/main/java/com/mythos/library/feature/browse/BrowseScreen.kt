package com.mythos.library.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.CollectionEntity
import com.mythos.library.core.database.SeriesEntity
import com.mythos.library.core.database.SmartShelfEntity
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosStatusPill
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import com.mythos.library.feature.annotations.PersonalNotebookSection

private enum class BrowseSection(
    val label: String,
    val icon: ImageVector,
) {
    COLLECTIONS("Collections", Icons.Rounded.CollectionsBookmark),
    SERIES("Series", Icons.Rounded.Layers),
    SMART_SHELVES("Smart Shelves", Icons.Rounded.AutoAwesome),
    NOTEBOOK("Notebook", Icons.Rounded.Bookmarks),
}

@Composable
fun BrowseScreen(
    collections: List<CollectionEntity>,
    series: List<SeriesEntity>,
    smartShelves: List<SmartShelfEntity>,
    annotations: List<AnnotationEntity>,
    booksById: Map<Long, BookEntity>,
    onOpenBook: (Long) -> Unit,
    onOpenAnnotationInReader: (AnnotationEntity) -> Unit,
    onEditAnnotation: (AnnotationEntity) -> Unit,
    onDeleteAnnotation: (AnnotationEntity) -> Unit,
) {
    var section by rememberSaveable { mutableStateOf(BrowseSection.COLLECTIONS) }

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
            LazyRow(
                contentPadding = PaddingValues(horizontal = MythosSpacing.md, vertical = MythosSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
            ) {
                items(BrowseSection.entries) { item ->
                    val count =
                        when (item) {
                            BrowseSection.COLLECTIONS -> collections.size
                            BrowseSection.SERIES -> series.size
                            BrowseSection.SMART_SHELVES -> smartShelves.size
                            BrowseSection.NOTEBOOK -> annotations.size
                        }
                    FilterChip(
                        selected = section == item,
                        onClick = { section = item },
                        leadingIcon = {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                modifier = Modifier.size(MythosIconSize.xs),
                            )
                        },
                        label = {
                            Text(
                                text = if (count > 0) "${item.label} · $count" else item.label,
                                style = MaterialTheme.typography.labelLarge.tabularFigures(),
                            )
                        },
                    )
                }
            }

            if (section == BrowseSection.NOTEBOOK) {
                PersonalNotebookSection(
                    annotations = annotations,
                    booksById = booksById,
                    onOpenBook = onOpenBook,
                    onOpenInReader = onOpenAnnotationInReader,
                    onEditAnnotation = onEditAnnotation,
                    onDeleteAnnotation = onDeleteAnnotation,
                    modifier = Modifier.weight(1f),
                )
            } else {
                LazyColumn(
                    contentPadding =
                        PaddingValues(
                            horizontal = MythosSpacing.md,
                            vertical = MythosSpacing.xs,
                        ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    when (section) {
                        BrowseSection.COLLECTIONS -> {
                            if (collections.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "No Collections Yet",
                                        message =
                                            "Collections curated on your Mythos Library server " +
                                                "will appear here after syncing.",
                                        icon = Icons.Rounded.CollectionsBookmark,
                                    )
                                }
                            } else {
                                items(collections, key = { it.id }) { col ->
                                    val unit = if (col.bookCount == 1) "book" else "books"
                                    BrowseCard(
                                        icon = Icons.Rounded.CollectionsBookmark,
                                        title = col.name,
                                        subtitle = col.description,
                                        count = "${col.bookCount} $unit",
                                    )
                                }
                            }
                        }
                        BrowseSection.SERIES -> {
                            if (series.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "No Series Yet",
                                        message =
                                            "Multi-volume book series from your catalog " +
                                                "will appear here automatically.",
                                        icon = Icons.Rounded.Layers,
                                    )
                                }
                            } else {
                                items(series, key = { it.id }) { s ->
                                    val unit = if (s.bookCount == 1) "book" else "books"
                                    BrowseCard(
                                        icon = Icons.Rounded.Layers,
                                        title = s.name,
                                        subtitle = s.description,
                                        count = "${s.bookCount} $unit",
                                    )
                                }
                            }
                        }
                        BrowseSection.SMART_SHELVES -> {
                            if (smartShelves.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "No Smart Shelves",
                                        message =
                                            "Create rule-based shelves on your Mythos web server " +
                                                "to see dynamic book lists here.",
                                        icon = Icons.Rounded.AutoAwesome,
                                    )
                                }
                            } else {
                                items(smartShelves, key = { it.id }) { shelf ->
                                    val unit = if (shelf.bookCount == 1) "match" else "matches"
                                    BrowseCard(
                                        icon = Icons.Rounded.AutoAwesome,
                                        title = shelf.name,
                                        subtitle = shelf.description,
                                        count = "${shelf.bookCount} $unit",
                                    )
                                }
                            }
                        }
                        BrowseSection.NOTEBOOK -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseCard(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    count: String,
) {
    MythosSurfaceCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(MythosSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(MythosRadius.sm))
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            MythosStatusPill(
                label = count,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.primary,
                borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            )
        }
    }
}
