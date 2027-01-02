package com.mythos.library.core.logging

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.mythos.library.BuildConfig
import com.mythos.library.core.common.deviceDisplayName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class LogLevel(
    val shortLabel: String,
    val displayLabel: String,
) {
    DEBUG("D", "Debug"),
    INFO("I", "Info"),
    WARN("W", "Warn"),
    ERROR("E", "Error"),
    ;

    companion object {
        fun fromShortLabel(code: String): LogLevel = entries.firstOrNull { it.shortLabel == code } ?: INFO
    }
}

data class LogEntry(
    val id: Long,
    val timestampUtc: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
) {
    fun formatLine(): String = "$timestampUtc [${level.shortLabel}] $tag: $message"
}

object LogRedactor {
    private val BEARER_REGEX = Regex("(?i)(Bearer[ \\t]+)[^\\s\"',;\\]}]+")
    private val AUTHORIZATION_HEADER_REGEX =
        Regex(
            "(?i)(Authorization[ \\t]*:[ \\t]*)(?!Bearer[ \\t]+\\[REDACTED])" +
                "(?:[A-Za-z0-9._-]+[ \\t]+)?[^\\s\"',;\\]\\r\\n]+",
        )
    private val SECRET_HEADER_REGEX =
        Regex(
            "(?i)((?:Proxy-Authorization|X-[A-Za-z0-9-]*(?:Token|Key|Auth|Secret)[A-Za-z0-9-]*|" +
                "[A-Za-z0-9_-]*token[A-Za-z0-9_-]*)[ \\t]*:[ \\t]*)[^\\s\"',;\\]\\r\\n]+",
        )
    private val MYTHOS_TOKEN_REGEX = Regex("mythos_m\\d+_[A-Za-z0-9._-]+")
    private val JWT_REGEX = Regex("\\beyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\b")
    private val JSON_SECRET_REGEX =
        Regex(
            "(?i)(\"(?:pin|[^\"]*(?:token|secret|password|authorization|api_?key|" +
                "credential|cookie|private_key)[^\"]*)\"\\s*:\\s*\")[^\"]*(\")",
        )
    private val JSON_NUMERIC_SECRET_REGEX =
        Regex(
            "(?i)(\"(?:pin|[^\"]*(?:token|secret|password|authorization|api_?key)[^\"]*)\"\\s*:\\s*)(\\d+)",
        )
    private val QUERY_SECRET_REGEX =
        Regex(
            "(?i)([?&](?:X-Amz-[A-Za-z0-9-]+|[A-Za-z0-9_.-]*(?:token|secret|signature|" +
                "credential|password|api_?key)[A-Za-z0-9_.-]*|auth|key|pin)=)[^&\\s]+",
        )
    private val KV_TOKEN_REGEX =
        Regex("(?i)((?:^|[\\s,;(\\[{])(?!tokenId\\b)[A-Za-z0-9_.-]*token[A-Za-z0-9_.-]*=)[^\\s&;,\\]})'\"]+")
    private val COOKIE_HEADER_REGEX =
        Regex("(?i)((?:Set-)?Cookie\\s*:\\s*)[^\\r\\n]+")

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(BEARER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(AUTHORIZATION_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(SECRET_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(MYTHOS_TOKEN_REGEX, "[REDACTED_TOKEN]")
            .replace(JWT_REGEX, "[REDACTED_JWT]")
            .replace(JSON_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]${it.groupValues[2]}" }
            .replace(JSON_NUMERIC_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(QUERY_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(KV_TOKEN_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(COOKIE_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
    }

    fun sanitizeUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return rawUrl
        return redact(rawUrl)
    }

    fun extensionOnly(filenameOrExt: String?): String {
        val raw = filenameOrExt?.trim().orEmpty()
        if (raw.isEmpty()) return "(unknown)"
        val ext = if (raw.contains('.')) raw.substringAfterLast('.') else raw
        val clean = ext.lowercase().filter { it.isLetterOrDigit() }.take(12)
        return if (clean.isNotEmpty()) ".$clean" else "(unknown)"
    }

    fun formatFileDescriptor(
        filenameOrExt: String?,
        sizeBytes: Long,
    ): String {
        val ext = extensionOnly(filenameOrExt)
        return if (sizeBytes >= 0L) "$ext ($sizeBytes bytes)" else ext
    }

    fun formatHostOnly(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return "(not configured)"
        return runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return "(invalid)"
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return "(invalid)"
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        }.getOrElse { "(invalid)" }
    }
}

class AppLogBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val idCounter = AtomicLong(0L)
    private val deque = ArrayDeque<LogEntry>(maxEntries.coerceAtMost(600))
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun append(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        timestamp: Instant = Instant.now(),
    ): LogEntry {
        val cleanTag = tag.trim().ifBlank { "App" }
        val baseMessage = LogRedactor.redact(message.trim())
        val fullMessage =
            if (throwable != null) {
                val stack = formatThrowable(throwable)
                if (baseMessage.isBlank()) stack else "$baseMessage\n$stack"
            } else {
                baseMessage
            }

        val entry =
            LogEntry(
                id = idCounter.incrementAndGet(),
                timestampUtc = TIMESTAMP_FMT.format(timestamp),
                level = level,
                tag = cleanTag,
                message = fullMessage,
            )

        synchronized(lock) {
            if (deque.size >= maxEntries) {
                deque.removeFirst()
            }
            deque.addLast(entry)
            _entries.value = deque.toList()
        }
        return entry
    }

    fun loadPersistedLines(lines: List<String>) {
        if (lines.isEmpty()) return
        val parsed = mutableListOf<LogEntry>()
        for (rawLine in lines) {
            if (rawLine.isBlank()) continue
            val match = LINE_REGEX.matchEntire(rawLine)
            if (match != null) {
                parsed.add(
                    LogEntry(
                        id = idCounter.incrementAndGet(),
                        timestampUtc = match.groupValues[1],
                        level = LogLevel.fromShortLabel(match.groupValues[2]),
                        tag = match.groupValues[3],
                        message = LogRedactor.redact(match.groupValues[4]),
                    ),
                )
            } else if (parsed.isNotEmpty()) {
                val last = parsed.removeAt(parsed.lastIndex)
                parsed.add(last.copy(message = "${last.message}\n${LogRedactor.redact(rawLine)}"))
            }
        }

        val trimmed =
            if (parsed.size > maxEntries) {
                parsed.takeLast(maxEntries)
            } else {
                parsed
            }

        synchronized(lock) {
            val combined =
                if (deque.isEmpty()) {
                    trimmed
                } else {
                    (trimmed + deque).takeLast(maxEntries)
                }
            deque.clear()
            deque.addAll(combined)
            _entries.value = deque.toList()
        }
    }

        fun clear() {
            synchronized(lock) {
                deque.clear()
                _entries.value = emptyList()
            }
        }

        companion object {
            const val DEFAULT_MAX_ENTRIES = 1000
            private const val MAX_STACK_LINES = 250

            val TIMESTAMP_FMT: DateTimeFormatter =
                DateTimeFormatter
                    .ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                    .withZone(ZoneOffset.UTC)

            private val LINE_REGEX =
                Regex("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) \\[([DIWE])] ([^:]+): (.*)$")

            fun formatEntries(
                entries: List<LogEntry>,
                header: String? = null,
            ): String =
                buildString {
                    if (!header.isNullOrBlank()) {
                        append(header.trimEnd())
                        append("\n\n")
                    }
                    if (entries.isEmpty()) {
                        append("(no log entries)")
                    } else {
                        entries.forEachIndexed { index, entry ->
                            if (index > 0) append('\n')
                            append(entry.formatLine())
                        }
                    }
                }

            private fun formatThrowable(throwable: Throwable): String {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val lines = sw.toString().lines().filter { it.isNotBlank() }
                val truncated =
                    if (lines.size > MAX_STACK_LINES) {
                        lines.take(MAX_STACK_LINES) + "    ... (${lines.size - MAX_STACK_LINES} more lines)"
                    } else {
                        lines
                    }
                return LogRedactor.redact(truncated.joinToString("\n"))
            }
        }
    }

    @Singleton
    class AppLogger
        @Inject
        constructor(
            @ApplicationContext private val context: Context,
        ) {
            private val fileLock = Any()
            private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
            private val buffer = AppLogBuffer(maxEntries = AppLogBuffer.DEFAULT_MAX_ENTRIES)

            @Volatile
            private var crashHandlerInstalled = false

            val entries: StateFlow<List<LogEntry>> = buffer.entries

            init {
                ioScope.launch { loadPersistedLogs() }
            }

            fun d(
                tag: String,
                message: String,
            ) = log(LogLevel.DEBUG, tag, message, null)

            fun i(
                tag: String,
                message: String,
            ) = log(LogLevel.INFO, tag, message, null)

            fun w(
                tag: String,
                message: String,
                throwable: Throwable? = null,
            ) = log(LogLevel.WARN, tag, message, throwable)

            fun e(
                tag: String,
                message: String,
                throwable: Throwable? = null,
            ) = log(LogLevel.ERROR, tag, message, throwable)

            fun log(
                level: LogLevel,
                tag: String,
                message: String,
                throwable: Throwable? = null,
            ) {
                logInternal(level, tag, message, throwable, synchronousPersist = false)
            }

            private fun logInternal(
                level: LogLevel,
                tag: String,
                message: String,
                throwable: Throwable?,
                synchronousPersist: Boolean,
            ) {
                val entry = buffer.append(level, tag, message, throwable)
                if (synchronousPersist) {
                    persistEntry(entry)
                } else {
                    ioScope.launch { persistEntry(entry) }
                }
                if (BuildConfig.DEBUG || level == LogLevel.WARN || level == LogLevel.ERROR) {
                    runCatching {
                        val logTag = "Mythos/${entry.tag}".take(23)
                        when (level) {
                            LogLevel.DEBUG -> Log.d(logTag, entry.message)
                            LogLevel.INFO -> Log.i(logTag, entry.message)
                            LogLevel.WARN -> Log.w(logTag, entry.message)
                            LogLevel.ERROR -> Log.e(logTag, entry.message)
                        }
                    }
                }
            }

        fun clear() {
            buffer.clear()
            ioScope.launch {
                synchronized(fileLock) {
                    runCatching {
                        activeLogFile().delete()
                        rotatedLogFile().delete()
                        logsDir()
                            .listFiles { f -> f.name.startsWith("mythos-logs-") && f.name.endsWith(".log") }
                            ?.forEach { it.delete() }
                    }
                }
            }
        }

        fun buildDiagnosticHeader(
            serverUrl: String? = null,
            levelFilter: LogLevel? = null,
            shownEntries: Int? = null,
            totalEntries: Int? = null,
        ): String {
            val device = deviceDisplayName()
            val generatedUtc = AppLogBuffer.TIMESTAMP_FMT.format(Instant.now())
            val filterLabel = levelFilter?.displayLabel ?: "All"
            return buildString {
                appendLine("=== Mythos Library Diagnostics ===")
                appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}]")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Device: $device")
                appendLine("Server: ${LogRedactor.formatHostOnly(serverUrl)}")
                if (shownEntries != null && totalEntries != null) {
                    appendLine("Entries: $shownEntries/$totalEntries (filter=$filterLabel)")
                }
                append("Generated (UTC): $generatedUtc")
            }
        }

