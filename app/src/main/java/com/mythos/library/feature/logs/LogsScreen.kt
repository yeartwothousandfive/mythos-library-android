package com.mythos.library.feature.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogEntry
import com.mythos.library.core.logging.LogLevel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LogsViewModel @Inject constructor(
    private val appLogger: AppLogger,
) : ViewModel() {

    val entries: StateFlow<List<LogEntry>> = appLogger.entries

    fun diagnosticHeader(
        serverUrl: String,
        levelFilter: LogLevel?,
        shownEntries: Int,
        totalEntries: Int,
    ): String = appLogger.buildDiagnosticHeader(
        serverUrl = serverUrl,
        levelFilter = levelFilter,
        shownEntries = shownEntries,
        totalEntries = totalEntries,
    )

    fun formatReport(levelFilter: LogLevel?, serverUrl: String): String =
        appLogger.formatReport(levelFilter = levelFilter, serverUrl = serverUrl)

    fun suggestedExportFilename(): String = appLogger.suggestedExportFilename()

    fun prepareShareIntent(levelFilter: LogLevel?, serverUrl: String): Result<Intent> = runCatching {
        val file = appLogger.writeExportFile(levelFilter = levelFilter, serverUrl = serverUrl)
        appLogger.buildShareIntent(file)
    }

    fun clearLogs() {
        appLogger.clear()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    serverUrl: String,
    onBack: () -> Unit,
    viewModel: LogsViewModel = hiltViewModel(),
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allEntries by viewModel.entries.collectAsStateWithLifecycle()

    var selectedLevelName by rememberSaveable { mutableStateOf<String?>(null) }
    var wrapLines by rememberSaveable { mutableStateOf(false) }
    var justCopied by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val selectedLevel = selectedLevelName?.let { name ->
        LogLevel.entries.firstOrNull { it.name == name }
    }
    val filteredEntries = remember(allEntries, selectedLevel) {
        if (selectedLevel == null) {
            allEntries
        } else {
            allEntries.filter { it.level == selectedLevel }
        }
    }
    val diagnosticHeader = remember(serverUrl, selectedLevel, filteredEntries.size, allEntries.size) {
        viewModel.diagnosticHeader(
            serverUrl = serverUrl,
            levelFilter = selectedLevel,
            shownEntries = filteredEntries.size,
            totalEntries = allEntries.size,
        )
    }

    val verticalScrollState = rememberScrollState()
    val horizontalScrollState = rememberScrollState()

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(2_000L)
            justCopied = false
        }
    }

    var autoScrollPending by remember(selectedLevelName) { mutableStateOf(true) }

    LaunchedEffect(autoScrollPending, verticalScrollState.maxValue) {
        if (autoScrollPending && verticalScrollState.maxValue in 1 until Int.MAX_VALUE) {
            verticalScrollState.scrollTo(verticalScrollState.maxValue)
            autoScrollPending = false
        }
    }

    fun copyLogsToClipboard() {
        val report = viewModel.formatReport(selectedLevel, serverUrl)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("Mythos Library Logs", report))
        justCopied = true
        Toast.makeText(context, "Copied logs to clipboard", Toast.LENGTH_SHORT).show()
    }

    val saveLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        if (uri != null) {
            val report = viewModel.formatReport(selectedLevel, serverUrl)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(report.toByteArray(Charsets.UTF_8))
                        } ?: error("Unable to open output file")
                    }
                }
                result.onSuccess {
                    Toast.makeText(context, "Logs saved", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "Export failed: ${err.localizedMessage ?: "Write error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    fun shareLogs() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                viewModel.prepareShareIntent(selectedLevel, serverUrl)
            }
            result.onSuccess { intent ->
                runCatching { context.startActivity(intent) }.onFailure {
                    Toast.makeText(context, "No app available to share logs", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    "Share failed: ${err.localizedMessage ?: "Error"}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear App Logs?") },
            text = { Text("This removes all saved diagnostic log entries from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearLogs()
                        showClearDialog = false
                        Toast.makeText(context, "Logs cleared", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val colorScheme = MaterialTheme.colorScheme
    val annotatedLogs = remember(diagnosticHeader, filteredEntries, colorScheme) {
        buildLogAnnotatedString(
            header = diagnosticHeader,
            entries = filteredEntries,
            headerColor = colorScheme.onSurfaceVariant,
            timestampColor = colorScheme.onSurfaceVariant,
            errorColor = colorScheme.error,
            warnColor = colorScheme.tertiary,
            infoColor = colorScheme.primary,
            debugColor = colorScheme.outline,
            messageColor = colorScheme.onSurface,
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App Logs") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = ::copyLogsToClipboard) {
                        Icon(
                            imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy logs",
                        )
                    }
                    IconButton(onClick = { saveLogLauncher.launch(viewModel.suggestedExportFilename()) }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Save log file")
                    }
                    IconButton(onClick = ::shareLogs) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share log file")
                    }
                    IconButton(
                        onClick = {
                            if (allEntries.isNotEmpty()) {
                                showClearDialog = true
                            }
                        },
                        enabled = allEntries.isNotEmpty(),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear logs")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedLevel == null,
                        onClick = { selectedLevelName = null },
                        label = { Text("All (${allEntries.size})") },
                    )
                }
                item {
                    val count = allEntries.count { it.level == LogLevel.ERROR }
                    FilterChip(
                        selected = selectedLevel == LogLevel.ERROR,
                        onClick = { selectedLevelName = LogLevel.ERROR.name },
                        label = { Text("Error ($count)") },
                    )
                }
                item {
                    val count = allEntries.count { it.level == LogLevel.WARN }
                    FilterChip(
                        selected = selectedLevel == LogLevel.WARN,
                        onClick = { selectedLevelName = LogLevel.WARN.name },
                        label = { Text("Warn ($count)") },
                    )
                }
                item {
                    val count = allEntries.count { it.level == LogLevel.INFO }
                    FilterChip(
                        selected = selectedLevel == LogLevel.INFO,
                        onClick = { selectedLevelName = LogLevel.INFO.name },
                        label = { Text("Info ($count)") },
                    )
                }
                item {
                    val count = allEntries.count { it.level == LogLevel.DEBUG }
                    FilterChip(
                        selected = selectedLevel == LogLevel.DEBUG,
                        onClick = { selectedLevelName = LogLevel.DEBUG.name },
                        label = { Text("Debug ($count)") },
                    )
                }
                item {
                    FilterChip(
                        selected = wrapLines,
                        onClick = { wrapLines = !wrapLines },
                        label = { Text("Wrap") },
                    )
                }
            }

            // Monospace selectable codeblock card with header copy action
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "mythos-app.log · ${filteredEntries.size} entries",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = ::copyLogsToClipboard,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (justCopied) "Copied" else "Copy")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val bodyModifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(verticalScrollState)
                        .let { mod ->
                            if (wrapLines) mod else mod.horizontalScroll(horizontalScrollState)
                        }
                        .padding(12.dp)

                    Box(modifier = bodyModifier) {
                        SelectionContainer {
                            Text(
                                text = annotatedLogs,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                softWrap = wrapLines,
                            )
                        }
                    }
                }
            }

            // Bottom quick actions: Copy, Save .log, Share
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = ::copyLogsToClipboard,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (justCopied) "Copied" else "Copy")
                }
                FilledTonalButton(
                    onClick = { saveLogLauncher.launch(viewModel.suggestedExportFilename()) },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save .log")
                }
                OutlinedButton(onClick = ::shareLogs) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }
        }
    }
}

private fun buildLogAnnotatedString(
    header: String,
    entries: List<LogEntry>,
    headerColor: Color,
    timestampColor: Color,
    errorColor: Color,
    warnColor: Color,
    infoColor: Color,
    debugColor: Color,
    messageColor: Color,
): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = headerColor)) {
        append(header.trimEnd())
        append("\n\n")
    }
    if (entries.isEmpty()) {
        withStyle(SpanStyle(color = headerColor)) {
            append("(no log entries)")
        }
        return@buildAnnotatedString
    }
    entries.forEachIndexed { index, entry ->
        if (index > 0) append('\n')
        val levelColor = when (entry.level) {
            LogLevel.ERROR -> errorColor
            LogLevel.WARN -> warnColor
            LogLevel.INFO -> infoColor
            LogLevel.DEBUG -> debugColor
        }
        withStyle(SpanStyle(color = timestampColor)) {
            append(entry.timestampUtc)
            append(' ')
        }
        withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.SemiBold)) {
            append("[${entry.level.shortLabel}] ")
            append(entry.tag)
            append(": ")
        }
        withStyle(SpanStyle(color = if (entry.level == LogLevel.ERROR) errorColor else messageColor)) {
            append(entry.message)
        }
    }
}
