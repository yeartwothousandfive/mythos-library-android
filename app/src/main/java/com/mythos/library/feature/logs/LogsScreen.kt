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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.WrapText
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import com.mythos.library.core.ui.components.ConfirmActionDialog
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.tabularFigures
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LogsViewModel
    @Inject
    constructor(
        private val appLogger: AppLogger,
    ) : ViewModel() {
        val entries: StateFlow<List<LogEntry>> = appLogger.entries

        fun diagnosticHeader(
            serverUrl: String,
            levelFilter: LogLevel?,
            shownEntries: Int,
            totalEntries: Int,
        ): String =
            appLogger.buildDiagnosticHeader(
                serverUrl = serverUrl,
                levelFilter = levelFilter,
                shownEntries = shownEntries,
                totalEntries = totalEntries,
            )

        fun formatReport(
            levelFilter: LogLevel?,
            serverUrl: String,
        ): String = appLogger.formatReport(levelFilter = levelFilter, serverUrl = serverUrl)

        fun suggestedExportFilename(): String = appLogger.suggestedExportFilename()

        fun prepareShareIntent(
            levelFilter: LogLevel?,
            serverUrl: String,
        ): Result<Intent> =
            runCatching {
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

    val selectedLevel =
        selectedLevelName?.let { name ->
            LogLevel.entries.firstOrNull { it.name == name }
        }
    val filteredEntries =
        remember(allEntries, selectedLevel) {
            if (selectedLevel == null) {
                allEntries
            } else {
                allEntries.filter { it.level == selectedLevel }
            }
        }
    val diagnosticHeader =
        remember(serverUrl, selectedLevel, filteredEntries.size, allEntries.size) {
            viewModel.diagnosticHeader(
                serverUrl = serverUrl,
                levelFilter = selectedLevel,
                shownEntries = filteredEntries.size,
                totalEntries = allEntries.size,
            )
        }

    val levelCounts = remember(allEntries) { allEntries.groupingBy { it.level }.eachCount() }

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
        scope.launch {
            val report =
                withContext(Dispatchers.Default) {
                    viewModel.formatReport(selectedLevel, serverUrl)
                }
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Mythos Library Logs", report))
            justCopied = true
            Toast.makeText(context, "Copied logs to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    val saveLogLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { uri: Uri? ->
            if (uri != null) {
                scope.launch {
                    val result =
                        withContext(Dispatchers.IO) {
                            val report = viewModel.formatReport(selectedLevel, serverUrl)
                            runCatching {
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(report.toByteArray(Charsets.UTF_8))
                                } ?: error("Unable to open output file")
                            }
                        }
                    result
                        .onSuccess {
                            Toast.makeText(context, "Logs saved", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast
                                .makeText(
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
            val result =
                withContext(Dispatchers.IO) {
                    viewModel.prepareShareIntent(selectedLevel, serverUrl)
                }
            result
                .onSuccess { intent ->
                    runCatching { context.startActivity(intent) }.onFailure {
                        Toast.makeText(context, "No app available to share logs", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    Toast
                        .makeText(
                            context,
                            "Share failed: ${err.localizedMessage ?: "Error"}",
                            Toast.LENGTH_LONG,
                        ).show()
                }
        }
    }

    if (showClearDialog) {
        ConfirmActionDialog(
            title = "Clear App Logs?",
            message = "This removes all saved diagnostic log entries from this device.",
            confirmLabel = "Clear",
            isDestructive = true,
            onConfirm = {
                viewModel.clearLogs()
                showClearDialog = false
                Toast.makeText(context, "Logs cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showClearDialog = false },
        )
    }

    val colorScheme = MaterialTheme.colorScheme
    val annotatedLogs =
        remember(diagnosticHeader, filteredEntries, colorScheme) {
            buildLogAnnotatedString(
                header = diagnosticHeader,
                entries = filteredEntries,
                headerColor = colorScheme.onSurfaceVariant,
                timestampColor = colorScheme.onSurfaceVariant,
                errorColor = colorScheme.error,
                warnColor = colorScheme.tertiary,
                infoColor = colorScheme.primary,
                debugColor = colorScheme.onSurfaceVariant,
                messageColor = colorScheme.onSurface,
            )
        }

    Scaffold(
        containerColor = colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = colorScheme.surface,
                            titleContentColor = colorScheme.onSurface,
                        ),
                    title = {
                        Text(
                            text = "Diagnostic Logs",
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (allEntries.isNotEmpty()) {
                                    showClearDialog = true
                                }
                            },
                            enabled = allEntries.isNotEmpty(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Clear logs",
                                tint =
                                    if (allEntries.isNotEmpty()) {
                                        colorScheme.error
                                    } else {
                                        colorScheme.onSurface.copy(alpha = 0.38f)
                                    },
                            )
                        }
                    },
                )
                HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.55f))
            }
        },
    ) { padding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = MythosLayout.contentMaxWidth)
                        .fillMaxSize()
                        .padding(horizontal = MythosSpacing.md, vertical = MythosSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedLevel == null,
                            onClick = { selectedLevelName = null },
                            label = {
                                Text(
                                    text = "All (${allEntries.size})",
                                    style = MaterialTheme.typography.labelLarge.tabularFigures(),
                                )
                            },
                        )
                    }
                    for (level in listOf(LogLevel.ERROR, LogLevel.WARN, LogLevel.INFO, LogLevel.DEBUG)) {
                        item(key = level.name) {
                            val count = levelCounts[level] ?: 0
                            FilterChip(
                                selected = selectedLevel == level,
                                onClick = { selectedLevelName = level.name },
                                label = {
                                    Text(
                                        text = "${level.displayLabel} ($count)",
                                        style = MaterialTheme.typography.labelLarge.tabularFigures(),
                                    )
                                },
                            )
                        }
                    }
                    item {
                        FilterChip(
                            selected = wrapLines,
                            onClick = { wrapLines = !wrapLines },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.WrapText,
                                    contentDescription = null,
                                    modifier = Modifier.size(MythosIconSize.xs),
                                )
                            },
                            label = { Text("Wrap") },
                        )
                    }
                }

                // Monospace selectable console card
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    shape = RoundedCornerShape(MythosRadius.md),
                    color = colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.8f)),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .background(colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = MythosSpacing.md, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "mythos-app.log",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onSurface,
                            )
                            val entryUnit = if (filteredEntries.size == 1) "entry" else "entries"
                            Text(
                                text = "${filteredEntries.size} $entryUnit",
                                style = MaterialTheme.typography.labelSmall.tabularFigures(),
                                fontFamily = FontFamily.Monospace,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }

                        HorizontalDivider(color = colorScheme.outlineVariant)

                        val bodyModifier =
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(verticalScrollState)
                                .let { mod ->
                                    if (wrapLines) mod else mod.horizontalScroll(horizontalScrollState)
                                }.padding(MythosSpacing.sm)

                        Box(modifier = bodyModifier) {
                            SelectionContainer {
                                Text(
                                    text = annotatedLogs,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 19.sp,
                                    softWrap = wrapLines,
                                )
                            }
                        }
                    }
                }

                // Single clear bottom action bar: Copy (primary), Save .log (secondary), Share (tertiary)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = MythosSpacing.xxs),
                    horizontalArrangement = Arrangement.spacedBy(MythosSpacing.xs),
                ) {
                    Button(
                        onClick = ::copyLogsToClipboard,
                        shape = RoundedCornerShape(MythosRadius.sm),
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(48.dp),
                    ) {
                        Icon(
                            imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(MythosIconSize.sm),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (justCopied) "Copied" else "Copy",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    FilledTonalButton(
                        onClick = { saveLogLauncher.launch(viewModel.suggestedExportFilename()) },
                        shape = RoundedCornerShape(MythosRadius.sm),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(MythosIconSize.sm),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save .log")
                    }
                    OutlinedButton(
                        onClick = ::shareLogs,
                        shape = RoundedCornerShape(MythosRadius.sm),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(MythosIconSize.sm),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share")
                    }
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
): AnnotatedString =
    buildAnnotatedString {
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
            val levelColor =
                when (entry.level) {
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