        fun formatReport(
            levelFilter: LogLevel? = null,
            serverUrl: String? = null,
        ): String {
            val current = entries.value
            val filtered =
                if (levelFilter == null) {
                    current
                } else {
                    current.filter { it.level == levelFilter }
                }
            return AppLogBuffer.formatEntries(
                entries = filtered,
                header =
                    buildDiagnosticHeader(
                        serverUrl = serverUrl,
                        levelFilter = levelFilter,
                        shownEntries = filtered.size,
                        totalEntries = current.size,
                    ),
            )
        }

        fun suggestedExportFilename(): String {
            val stamp = EXPORT_FILENAME_FMT.format(Instant.now())
            return "mythos-logs-$stamp.log"
        }

        fun writeExportFile(
            levelFilter: LogLevel? = null,
            serverUrl: String? = null,
        ): File {
            val dir = logsDir()
            // Clean up previous temporary export snapshots
            dir
                .listFiles { f -> f.name.startsWith("mythos-logs-") && f.name.endsWith(".log") }
                ?.forEach { runCatching { it.delete() } }

            val exportFile = File(dir, suggestedExportFilename())
            exportFile.writeText(formatReport(levelFilter = levelFilter, serverUrl = serverUrl))
            return exportFile
        }

        fun buildShareIntent(exportFile: File): Intent {
            val contentUri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    exportFile,
                )
            val sendIntent =
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, exportFile.name)
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    clipData = ClipData.newRawUri(exportFile.name, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            return Intent.createChooser(sendIntent, "Export Mythos Logs")
        }

        fun installCrashHandler() {
            if (crashHandlerInstalled) return
            crashHandlerInstalled = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    logInternal(
                        level = LogLevel.ERROR,
                        tag = "Crash",
                        message = "Uncaught exception on thread '${thread.name}'",
                        throwable = throwable,
                        synchronousPersist = true,
                    )
                }
                previous?.uncaughtException(thread, throwable)
            }
        }

        private fun logsDir(): File = File(context.filesDir, "logs").apply { mkdirs() }

        private fun activeLogFile(): File = File(logsDir(), ACTIVE_LOG_FILENAME)

        private fun rotatedLogFile(): File = File(logsDir(), ROTATED_LOG_FILENAME)

        private fun loadPersistedLogs() {
            synchronized(fileLock) {
                runCatching {
                    val dir = logsDir()
                    pruneExpiredLogs(dir)
                    val lines = mutableListOf<String>()
                    val rotated = rotatedLogFile()
                    if (rotated.exists() && rotated.length() > 0L) {
                        lines.addAll(rotated.readLines())
                    }
                    val active = activeLogFile()
                    if (active.exists() && active.length() > 0L) {
                        lines.addAll(active.readLines())
                    }
                    if (lines.isNotEmpty()) {
                        buffer.loadPersistedLines(lines)
                    }
                }
            }
        }

        private fun persistEntry(entry: LogEntry) {
            synchronized(fileLock) {
                runCatching {
                    val file = activeLogFile()
                    file.appendText("${entry.formatLine()}\n")
                    rotateLogFileIfNeeded(file, rotatedLogFile(), MAX_LOG_FILE_BYTES)
                }
            }
        }

        internal companion object {
            const val ACTIVE_LOG_FILENAME = "mythos-app.log"
            const val ROTATED_LOG_FILENAME = "mythos-app.log.1"
            const val MAX_LOG_FILE_BYTES = 512L * 1024L
            const val MAX_LOG_AGE_MS = 7L * 24L * 60L * 60L * 1000L
            const val MAX_EXPORT_AGE_MS = 24L * 60L * 60L * 1000L
            val EXPORT_FILENAME_FMT: DateTimeFormatter =
                DateTimeFormatter
                    .ofPattern("yyyyMMdd-HHmmss", Locale.US)
                    .withZone(ZoneOffset.UTC)

            internal fun pruneExpiredLogs(
                logsDir: File,
                nowMs: Long = System.currentTimeMillis(),
                maxLogAgeMs: Long = MAX_LOG_AGE_MS,
                maxExportAgeMs: Long = MAX_EXPORT_AGE_MS,
            ) {
                val files = logsDir.listFiles() ?: return
                for (file in files) {
                    if (!file.isFile) continue
                    val modified = file.lastModified()
                    if (modified <= 0L) continue
                    val ageMs = nowMs - modified
                    val isExport = file.name.startsWith("mythos-logs-") && file.name.endsWith(".log")
                    val limit = if (isExport) maxExportAgeMs else maxLogAgeMs
                    if (ageMs > limit) {
                        file.delete()
                    }
                }
            }

            internal fun rotateLogFileIfNeeded(
                activeFile: File,
                rotatedFile: File,
                maxBytes: Long = MAX_LOG_FILE_BYTES,
            ): Boolean {
                if (!activeFile.exists() || activeFile.length() <= maxBytes) return false
                if (rotatedFile.exists()) {
                    rotatedFile.delete()
                }
                if (!activeFile.renameTo(rotatedFile)) {
                    activeFile.copyTo(rotatedFile, overwrite = true)
                    activeFile.writeText("")
                }
                return true
            }
        }
    }
