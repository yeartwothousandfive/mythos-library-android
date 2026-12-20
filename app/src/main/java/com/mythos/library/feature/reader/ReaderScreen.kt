package com.mythos.library.feature.reader

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

private val REFLOWABLE_BOOK_FORMATS = setOf("epub", "mobi", "azw", "azw3", "kf8")

private fun isReflowableBookFormat(format: String?): Boolean =
    format?.lowercase() in REFLOWABLE_BOOK_FORMATS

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
    var showChrome by rememberSaveable { mutableStateOf(true) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showNotebookSheet by remember { mutableStateOf(false) }
    var notebookInitialTab by remember { mutableStateOf(ReaderNotebookTab.BOOKMARKS) }
    var editorMode by remember { mutableStateOf<AnnotationEditorMode?>(null) }
    var pendingDelete by remember { mutableStateOf<AnnotationEntity?>(null) }

    LaunchedEffect(bookId, fileId, initialTargetPositionJson) {
        viewModel.load(bookId, fileId, initialTargetPositionJson)
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.flushProgressNow()
        }
    }

    LaunchedEffect(state.statusNotice) {
        state.statusNotice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeNotice()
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
                        chromeVisible = showChrome,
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
                        chromeVisible = showChrome,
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

        // Top Material 3 Reader Overlay
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                tonalElevation = 4.dp,
            ) {
                TopAppBar(
                    modifier = Modifier.statusBarsPadding(),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0f)),
                    title = {
                        Text(
                            text = state.book?.title ?: "Reader",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close reader")
                        }
                    },
                    actions = {
                        val isBookmarked = state.isNearCurrentBookmark
                        IconButton(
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
                            )
                        }
                        IconButton(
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
                                Icon(Icons.Rounded.Bookmarks, contentDescription = "Notebook: bookmarks, highlights, and notes")
                            }
                        }
                        IconButton(onClick = { showAppearanceSheet = true }) {
                            Icon(Icons.Rounded.TextFormat, contentDescription = "Appearance")
                        }
                    },
                )
            }
        }

        // Bottom Material 3 Progress Overlay
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.currentLabel.ifBlank { state.file?.format?.uppercase().orEmpty() },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${state.currentPercent.toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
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
