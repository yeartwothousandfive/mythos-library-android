package com.mythos.library.feature.main

import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mythos.library.core.annotations.AnnotationRepository
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.crypto.AuthSession
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.sync.SyncManager
import com.mythos.library.core.sync.SyncMappers
import com.mythos.library.core.transfer.StagedUpload
import com.mythos.library.core.transfer.TransferManager
import com.mythos.library.core.ui.components.MythosTopBarBrandTitle
import com.mythos.library.feature.annotations.AnnotationEditorMode
import com.mythos.library.feature.annotations.AnnotationEditorSheet
import com.mythos.library.feature.annotations.DeleteAnnotationConfirmDialog
import com.mythos.library.feature.browse.BrowseScreen
import com.mythos.library.feature.detail.BookDetailScreen
import com.mythos.library.feature.downloads.DownloadsScreen
import com.mythos.library.feature.home.HomeScreen
import com.mythos.library.feature.library.LibraryScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

private enum class TopTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    LIBRARY("Library", Icons.Rounded.AutoStories),
    BROWSE("Browse", Icons.Rounded.Explore),
    DOWNLOADS("Downloads", Icons.Rounded.DownloadDone),
}

@HiltViewModel
class MainShellViewModel @Inject constructor(
    private val api: MythosApiService,
    private val authStore: SecureAuthStore,
    private val annotationRepository: AnnotationRepository,
    val dao: MythosDao,
    val syncManager: SyncManager,
    val transferManager: TransferManager,
    private val logger: AppLogger,
) : ViewModel() {

    private val _pendingUploads = MutableStateFlow<List<StagedUpload>>(emptyList())
    val pendingUploads: StateFlow<List<StagedUpload>> = _pendingUploads.asStateFlow()

    private val _uploadNotice = MutableStateFlow<String?>(null)
    val uploadNotice: StateFlow<String?> = _uploadNotice.asStateFlow()

    private val _isSavingAnnotation = MutableStateFlow(false)
    val isSavingAnnotation: StateFlow<Boolean> = _isSavingAnnotation.asStateFlow()

    fun updateHighlight(item: AnnotationEntity, color: HighlightColor, note: String, onDone: () -> Unit) {
        viewModelScope.launch {
            _isSavingAnnotation.value = true
            annotationRepository.updateHighlight(item.bookId, item.id, color, note)
                .onSuccess {
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = "Highlight updated"
                    onDone()
                }
                .onFailure { err ->
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = err.localizedMessage ?: "Could not update highlight"
                }
        }
    }

    fun updateNote(item: AnnotationEntity, title: String, body: String, onDone: () -> Unit) {
        viewModelScope.launch {
            _isSavingAnnotation.value = true
            annotationRepository.updateNote(item.bookId, item.id, title, body)
                .onSuccess {
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = "Note updated"
                    onDone()
                }
                .onFailure { err ->
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = err.localizedMessage ?: "Could not update note"
                }
        }
    }

    fun updateBookmark(item: AnnotationEntity, label: String, onDone: () -> Unit) {
        viewModelScope.launch {
            _isSavingAnnotation.value = true
            annotationRepository.updateBookmark(item.bookId, item.id, label)
                .onSuccess {
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = "Bookmark renamed"
                    onDone()
                }
                .onFailure { err ->
                    _isSavingAnnotation.value = false
                    _uploadNotice.value = err.localizedMessage ?: "Could not rename bookmark"
                }
        }
    }

    fun deleteAnnotation(item: AnnotationEntity) {
        viewModelScope.launch {
            val result = when (item.type) {
                AnnotationType.HIGHLIGHT -> annotationRepository.deleteHighlight(item.bookId, item.id)
                AnnotationType.NOTE -> annotationRepository.deleteNote(item.bookId, item.id)
                else -> annotationRepository.deleteBookmark(item.bookId, item.id)
            }
            result.onSuccess {
                _uploadNotice.value = when (item.type) {
                    AnnotationType.HIGHLIGHT -> "Highlight deleted"
                    AnnotationType.NOTE -> "Note deleted"
                    else -> "Bookmark removed"
                }
            }.onFailure { err ->
                _uploadNotice.value = err.localizedMessage ?: "Could not delete annotation"
            }
        }
    }

    fun sync(forceFull: Boolean = false) {
        viewModelScope.launch {
            syncManager.syncNow(forceFull)
        }
    }

    fun stageUrisForUpload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val staged = mutableListOf<StagedUpload>()
            val errors = mutableListOf<String>()
            uris.forEach { uri ->
                transferManager.stageContentUriForUpload(uri)
                    .onSuccess { staged.add(it) }
                    .onFailure { errors.add(it.localizedMessage ?: "Unsupported file") }
            }
            if (staged.isNotEmpty()) {
                _pendingUploads.value = _pendingUploads.value + staged
            }
            if (errors.isNotEmpty()) {
                _uploadNotice.value = errors.first()
            }
        }
    }

    fun confirmPendingUploads() {
        val list = _pendingUploads.value
        _pendingUploads.value = emptyList()
        logger.i("Transfer", "User confirmed ${list.size} staged upload(s)")
        list.forEach { transferManager.enqueueUpload(it) }
        if (list.isNotEmpty()) {
            _uploadNotice.value = "Queued ${list.size} book(s) for upload."
        }
    }

    fun cancelPendingUploads() {
        val list = _pendingUploads.value
        _pendingUploads.value = emptyList()
        if (list.isNotEmpty()) {
            logger.i("Transfer", "User cancelled ${list.size} staged upload(s)")
        }
        list.forEach { java.io.File(it.cachePath).delete() }
    }

    fun consumeUploadNotice() {
        _uploadNotice.value = null
    }

    fun removeDownload(download: DownloadEntity) {
        viewModelScope.launch {
            transferManager.removeLocalDownload(download)
        }
    }

    fun toggleDynamicColor(current: Boolean) {
        viewModelScope.launch {
            logger.d("UI", "Dynamic color toggled to ${!current}")
            authStore.setDynamicColorEnabled(!current)
        }
    }

    fun signOut() {
        viewModelScope.launch {
            logger.i("Auth", "User initiated sign-out")
            runCatching { api.logout() }.onFailure { err ->
                logger.w("Auth", "Remote logout call failed (${err.localizedMessage ?: err.javaClass.simpleName}); clearing local session anyway")
            }
            authStore.clearTokenOnly()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainShellScreen(
    session: AuthSession,
    isWakingServer: Boolean,
    incomingShareUris: List<Uri> = emptyList(),
    onConsumeIncomingShares: () -> Unit = {},
    onOpenReader: (bookId: Long, fileId: Long, targetPositionJson: String?) -> Unit = { _, _, _ -> },
    onOpenLogs: () -> Unit = {},
    viewModel: MainShellViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableStateOf(TopTab.HOME) }
    var activeBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var notebookEditorMode by remember { mutableStateOf<AnnotationEditorMode?>(null) }
    var notebookPendingDelete by remember { mutableStateOf<AnnotationEntity?>(null) }

    val allBooks by viewModel.dao.observeAllBooks().collectAsStateWithLifecycle(initialValue = emptyList())
    val continueReading by viewModel.dao.observeContinueReading().collectAsStateWithLifecycle(initialValue = emptyList())
    val collections by viewModel.dao.observeCollections().collectAsStateWithLifecycle(initialValue = emptyList())
    val series by viewModel.dao.observeSeries().collectAsStateWithLifecycle(initialValue = emptyList())
    val smartShelves by viewModel.dao.observeSmartShelves().collectAsStateWithLifecycle(initialValue = emptyList())
    val annotations by viewModel.dao.observeAllAnnotations().collectAsStateWithLifecycle(initialValue = emptyList())
    val downloads by viewModel.dao.observeDownloads().collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingMutations by viewModel.dao.observePendingMutationCount().collectAsStateWithLifecycle(initialValue = 0)
    val syncState by viewModel.syncManager.syncState.collectAsStateWithLifecycle()
    val pendingUploads by viewModel.pendingUploads.collectAsStateWithLifecycle()
    val uploadNotice by viewModel.uploadNotice.collectAsStateWithLifecycle()
    val isSavingAnnotation by viewModel.isSavingAnnotation.collectAsStateWithLifecycle()

    val downloadedBookIds = downloads
        .filter { it.status == TransferManager.STATUS_COMPLETED }
        .map { it.bookId }
        .toSet()
    val booksById = allBooks.associateBy { it.id }

    val pickUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.stageUrisForUpload(uris)
        }
    }

    LaunchedEffect(session.serverUrl) {
        viewModel.sync(forceFull = false)
    }

    LaunchedEffect(incomingShareUris) {
        if (incomingShareUris.isNotEmpty()) {
            viewModel.stageUrisForUpload(incomingShareUris)
            onConsumeIncomingShares()
        }
    }

    LaunchedEffect(uploadNotice) {
        uploadNotice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            viewModel.consumeUploadNotice()
        }
    }

    if (pendingUploads.isNotEmpty()) {
        val summary = pendingUploads.joinToString("\n") {
            "• ${it.originalFilename} (${SyncMappers.formatBytes(it.sizeBytes)})"
        }
        AlertDialog(
            onDismissRequest = viewModel::cancelPendingUploads,
            title = { Text("Upload to Mythos Library?") },
            text = { Text(summary) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmPendingUploads) {
                    Text("Upload")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelPendingUploads) {
                    Text("Cancel")
                }
            },
        )
    }

    val openBookId = activeBookId
    if (openBookId != null) {
        BookDetailScreen(
            bookId = openBookId,
            serverUrl = session.serverUrl,
            onBack = { activeBookId = null },
            onOpenReader = onOpenReader,
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        if (selectedTab == TopTab.HOME) {
                            MythosTopBarBrandTitle()
                        } else {
                            Text(selectedTab.label)
                        }
                    },
                    actions = {
                        IconButton(onClick = { viewModel.sync(forceFull = true) }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Sync now")
                        }
                        IconButton(onClick = onOpenLogs) {
                            Icon(Icons.Rounded.BugReport, contentDescription = "App logs")
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            IconButton(
                                onClick = {
                                    val nextEnabled = !session.dynamicColorEnabled
                                    viewModel.toggleDynamicColor(session.dynamicColorEnabled)
                                    Toast.makeText(
                                        context,
                                        if (nextEnabled) {
                                            "Material You dynamic color enabled"
                                        } else {
                                            "Mythos brand palette enabled"
                                        },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Palette,
                                    contentDescription = if (session.dynamicColorEnabled) {
                                        "Switch to Mythos brand palette"
                                    } else {
                                        "Switch to Material You dynamic color"
                                    },
                                    tint = if (session.dynamicColorEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        LocalContentColor.current
                                    },
                                )
                            }
                        }
                        IconButton(onClick = viewModel::signOut) {
                            Icon(Icons.Rounded.Logout, contentDescription = "Sign out")
                        }
                    },
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        TopTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (useRail) {
                    NavigationRail {
                        TopTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                    if (isWakingServer) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "Waking up your Mythos server… cached books stay available offline.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                        when (selectedTab) {
                            TopTab.HOME -> HomeScreen(
                                serverUrl = session.serverUrl,
                                allBooks = allBooks,
                                continueReading = continueReading,
                                downloadedBookIds = downloadedBookIds,
                                pendingMutations = pendingMutations,
                                isSyncing = syncState.isSyncing,
                                lastSyncError = syncState.lastError,
                                onRefresh = { viewModel.sync(forceFull = false) },
                                onBookClick = { activeBookId = it },
                                onOpenLogs = onOpenLogs,
                            )
                            TopTab.LIBRARY -> LibraryScreen(
                                serverUrl = session.serverUrl,
                                allBooks = allBooks,
                                downloadedBookIds = downloadedBookIds,
                                isSyncing = syncState.isSyncing,
                                onRefresh = { viewModel.sync(forceFull = false) },
                                onBookClick = { activeBookId = it },
                            )
                            TopTab.BROWSE -> BrowseScreen(
                                collections = collections,
                                series = series,
                                smartShelves = smartShelves,
                                annotations = annotations,
                                booksById = booksById,
                                onOpenBook = { activeBookId = it },
                                onOpenAnnotationInReader = { ann ->
                                    val readyForBook = downloads.filter { dl ->
                                        dl.bookId == ann.bookId &&
                                            dl.status == TransferManager.STATUS_COMPLETED &&
                                            File(dl.localPath).exists()
                                    }
                                    val targetDownload = ann.bookFileId?.let { fId ->
                                        readyForBook.firstOrNull { it.fileId == fId }
                                    } ?: ann.format?.let { fmt ->
                                        readyForBook.firstOrNull { it.format.equals(fmt, ignoreCase = true) }
                                    } ?: readyForBook.firstOrNull()

                                    if (targetDownload != null) {
                                        onOpenReader(ann.bookId, targetDownload.fileId, ann.positionJson)
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "Download this book first to jump directly to the annotation.",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        activeBookId = ann.bookId
                                    }
                                },
                                onEditAnnotation = { ann ->
                                    notebookEditorMode = when (ann.type) {
                                        AnnotationType.HIGHLIGHT -> AnnotationEditorMode.EditHighlight(ann)
                                        AnnotationType.NOTE -> AnnotationEditorMode.EditNote(ann)
                                        else -> AnnotationEditorMode.EditBookmark(ann)
                                    }
                                },
                                onDeleteAnnotation = { ann ->
                                    notebookPendingDelete = ann
                                },
                            )
                            TopTab.DOWNLOADS -> DownloadsScreen(
                                downloads = downloads,
                                booksById = booksById,
                                onOpenBook = { activeBookId = it },
                                onRemoveDownload = viewModel::removeDownload,
                                onPickUploadFile = {
                                    pickUploadLauncher.launch(arrayOf("*/*"))
                                },
                            )
                        }
                    }
                }
            }
        }

        val activeNotebookEditor = notebookEditorMode
        if (activeNotebookEditor != null) {
            AnnotationEditorSheet(
                mode = activeNotebookEditor,
                isSaving = isSavingAnnotation,
                onDismiss = { notebookEditorMode = null },
                onUpdateHighlight = { item, color, note ->
                    viewModel.updateHighlight(item, color, note, onDone = { notebookEditorMode = null })
                },
                onUpdateNote = { item, title, body ->
                    viewModel.updateNote(item, title, body, onDone = { notebookEditorMode = null })
                },
                onUpdateBookmark = { item, label ->
                    viewModel.updateBookmark(item, label, onDone = { notebookEditorMode = null })
                },
                onRequestDelete = { item ->
                    notebookEditorMode = null
                    notebookPendingDelete = item
                },
            )
        }

        val toDelete = notebookPendingDelete
        if (toDelete != null) {
            DeleteAnnotationConfirmDialog(
                annotation = toDelete,
                onConfirm = {
                    viewModel.deleteAnnotation(toDelete)
                    notebookPendingDelete = null
                },
                onDismiss = { notebookPendingDelete = null },
            )
        }
    }
}
