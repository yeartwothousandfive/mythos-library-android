package com.mythos.library.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.ui.components.MythosEmblem
import com.mythos.library.core.ui.components.MythosStatusPill
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.components.formatStatusLabel
import com.mythos.library.core.ui.components.resolveCoverUrl
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import kotlin.math.roundToInt

/** Maps a canonical reading status key to its semantic vector icon. */
fun readingStatusIcon(status: String): ImageVector =
    when (status) {
        "reading" -> Icons.Rounded.AutoStories
        "finished" -> Icons.Rounded.CheckCircle
        "paused" -> Icons.Rounded.PauseCircleOutline
        else -> Icons.Rounded.Schedule
    }

@Composable
fun BookCoverArtwork(
    serverUrl: String,
    book: BookEntity,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
) {
    val fullUrl =
        remember(serverUrl, book.hasCover, book.coverUrl) {
            if (book.hasCover) resolveCoverUrl(serverUrl, book.coverUrl) else null
        }
    val shape = RoundedCornerShape(cornerRadius)
    val spineBrush =
        remember {
            Brush.horizontalGradient(
                colorStops =
                    arrayOf(
                        0.0f to Color.Black.copy(alpha = 0.22f),
                        0.05f to Color.White.copy(alpha = 0.14f),
                        0.12f to Color.Transparent,
                    ),
            )
        }

    Surface(
        modifier = modifier.clip(shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (fullUrl != null) {
                SubcomposeAsyncImage(
                    model = fullUrl,
                    contentDescription = book.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    loading = { CoverPlaceholder(book.title) },
                    error = { CoverPlaceholder(book.title) },
                )
            } else {
                CoverPlaceholder(book.title)
            }

            // Subtle tactile book-spine sheen along the left binding edge
            Box(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .width(24.dp)
                        .background(spineBrush),
            )
        }
    }
}

@Composable
private fun CoverPlaceholder(title: String) {
    val container = MaterialTheme.colorScheme.tertiaryContainer
    val ink = MaterialTheme.colorScheme.onTertiaryContainer
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                container,
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                    ),
                ).padding(8.dp)
                .border(1.dp, ink.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
                .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MythosEmblem(
                size = 32.dp,
                tint = ink.copy(alpha = 0.8f),
                contentDescription = null,
            )
            Text(
                text = title,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = ink,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun BookGridCard(
    book: BookEntity,
    serverUrl: String,
    isDownloaded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MythosSurfaceCard(
        modifier = modifier,
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(MythosSpacing.xs)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f),
            ) {
                BookCoverArtwork(
                    serverUrl = serverUrl,
                    book = book,
                    cornerRadius = MythosRadius.sm,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isDownloaded) {
                    CoverCornerBadge(
                        icon = Icons.Rounded.DownloadDone,
                        contentDescription = "Available offline",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
                if (book.isFavorite) {
                    CoverCornerBadge(
                        icon = Icons.Rounded.Favorite,
                        contentDescription = "Favorite",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.94f),
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.align(Alignment.TopStart),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (book.authorsDisplay.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = book.authorsDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val pct = book.progressPercent
            if (pct != null && pct > 0.0) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                        strokeCap = StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                    )
                    Text(
                        text = "${pct.roundToInt().coerceIn(0, 100)}%",
                        style = MaterialTheme.typography.labelSmall.tabularFigures(),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
fun BookListRow(
    book: BookEntity,
    serverUrl: String,
    isDownloaded: Boolean,
    onClick: () -> Unit,
) {
    MythosSurfaceCard(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(MythosSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
        ) {
            BookCoverArtwork(
                serverUrl = serverUrl,
                book = book,
                cornerRadius = MythosRadius.sm,
                modifier =
                    Modifier
                        .width(62.dp)
                        .aspectRatio(2f / 3f)
                        .shadow(3.dp, RoundedCornerShape(MythosRadius.sm)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (book.isFavorite) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = "Favorite",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier =
                                Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp),
                        )
                    }
                }
                if (book.authorsDisplay.isNotBlank()) {
                    Text(
                        text = book.authorsDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!book.seriesName.isNullOrBlank()) {
                    val vol = book.seriesVolume?.let { " #$it" }.orEmpty()
                    Text(
                        text = "${book.seriesName}$vol",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val pct = book.progressPercent
                if (pct != null && pct > 0.0) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                            strokeCap = StrokeCap.Round,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                        )
                        Text(
                            text = "${pct.roundToInt().coerceIn(0, 100)}%",
                            style = MaterialTheme.typography.labelSmall.tabularFigures(),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MythosStatusPill(
                        label = formatStatusLabel(book.readingStatus),
                        icon = readingStatusIcon(book.readingStatus),
                        containerColor =
                            if (book.readingStatus == "reading") {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        contentColor =
                            if (book.readingStatus == "reading") {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                    if (book.personalRating != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "Rated ${book.personalRating} of 5",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = book.personalRating.toString(),
                                style = MaterialTheme.typography.labelSmall.tabularFigures(),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    if (isDownloaded) {
                        MythosStatusPill(
                            label = "Offline",
                            icon = Icons.Rounded.DownloadDone,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverCornerBadge(
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.16f)),
        shadowElevation = 2.dp,
        modifier = modifier.padding(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = contentColor,
            modifier =
                Modifier
                    .padding(5.dp)
                    .size(14.dp),
        )
    }
}
