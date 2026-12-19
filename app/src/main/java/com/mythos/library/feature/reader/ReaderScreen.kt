package com.mythos.library.feature.reader

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material3.AlertDialog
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
import com.mythos.library.core.logging.LogLevel

private val REFLOWABLE_BOOK_FORMATS = setOf("epub", "mobi", "azw", "azw3", "kf8")

private fun isReflowableBookFormat(format: String?): Boolean =
    format?.lowercase() in REFLOWABLE_BOOK_FORMATS

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: Long,
    fileId: Long,
    onClose: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showChrome by rememberSaveable { mutableStateOf(true) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }

    LaunchedEffect(bookId, fileId) {
        viewModel.load(bookId, fileId)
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
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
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
                        onRelocate = viewModel::onPositionChanged,
                        onCenterTap = { showChrome = !showChrome },
                        onJumpConsumed = viewModel::consumeJumpPosition,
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
                        IconButton(onClick = viewModel::addBookmarkHere) {
                            Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Bookmark current position")
                        }
                        IconButton(onClick = { showBookmarksSheet = true }) {
                            Icon(Icons.Rounded.Bookmarks, contentDescription = "Bookmarks")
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

    if (showBookmarksSheet) {
        ModalBottomSheet(onDismissRequest = { showBookmarksSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Bookmarks (${state.bookmarks.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (state.bookmarks.isEmpty()) {
                    Text(
                        text = "No bookmarks saved yet. Tap the bookmark icon in the top bar to mark this page.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.bookmarks, key = { it.id }) { bm ->
                            Surface(
                                tonalElevation = 2.dp,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.jumpToBookmark(bm)
                                        showBookmarksSheet = false
                                    },
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = bm.label ?: bm.locationLabel ?: "Bookmark",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    if (!bm.locationLabel.isNullOrBlank()) {
                                        Text(
                                            text = bm.locationLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}
