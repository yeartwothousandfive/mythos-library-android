package com.mythos.library.feature.reader

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.feature.annotations.AnnotationEditorMode
import com.mythos.library.feature.annotations.AnnotationEditorSheet
import com.mythos.library.feature.annotations.DeleteAnnotationConfirmDialog
import com.mythos.library.feature.annotations.ReaderNotebookSheet
import com.mythos.library.feature.annotations.ReaderNotebookTab
import com.mythos.library.feature.reader.tts.AudiobookListenOverlay
import com.mythos.library.feature.reader.tts.AudiobookMiniPlayerBar
import com.mythos.library.feature.reader.tts.ManageVoicesOverlay
import kotlin.math.roundToInt

private val REFLOWABLE_BOOK_FORMATS = setOf("epub", "mobi", "azw", "azw3", "kf8")
private val LISTEN_SUPPORTED_FORMATS = REFLOWABLE_BOOK_FORMATS + "txt"

private fun isReflowableBookFormat(format: String?): Boolean =
    format?.lowercase() in REFLOWABLE_BOOK_FORMATS

private fun supportsListenMode(format: String?): Boolean =
    format?.lowercase() in LISTEN_SUPPORTED_FORMATS

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: Long,
    fileId: Long,
    initialTargetPositionJson: String? = null,
    onClose: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val narratorState by viewModel.narratorState.collectAsStateWithLifecycle()

    var showChrome by rememberSaveable { mutableStateOf(true) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showNotebookSheet by remember { mutableStateOf(false) }
    var showAudiobookOverlay by rememberSaveable { mutableStateOf(false) }
    var showManageVoices by remember { mutableStateOf(false) }
    var notebookInitialTab by remember { mutableStateOf(ReaderNotebookTab.BOOKMARKS) }
    var editorMode by remember { mutableStateOf<AnnotationEditorMode?>(null) }
    var pendingDelete by remember { mutableStateOf<AnnotationEntity?>(null) }

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf((state.currentPercent / 100.0).toFloat().coerceIn(0f, 1f)) }

    LaunchedEffect(state.currentPercent, isScrubbing) {
        if (!isScrubbing) {
            scrubFraction = (state.currentPercent / 100.0).toFloat().coerceIn(0f, 1f)
        }
    }

    LaunchedEffect(bookId, fileId, initialTargetPositionJson) {
        showAudiobookOverlay = false
        showManageVoices = false
        showTocSheet = false
        viewModel.load(bookId, fileId, initialTargetPositionJson)
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.onReaderDisposed()
        }
    }

    LaunchedEffect(state.statusNotice) {
        state.statusNotice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeNotice()
        }
    }

    BackHandler(enabled = showManageVoices || showAudiobookOverlay) {
        when {
            showManageVoices -> showManageVoices = false
            showAudiobookOverlay -> showAudiobookOverlay = false
        }
    }

    val handleHighlightSelection: (ReaderHighlightSelection) -> Unit = { sel ->
        val book = state.book
        if (book != null) {
            if (sel.openNoteEditor) {
                editorMode = AnnotationEditorMode.CreateHighlight(
                    bookId = book.id,
                    fileId = state.file?.id,
                    format = state.file?.format,
                    quoteText = sel.selectedText,
                    positionJson = sel.positionJson,
                    locationLabel = sel.locationLabel,
                    initialColor = sel.color,
                )
            } else {
                viewModel.createHighlight(
                    selectedText = sel.selectedText,
                    color = sel.color,
                    note = null,
                    positionJson = sel.positionJson,
                    locationLabel = sel.locationLabel,
                )
            }
        }
    }

    val handleInlineHighlightClick: (Long) -> Unit = { highlightId ->
        viewModel.findHighlightById(highlightId)?.let { hl ->
            editorMode = AnnotationEditorMode.EditHighlight(hl)
        }
    }

    // 409 Conflict cross-device progress resolution dialog
    val conflict = state.conflictProgress
    if (conflict != null) {
        val remotePct = conflict.progressPercent?.let { "${it.toInt()}%" } ?: "another spot"
        val remoteLabel = conflict.locationLabel?.let { " ($it)" }.orEmpty()
        AlertDialog(
            onDismissRequest = viewModel::keepLocalConflictPosition,
            title = { Text("Newer Progress on Another Device") },
            text = {
                Text(
                    "Another device saved a newer position at $remotePct$remoteLabel. " +
                        "Jump to the latest position, or keep this device's position (${state.currentPercent.toInt()}%)?",
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::acceptServerConflictPosition) {
                    Text("Jump to Latest")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::keepLocalConflictPosition) {
                    Text("Keep Mine")
                }
            },
        )
    }

    val activeSpokenSpan = narratorState.activeSpokenSpan
    val canListen = supportsListenMode(state.file?.format)
    val hasChapters = state.chapters.isNotEmpty()
    val hasScrubber = hasChapters || state.totalPages > 1

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            // Also wait while the state still belongs to a previously opened file
            state.isLoading || (state.error == null && state.file?.id != fileId) -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.error != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = state.error!!, style = MaterialTheme.typography.bodyLarge)
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = onClose) { Text("Back") }
                }
            }
            state.file != null && state.localFile != null -> {
                val file = state.file!!
                val localFile = state.localFile!!
                when (file.format.lowercase()) {
                    "epub", "mobi", "azw", "azw3", "kf8" -> EpubMobiReaderView(
                        localFile = localFile,
                        filename = file.originalFilename,
                        initialPositionJson = state.initialPositionJson,
                        jumpPositionJson = state.jumpPositionJson,
                        theme = state.theme,
                        fontSizeSp = state.fontSizeSp,
                        continuousScroll = state.continuousScroll,
                        highlights = state.highlights,
                        activeSpokenSpan = activeSpokenSpan,
                        chromeVisible = showChrome,
                        onBookLoaded = viewModel::onReflowableBookLoaded,
                        onLocatorChanged = viewModel::onReflowableLocatorChanged,
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
                        onHighlightSelection = handleHighlightSelection,
                        onHighlightClick = handleInlineHighlightClick,
                        onSelectionCopied = viewModel::notifyCopiedToClipboard,
                        onLog = viewModel::logEngineEvent,
                    )
                    "pdf" -> PdfBookReaderView(
                        localFile = localFile,
                        initialPositionJson = state.initialPositionJson,
                        jumpPositionJson = state.jumpPositionJson,
                        theme = state.theme,
                        onPageMeta = viewModel::onPageMetaUpdated,
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
                        onLog = viewModel::logEngineEvent,
                    )
                    "cbz" -> CbzBookReaderView(
                        localFile = localFile,
                        initialPositionJson = state.initialPositionJson,
                        jumpPositionJson = state.jumpPositionJson,
                        rtl = state.comicRtl,
                        theme = state.theme,
                        onPageMeta = viewModel::onPageMetaUpdated,
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
                        onLog = viewModel::logEngineEvent,
                    )
                    "txt" -> TxtBookReaderView(
                        localFile = localFile,
                        initialPositionJson = state.initialPositionJson,
                        jumpPositionJson = state.jumpPositionJson,
                        theme = state.theme,
                        fontSizeSp = state.fontSizeSp,
                        highlights = state.highlights,
                        activeSpokenSpan = activeSpokenSpan,
                        chromeVisible = showChrome,
                        onTxtLoaded = viewModel::onTxtBookLoaded,
                        onPageMeta = viewModel::onPageMetaUpdated,
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
                        onHighlightSelection = handleHighlightSelection,
                        onHighlightClick = handleInlineHighlightClick,
                        onSelectionCopied = viewModel::notifyCopiedToClipboard,
                        onLog = viewModel::logEngineEvent,
                    )
                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = ".${file.format.uppercase()} archives open best in an external reader app.",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            viewModel.transferManager.buildExternalOpenIntent(localFile, file.mimeType),
                                        )
                                    }.onFailure { err ->
                                        viewModel.logEngineEvent(
                                            LogLevel.WARN,
                                            "No external app available for .${file.format}: ${err.localizedMessage ?: err.javaClass.simpleName}",
                                            null,
                                        )
                                        Toast.makeText(context, "No external app available for .${file.format}", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
                                Text(" Open Externally")
                            }
                        }
                    }
                }
            }
        }

        // Top Reader Overlay (rounded square controls + book title & chapter subtitle)
        AnimatedVisibility(
            visible = showChrome && !showAudiobookOverlay && !showManageVoices,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                tonalElevation = 4.dp,
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .statusBarsPadding()
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ReaderTopSquareButton(
                        onClick = onClose,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Close reader",
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = hasChapters) { showTocSheet = true }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = state.book?.title ?: "Reader",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = state.currentLabel.ifBlank { state.file?.format?.uppercase().orEmpty() }
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    val isBookmarked = state.isNearCurrentBookmark
                    ReaderTopSquareButton(
                        onClick = {
                            if (isBookmarked) {
                                notebookInitialTab = ReaderNotebookTab.BOOKMARKS
                                showNotebookSheet = true
                            } else {
                                viewModel.addBookmarkHere()
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            contentDescription = if (isBookmarked) "View bookmarks" else "Bookmark current position",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    ReaderTopSquareButton(
                        onClick = {
                            notebookInitialTab = ReaderNotebookTab.BOOKMARKS
                            showNotebookSheet = true
                        },
                    ) {
                        val totalCount = state.totalAnnotationsCount
                        BadgedBox(
                            badge = {
                                if (totalCount > 0) {
                                    Badge {
                                        Text(if (totalCount > 99) "99+" else totalCount.toString())
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bookmarks,
                                contentDescription = "Notebook",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        // Bottom Area: Optional collapsed Audiobook Mini-Player + Bottom Reader Overlay
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(
                visible = narratorState.isActive && !showAudiobookOverlay && !showManageVoices,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                AudiobookMiniPlayerBar(
                    state = narratorState,
                    onTogglePlayPause = viewModel.narrator::togglePlayPause,
                    onExpand = { showAudiobookOverlay = true },
                    onClose = viewModel.narrator::stopAndClose,
                    modifier = if (!showChrome) {
                        Modifier
                            .navigationBarsPadding()
                            .padding(bottom = 10.dp)
                    } else {
                        Modifier
                    },
                )
            }

            AnimatedVisibility(
                visible = showChrome && !showAudiobookOverlay && !showManageVoices,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        // Row 1: Prev Chapter | % | Interactive Progress Scrubber | Chapter Title | Next Chapter
                        val displayPct = if (isScrubbing) {
                            (scrubFraction * 100f).roundToInt().coerceIn(0, 100)
                        } else {
                            state.currentPercent.roundToInt().coerceIn(0, 100)
                        }
                        val displayLabel = if (isScrubbing) {
                            viewModel.previewLabelForScrubFraction(scrubFraction)
                        } else {
                            state.currentLabel.ifBlank { state.file?.format?.uppercase().orEmpty() }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = viewModel::jumpToPrevChapter,
                                enabled = state.canGoPrevChapter,
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipPrevious,
                                    contentDescription = if (hasChapters) "Previous chapter" else "Previous page",
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            Text(
                                text = "$displayPct%",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(40.dp),
                            )

                            if (hasScrubber) {
                                Slider(
                                    value = scrubFraction.coerceIn(0f, 1f),
                                    onValueChange = { value ->
                                        isScrubbing = true
                                        scrubFraction = value
                                    },
                                    onValueChangeFinished = {
                                        isScrubbing = false
                                        viewModel.jumpToScrubFraction(scrubFraction)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 4.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }

                            IconButton(
                                onClick = viewModel::jumpToNextChapter,
                                enabled = state.canGoNextChapter,
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipNext,
                                    contentDescription = if (hasChapters) "Next chapter" else "Next page",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        if (displayLabel.isNotBlank()) {
                            Text(
                                text = displayLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = hasChapters) { showTocSheet = true }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Spacer(modifier = Modifier.height(4.dp))

                        // Row 2: Labeled Reader Actions (Contents | Theme | Listen | Voices)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasChapters) {
                                ReaderBottomActionItem(
                                    icon = Icons.Rounded.FormatListBulleted,
                                    label = "Contents",
                                    onClick = { showTocSheet = true },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            ReaderBottomActionItem(
                                icon = Icons.Rounded.Palette,
                                label = "Theme",
                                onClick = { showAppearanceSheet = true },
                                modifier = Modifier.weight(1f),
                            )
                            if (canListen) {
                                ReaderBottomActionItem(
                                    icon = Icons.Rounded.Headphones,
                                    label = "Listen",
                                    highlighted = narratorState.isPlaying,
                                    onClick = {
                                        viewModel.openAudiobookListenMode()
                                        showAudiobookOverlay = true
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                ReaderBottomActionItem(
                                    icon = Icons.Rounded.RecordVoiceOver,
                                    label = "Voices",
                                    onClick = { showManageVoices = true },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Full-Screen Audiobook Listen Mode with Synced Transcript
        AnimatedVisibility(
            visible = showAudiobookOverlay && narratorState.isActive && !showManageVoices,
            enter = fadeIn() + slideInVertically { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 6 },
        ) {
            AudiobookListenOverlay(
                book = state.book,
                serverUrl = state.serverUrl,
                theme = state.theme,
                fontSizeSp = state.fontSizeSp,
                state = narratorState,
                isBookmarked = state.isNearCurrentBookmark,
                hasChapters = hasChapters,
                onCollapse = { showAudiobookOverlay = false },
                onBookmarkClick = {
                    if (state.isNearCurrentBookmark) {
                        notebookInitialTab = ReaderNotebookTab.BOOKMARKS
                        showNotebookSheet = true
                    } else {
                        viewModel.addBookmarkHere()
                    }
                },
                onTogglePlayPause = viewModel.narrator::togglePlayPause,
                onSeekDeltaMs = viewModel.narrator::seekByDeltaMs,
                onScrubChapter = viewModel.narrator::scrubChapterFraction,
                onSelectPassage = { idx -> viewModel.narrator.jumpToPassage(idx, autoPlay = true) },
                onPrevChapter = viewModel.narrator::previousChapter,
                onNextChapter = viewModel.narrator::nextChapter,
                onOpenChapters = { showTocSheet = true },
                onOpenVoices = { showManageVoices = true },
                onSetSpeed = viewModel.narrator::setSpeed,
                onSetPitch = viewModel.narrator::setPitch,
                onSetSleepTimer = viewModel.narrator::setSleepTimer,
                onSetAutoAdvance = viewModel.narrator::setAutoAdvanceChapters,
                onStopAndClose = {
                    viewModel.narrator.stopAndClose()
                    showAudiobookOverlay = false
                },
            )
        }

        // Full-Screen Manage Voices Overlay (Downloadable Offline Neural Voices + Device Voices)
        AnimatedVisibility(
            visible = showManageVoices,
            enter = fadeIn() + slideInVertically { it / 8 },
            exit = fadeOut() + slideOutVertically { it / 8 },
        ) {
            ManageVoicesOverlay(
                voiceRepository = viewModel.voiceModelRepository,
                selectedVoiceId = narratorState.activeVoiceId,
                onDismiss = { showManageVoices = false },
            )
        }
    }

    if (showTocSheet) {
        ReaderTocSheet(
            bookTitle = state.book?.title ?: "Reader",
            chapters = state.chapters,
            activeIndex = state.activeChapterIndex,
            onSelectChapter = { item ->
                viewModel.jumpToChapter(item)
                showTocSheet = false
            },
            onDismiss = { showTocSheet = false },
        )
    }

    if (showAppearanceSheet) {
        ModalBottomSheet(onDismissRequest = { showAppearanceSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Reader Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderTheme.entries.forEach { t ->
                        FilterChip(
                            selected = state.theme == t,
                            onClick = { viewModel.setTheme(t) },
                            label = { Text(t.label) },
                        )
                    }
                }

                if (isReflowableBookFormat(state.file?.format) || state.file?.format?.lowercase() == "txt") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Font Size: ${state.fontSizeSp} sp", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { viewModel.adjustFontSize(-2) }) { Text("A-") }
                            OutlinedButton(onClick = { viewModel.adjustFontSize(2) }) { Text("A+") }
                        }
                    }
                }

                if (isReflowableBookFormat(state.file?.format)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Continuous Scroll", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Scroll continuously instead of turning pages",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.continuousScroll,
                            onCheckedChange = viewModel::setContinuousScroll,
                        )
                    }
                }

                if (state.file?.format?.lowercase() == "cbz") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Right-to-Left (Manga)", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = state.comicRtl, onCheckedChange = { viewModel.toggleComicRtl() })
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showNotebookSheet) {
        ReaderNotebookSheet(
            initialTab = notebookInitialTab,
            bookmarks = state.bookmarks,
            highlights = state.highlights,
            notes = state.notes,
            currentLocationLabel = state.currentLabel,
            hasCurrentPosition = !state.currentPositionJson.isNullOrBlank(),
            onDismiss = { showNotebookSheet = false },
            onCreateBookmark = { label -> viewModel.addBookmarkHere(label) },
            onOpenManualHighlight = {
                val book = state.book ?: return@ReaderNotebookSheet
                showNotebookSheet = false
                editorMode = AnnotationEditorMode.CreateHighlight(
                    bookId = book.id,
                    fileId = state.file?.id,
                    format = state.file?.format,
                    quoteText = null,
                    positionJson = state.currentPositionJson,
                    locationLabel = state.currentLabel.takeIf { it.isNotBlank() },
                )
            },
            onCreateNote = { title, body -> viewModel.createNote(title, body) },
            onJumpToAnnotation = { ann ->
                viewModel.jumpToAnnotation(ann)
                showNotebookSheet = false
            },
            onEditAnnotation = { ann ->
                showNotebookSheet = false
                editorMode = when (ann.type) {
                    AnnotationType.HIGHLIGHT -> AnnotationEditorMode.EditHighlight(ann)
                    AnnotationType.NOTE -> AnnotationEditorMode.EditNote(ann)
                    else -> AnnotationEditorMode.EditBookmark(ann)
                }
            },
            onDeleteAnnotation = { ann ->
                pendingDelete = ann
            },
        )
    }

    val activeEditor = editorMode
    if (activeEditor != null) {
        AnnotationEditorSheet(
            mode = activeEditor,
            isSaving = state.isSavingAnnotation,
            onDismiss = { editorMode = null },
            onSaveNewHighlight = { text, color, note, locLabel ->
                val mode = activeEditor as? AnnotationEditorMode.CreateHighlight ?: return@AnnotationEditorSheet
                viewModel.createHighlight(
                    selectedText = text,
                    color = color,
                    note = note,
                    positionJson = mode.positionJson,
                    locationLabel = locLabel,
                    onDone = { editorMode = null },
                )
            },
            onUpdateHighlight = { item, color, note ->
                viewModel.updateHighlight(item, color, note, onDone = { editorMode = null })
            },
            onUpdateNote = { item, title, body ->
                viewModel.updateNote(item, title, body, onDone = { editorMode = null })
            },
            onUpdateBookmark = { item, label ->
                viewModel.updateBookmark(item, label, onDone = { editorMode = null })
            },
            onRequestDelete = { item ->
                editorMode = null
                pendingDelete = item
            },
        )
    }

    val toDelete = pendingDelete
    if (toDelete != null) {
        DeleteAnnotationConfirmDialog(
            annotation = toDelete,
            onConfirm = {
                viewModel.deleteAnnotation(toDelete)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun ReaderTopSquareButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun ReaderBottomActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val tint = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
