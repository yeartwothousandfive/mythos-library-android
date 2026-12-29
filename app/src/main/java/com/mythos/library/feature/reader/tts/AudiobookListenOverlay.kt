package com.mythos.library.feature.reader.tts

import android.os.Build
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.ui.components.LabeledToolbarButton
import com.mythos.library.core.ui.components.RoundedSquareIconButton
import com.mythos.library.core.ui.components.resolveCoverUrl
import com.mythos.library.core.ui.theme.MythosPalette
import com.mythos.library.feature.library.BookCoverArtwork
import com.mythos.library.feature.reader.ReaderTheme
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudiobookListenOverlay(
    book: BookEntity?,
    serverUrl: String,
    theme: ReaderTheme,
    fontSizeSp: Int,
    state: NarratorUiState,
    isBookmarked: Boolean,
    hasChapters: Boolean,
    onCollapse: () -> Unit,
    onBookmarkClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onScrubChapter: (Float) -> Unit,
    onSelectPassage: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenVoices: () -> Unit,
    onSetSpeed: (Float) -> Unit,
    onSetPitch: (Float) -> Unit,
    onSetSleepTimer: (SleepTimerOption) -> Unit,
    onSetAutoAdvance: (Boolean) -> Unit,
    onStopAndClose: () -> Unit,
) {
    val isDark = theme == ReaderTheme.DARK || theme == ReaderTheme.AMOLED
    val view = LocalView.current
    val keepAwake = state.shouldKeepScreenAwake
    DisposableEffect(view, keepAwake) {
        val previousKeepScreenOn = view.keepScreenOn
        if (keepAwake) {
            view.keepScreenOn = true
        }
        onDispose {
            view.keepScreenOn = previousKeepScreenOn
        }
    }
    val pageBg = Color(theme.bgArgb)
    val inkColor = Color(theme.fgArgb)
    val accentColor = if (isDark) MythosPalette.GoldenEmber else MythosPalette.AncientCopper
    val onAccentColor = if (isDark) MythosPalette.VoidNight else Color.White
    val reducedMotion = com.mythos.library.core.ui.theme.MythosThemeDefaults.reducedMotion
    val activeCardBg =
        if (isDark) {
            Color(0xFF1F2B34)
        } else {
            Color(0xFFFFFFFF).copy(alpha = 0.72f)
        }
    val controlButtonBg =
        if (isDark) {
            Color(0xFF23303A)
        } else {
            Color(0xFFFFFFFF).copy(alpha = 0.88f)
        }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTimerSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }

    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(state.timing.fraction) }

    LaunchedEffect(state.timing.fraction, isDraggingSlider) {
        if (!isDraggingSlider) {
            dragFraction = state.timing.fraction
        }
    }

    // Keep active passage smoothly framed near the top of the transcript.
    LaunchedEffect(state.chapterIndex, state.currentPassageIndex, state.passages.size) {
        if (state.passages.isNotEmpty() && state.currentPassageIndex in state.passages.indices) {
            listState.animateScrollToItem(
                index = state.currentPassageIndex,
                scrollOffset = -18,
            )
        }
    }

    val activeVisible by remember(state.currentPassageIndex) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.any { it.index == state.currentPassageIndex }
        }
    }

    val coverUrl =
        remember(book?.hasCover, book?.coverUrl, serverUrl) {
            if (book != null && book.hasCover) resolveCoverUrl(serverUrl, book.coverUrl) else null
        }
    val fallbackBackdropBrush =
        remember {
            Brush.verticalGradient(colors = listOf(MythosPalette.VoidNight, MythosPalette.MysticTeal))
        }
    val headerScrimBrush =
        remember(pageBg) {
            Brush.verticalGradient(
                colorStops =
                    arrayOf(
                        0.0f to Color.Black.copy(alpha = 0.56f),
                        0.58f to Color.Black.copy(alpha = 0.44f),
                        0.86f to pageBg.copy(alpha = 0.88f),
                        1.0f to pageBg,
                    ),
            )
        }
    val baseBodyLarge = MaterialTheme.typography.bodyLarge
    val clampedFontSp = fontSizeSp.coerceIn(15, 22)
    val activePassageStyle =
        remember(baseBodyLarge, clampedFontSp) {
            baseBodyLarge.copy(
                fontFamily = FontFamily.Serif,
                fontSize = clampedFontSp.sp,
                lineHeight = (clampedFontSp * 1.55f).sp,
                fontWeight = FontWeight.Medium,
            )
        }
    val inactivePassageStyle =
        remember(baseBodyLarge, clampedFontSp) {
            baseBodyLarge.copy(
                fontFamily = FontFamily.Serif,
                fontSize = clampedFontSp.sp,
                lineHeight = (clampedFontSp * 1.55f).sp,
            )
        }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = pageBg,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top blurred cover header + book artwork card
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(260.dp),
            ) {
                // Blurred cover backdrop
                if (coverUrl != null) {
                    val blurMod =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Modifier.blur(26.dp)
                        } else {
                            Modifier
                        }
                    SubcomposeAsyncImage(
                        model = coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .then(blurMod),
                        error = {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .background(fallbackBackdropBrush),
                            )
                        },
                    )
                } else {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(fallbackBackdropBrush),
                    )
                }

                // Scrim blending smoothly into the reading surface below
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(headerScrimBrush),
                )

                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoundedSquareIconButton(
                            icon = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Minimize audiobook player",
                            onClick = onCollapse,
                            containerColor = Color.Black.copy(alpha = 0.34f),
                            contentColor = Color.White,
                            borderColor = Color.White.copy(alpha = 0.18f),
                        )

                        Column(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = book?.title ?: "Audiobook",
                                style =
                                    MaterialTheme.typography.titleMedium.copy(
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.chapterTitle.isNotBlank()) {
                                Text(
                                    text = state.chapterTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        RoundedSquareIconButton(
                            icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            contentDescription = "Bookmark current passage",
                            onClick = onBookmarkClick,
                            containerColor = Color.Black.copy(alpha = 0.34f),
                            contentColor = if (isBookmarked) MythosPalette.GoldenEmber else Color.White,
                            borderColor = Color.White.copy(alpha = 0.18f),
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    if (book != null) {
                        BookCoverArtwork(
                            serverUrl = serverUrl,
                            book = book,
                            modifier =
                                Modifier
                                    .width(102.dp)
                                    .height(148.dp)
                                    .shadow(10.dp, RoundedCornerShape(12.dp))
                                    .clip(RoundedCornerShape(12.dp)),
                        )
                    }
                }
            }

            // Error notice banner if synthesis failed
            if (!state.errorMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            // Synced scrolling transcript
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
            ) {
                if (state.passages.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = accentColor)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(
                            items = state.passages,
                            key = { _, p -> "${p.chapterIndex}:${p.index}" },
                        ) { index, passage ->
                            val isCurrent = index == state.currentPassageIndex
                            if (isCurrent) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = activeCardBg,
                                    tonalElevation = 1.dp,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable { onSelectPassage(index) },
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(IntrinsicSize.Min),
                                    ) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .width(3.5.dp)
                                                    .fillMaxHeight()
                                                    .background(accentColor),
                                        )
                                        Text(
                                            text = passage.text,
                                            style = activePassageStyle,
                                            color = inkColor,
                                            modifier =
                                                Modifier
                                                    .weight(1f)
                                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = passage.text,
                                    style = inactivePassageStyle,
                                    color =
                                        inkColor.copy(
                                            alpha =
                                                if (index <
                                                    state.currentPassageIndex
                                                ) {
                                                    0.56f
                                                } else {
                                                    0.78f
                                                },
                                        ),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onSelectPassage(index) }
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    // Quick return pill if user scrolled away from the active spoken passage
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !activeVisible && state.passages.isNotEmpty(),
                        enter =
                            fadeIn(
                                androidx.compose.animation.core
                                    .tween(if (reducedMotion) 0 else 180),
                            ),
                        exit =
                            fadeOut(
                                androidx.compose.animation.core
                                    .tween(if (reducedMotion) 0 else 120),
                            ),
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp),
                    ) {
                        Surface(
                            onClick = {
                                scope.launch {
                                    listState.animateScrollToItem(
                                        state.currentPassageIndex.coerceIn(0, state.passages.lastIndex),
                                        scrollOffset = -18,
                                    )
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = accentColor,
                            shadowElevation = 4.dp,
                        ) {
                            Text(
                                text = "Sync to current passage",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = onAccentColor,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }

            // Bottom Audiobook Transport & Controls
            Surface(
                color = pageBg,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Slider(
                        value = dragFraction.coerceIn(0f, 1f),
                        onValueChange = { value ->
                            isDraggingSlider = true
                            dragFraction = value
                        },
                        onValueChangeFinished = {
                            isDraggingSlider = false
                            onScrubChapter(dragFraction)
                        },
                        colors =
                            SliderDefaults.colors(
                                thumbColor = accentColor,
                                activeTrackColor = accentColor,
                                inactiveTrackColor = accentColor.copy(alpha = 0.22f),
                            ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val previewElapsed =
                            if (isDraggingSlider) {
                                (state.timing.totalMs * dragFraction).toLong()
                            } else {
                                state.timing.elapsedMs
                            }
                        val previewRemaining = (state.timing.totalMs - previewElapsed).coerceAtLeast(0L)

                        Text(
                            text = NarratorPassageExtractor.formatDuration(previewElapsed),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = inkColor.copy(alpha = 0.72f),
                        )
                        Text(
                            text = state.statusText.ifBlank { state.activeVoiceName },
                            style = MaterialTheme.typography.labelSmall,
                            color = inkColor.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                        )
                        Text(
                            text = "≈${NarratorPassageExtractor.formatDuration(previewRemaining)} left",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = inkColor.copy(alpha = 0.72f),
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Main transport buttons row: |<   -10s   [Play/Pause]   +10s   >|
                    val canPrev = hasChapters && state.chapterIndex > 0
                    val canNext = hasChapters && state.chapterIndex < state.totalChapters - 1
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularTransportButton(
                            icon = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous chapter",
                            enabled = canPrev,
                            containerColor = controlButtonBg,
                            tint = inkColor.copy(alpha = if (canPrev) 0.9f else 0.35f),
                            size = 48.dp,
                            onClick = onPrevChapter,
                        )

                        CircularTransportButton(
                            icon = Icons.Rounded.Replay10,
                            contentDescription = "Rewind 10 seconds",
                            containerColor = controlButtonBg,
                            tint = inkColor.copy(alpha = 0.9f),
                            size = 50.dp,
                            onClick = { onSeekDeltaMs(-10_000L) },
                        )

                        Surface(
                            onClick = onTogglePlayPause,
                            shape = CircleShape,
                            color = accentColor,
                            shadowElevation = 6.dp,
                            modifier = Modifier.size(68.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (state.isPreparing) {
                                    CircularProgressIndicator(
                                        color = onAccentColor,
                                        strokeWidth = 2.5.dp,
                                        modifier = Modifier.size(28.dp),
                                    )
                                } else {
                                    val playIcon =
                                        if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow
                                    val playDesc =
                                        if (state.isPlaying) "Pause narration" else "Play narration"
                                    Icon(
                                        imageVector = playIcon,
                                        contentDescription = playDesc,
                                        tint = onAccentColor,
                                        modifier = Modifier.size(34.dp),
                                    )
                                }
                            }
                        }

                        CircularTransportButton(
                            icon = Icons.Rounded.Forward10,
                            contentDescription = "Forward 10 seconds",
                            containerColor = controlButtonBg,
                            tint = inkColor.copy(alpha = 0.9f),
                            size = 50.dp,
                            onClick = { onSeekDeltaMs(10_000L) },
                        )

                        CircularTransportButton(
                            icon = Icons.Rounded.SkipNext,
                            contentDescription = "Next chapter",
                            enabled = canNext,
                            containerColor = controlButtonBg,
                            tint = inkColor.copy(alpha = if (canNext) 0.9f else 0.35f),
                            size = 48.dp,
                            onClick = onNextChapter,
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = inkColor.copy(alpha = 0.1f))
                    Spacer(modifier = Modifier.height(6.dp))

                    // Bottom utility row: Chapters | Voice | 1.0x | Timer | More
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AudiobookToolbarButton(
                            icon = Icons.Rounded.FormatListBulleted,
                            label = "Chapters",
                            tint = inkColor,
                            enabled = hasChapters,
                            onClick = onOpenChapters,
                            modifier = Modifier.weight(1f),
                        )
                        AudiobookToolbarButton(
                            icon = Icons.Rounded.RecordVoiceOver,
                            label = "Voice",
                            tint = inkColor,
                            onClick = onOpenVoices,
                            modifier = Modifier.weight(1f),
                        )
                        AudiobookToolbarButton(
                            icon = Icons.Rounded.Speed,
                            label = String.format(Locale.US, "%.1f×", state.speed),
                            tint = inkColor,
                            onClick = { showSpeedSheet = true },
                            modifier = Modifier.weight(1f),
                        )
                        val timerLabel =
                            when {
                                state.sleepTimer == SleepTimerOption.END_OF_CHAPTER -> "Ch. end"
                                state.sleepRemainingMs != null ->
                                    NarratorPassageExtractor.formatDuration(
                                        state.sleepRemainingMs,
                                    )
                                else -> "Timer"
                            }
                        AudiobookToolbarButton(
                            icon = Icons.Rounded.Timer,
                            label = timerLabel,
                            tint = if (state.sleepTimer != SleepTimerOption.OFF) accentColor else inkColor,
                            onClick = { showTimerSheet = true },
                            modifier = Modifier.weight(1f),
                        )
                        AudiobookToolbarButton(
                            icon = Icons.Rounded.MoreHoriz,
                            label = "More",
                            tint = inkColor,
                            onClick = { showMoreSheet = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    // Speed & Pitch Modal Sheet
    if (showSpeedSheet) {
        ModalBottomSheet(onDismissRequest = { showSpeedSheet = false }) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Playback Speed & Pitch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Speed", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = String.format(Locale.US, "%.2f×", state.speed),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = state.speed,
                    onValueChange = onSetSpeed,
                    valueRange = 0.5f..2.5f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { preset ->
                        FilterChip(
                            selected = kotlin.math.abs(state.speed - preset) < 0.05f,
                            onClick = { onSetSpeed(preset) },
                            label = { Text("$preset×") },
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Pitch", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = String.format(Locale.US, "%.2f×", state.pitch),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = state.pitch,
                    onValueChange = onSetPitch,
                    valueRange = 0.75f..1.5f,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    // Sleep Timer Modal Sheet
    if (showTimerSheet) {
        ModalBottomSheet(onDismissRequest = { showTimerSheet = false }) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Sleep Timer",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                SleepTimerOption.entries.forEach { option ->
                    val selected = state.sleepTimer == option
                    Surface(
                        onClick = {
                            onSetSleepTimer(option)
                            showTimerSheet = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            } else {
                                Color.Transparent
                            },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val optionColor =
                                if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = optionColor,
                            )
                            if (selected) {
                                Text(
                                    text = "Active",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    // More Options Modal Sheet
    if (showMoreSheet) {
        ModalBottomSheet(onDismissRequest = { showMoreSheet = false }) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Audiobook Options",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-advance chapters", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Continue reading into the next chapter automatically",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.autoAdvanceChapters,
                        onCheckedChange = onSetAutoAdvance,
                    )
                }
                HorizontalDivider()
                TextButton(
                    onClick = {
                        showMoreSheet = false
                        onStopAndClose()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Stop narration & exit Listen mode",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun CircularTransportButton(
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color,
    tint: Color,
    size: Dp,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = containerColor,
        shadowElevation = 2.dp,
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
            )
        }
    }
}

@Composable
private fun AudiobookToolbarButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    LabeledToolbarButton(
        icon = icon,
        label = label,
        contentColor = tint.copy(alpha = if (enabled) 0.88f else 0.35f),
        onClick = onClick,
        enabled = enabled,
        iconSize = 22.dp,
        modifier = modifier,
    )
}

/**
 * Compact floating mini-player bar shown over the visual reader when Listen mode is collapsed
 * while narration remains active.
 */
@Composable
fun AudiobookMiniPlayerBar(
    state: NarratorUiState,
    onTogglePlayPause: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .clickable(onClick = onExpand),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.chapterTitle.ifBlank { state.activeVoiceName },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        state.statusText.ifBlank {
                            "${state.activeVoiceName} · ${String.format(
                                Locale.US,
                                "%.1f×",
                                state.speed,
                            )}"
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onTogglePlayPause) {
                if (state.isPreparing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                    )
                }
            }
            IconButton(onClick = onExpand) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Expand audiobook player")
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "Stop narration")
            }
        }
    }
}
