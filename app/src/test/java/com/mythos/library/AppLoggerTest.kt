package com.mythos.library

import com.mythos.library.core.logging.AppLogBuffer
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.logging.LogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AppLoggerTest {

    @Test
    fun redactorMasksBearerTokensPinsCookiesAndPresignedUrls() {
        val raw = """Authorization: Bearer mythos_m1_supersecret12345 {"pin":"123456","token":"abc_xyz","access_token":"tok_999"} Cookie: session=secret_cookie
https://r2.example.com/file.epub?X-Amz-Signature=deadbeef&X-Amz-Credential=key123&safe=1"""
        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("supersecret12345"))
        assertFalse(redacted.contains("123456"))
        assertFalse(redacted.contains("abc_xyz"))
        assertFalse(redacted.contains("tok_999"))
        assertFalse(redacted.contains("secret_cookie"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("key123"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("\"pin\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"access_token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("Cookie: [REDACTED]"))
        assertTrue(redacted.contains("X-Amz-Signature=[REDACTED]"))
        assertTrue(redacted.contains("safe=1"))
    }

    @Test
    fun formatHostOnlyStripsPathsAndQueryStrings() {
        assertEquals(
            "https://my-library.onrender.com",
            LogRedactor.formatHostOnly("https://my-library.onrender.com/api/v1/sync?token=abc"),
        )
        assertEquals("(not configured)", LogRedactor.formatHostOnly(""))
        assertEquals("(not configured)", LogRedactor.formatHostOnly(null))
    }

    @Test
    fun bufferCapsEntriesFormatsReportAndRestoresPersistedLines() {
        val buffer = AppLogBuffer(maxEntries = 3)
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")

        buffer.append(LogLevel.INFO, "App", "first", timestamp = t0)
        buffer.append(LogLevel.WARN, "HTTP", "second Bearer secret_tok", timestamp = t0.plusSeconds(1))
        buffer.append(LogLevel.ERROR, "Sync", "third", throwable = IllegalStateException("boom"), timestamp = t0.plusSeconds(2))
        buffer.append(LogLevel.DEBUG, "Reader", "fourth", timestamp = t0.plusSeconds(3))

        val entries = buffer.entries.value
        assertEquals(3, entries.size)
        assertEquals("second Bearer [REDACTED]", entries[0].message)
        assertEquals(LogLevel.ERROR, entries[1].level)
        assertTrue(entries[1].message.contains("IllegalStateException: boom"))
        assertEquals("fourth", entries[2].message)

        val formatted = AppLogBuffer.formatEntries(entries, header = "=== Header ===")
        assertTrue(formatted.startsWith("=== Header ===\n\n"))
        assertTrue(formatted.contains("[W] HTTP: second Bearer [REDACTED]"))
        assertTrue(formatted.contains("[D] Reader: fourth"))

        val reloaded = AppLogBuffer(maxEntries = 10)
        reloaded.loadPersistedLines(entries.flatMap { it.formatLine().lines() })
        assertEquals(3, reloaded.entries.value.size)
        assertEquals(LogLevel.ERROR, reloaded.entries.value[1].level)
        assertTrue(reloaded.entries.value[1].message.contains("IllegalStateException: boom"))

        reloaded.clear()
        assertTrue(reloaded.entries.value.isEmpty())
    }

    @Test
    fun capturesFullMultiCauseStackTracesWithoutEarlyTruncation() {
        val buffer = AppLogBuffer(maxEntries = 10)
        val rootCause = IllegalArgumentException("root failure detail")
        val wrapped = IllegalStateException("outer failure", rootCause)

        val entry = buffer.append(LogLevel.ERROR, "Sync", "Sync failed", throwable = wrapped)
        val lines = entry.message.lines()
        assertTrue("Expected full stack trace (>14 lines), got ${lines.size}", lines.size > 14)
        assertTrue(entry.message.contains("Caused by: java.lang.IllegalArgumentException: root failure detail"))
        assertFalse(entry.message.contains("more lines)"))
    }

    @Test
    fun loadPersistedLinesPreservesEarlyStartupEntriesWithoutOverwriting() {
        val buffer = AppLogBuffer(maxEntries = 5)
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")
        buffer.append(LogLevel.INFO, "App", "startup entry", timestamp = t0)
        buffer.loadPersistedLines(
            listOf(
                "2026-12-19 23:59:58.000 [I] Sync: previous run 1",
                "2026-12-19 23:59:59.000 [W] HTTP: previous run 2",
            ),
        )
        val entries = buffer.entries.value
        assertEquals(3, entries.size)
        assertEquals("previous run 1", entries[0].message)
        assertEquals("previous run 2", entries[1].message)
        assertEquals("startup entry", entries[2].message)
    }

    @Test
    fun redactsOffFormatSecretsJwtGenericHeadersAndMinimizesFilenames() {
        val jwt =
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9." +
                "eyJzdWIiOiIxMjM0NTY3ODkwIn0." +
                "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val raw =
            """
            Authorization: Basic dXNlcjpwYXNz
            Authorization: opaque!secret#val
            X-Api-Key: secret_api_key_42
            X-Custom-Token: custom_tok_99
            jwt=$jwt
            {"csrf_token":"csrf_abc","pin":987654}
            https://example.com/cb?id_token=idt_123&session_token=ses_456&safe=ok
            """.trimIndent()

        val redacted = LogRedactor.redact(raw)
        val secrets =
            listOf(
                "dXNlcjpwYXNz",
                "opaque!secret#val",
                "secret_api_key_42",
                "custom_tok_99",
                jwt,
                "csrf_abc",
                "987654",
                "idt_123",
                "ses_456",
            )
        secrets.forEach { secret ->
            assertFalse("Secret leaked: $secret in $redacted", redacted.contains(secret))
        }
        assertTrue(redacted.contains("[REDACTED_JWT]"))
        assertTrue(redacted.contains("safe=ok"))

        val descriptor = LogRedactor.formatFileDescriptor("My Private Diary (2026).epub", 4096L)
        assertEquals(".epub (4096 bytes)", descriptor)
        assertFalse(descriptor.contains("Diary"))
    }

    @Test
    fun rotatesOversizedLogFileAndPrunesExpiredLogsAndExports() {
        val dir =
            java.nio.file.Files
                .createTempDirectory("mythos-log-retention")
                .toFile()
        try {
            val active = java.io.File(dir, com.mythos.library.core.logging.AppLogger.ACTIVE_LOG_FILENAME)
            val rotated = java.io.File(dir, com.mythos.library.core.logging.AppLogger.ROTATED_LOG_FILENAME)
            active.writeText("x".repeat(200))

            assertTrue(
                com.mythos.library.core.logging.AppLogger
                    .rotateLogFileIfNeeded(active, rotated, maxBytes = 100L),
            )
            assertTrue(rotated.exists())
            assertEquals(200L, rotated.length())

            val now = 1_800_000_000_000L
            val staleExport =
                java.io.File(dir, "mythos-logs-20260101-000000.log").apply {
                    writeText("old export")
                    setLastModified(now - com.mythos.library.core.logging.AppLogger.MAX_EXPORT_AGE_MS - 1_000L)
                }
            val freshLog =
                java.io.File(dir, "mythos-app.log").apply {
                    writeText("recent")
                    setLastModified(now - 60_000L)
                }
            rotated.setLastModified(now - com.mythos.library.core.logging.AppLogger.MAX_LOG_AGE_MS - 1_000L)

            com.mythos.library.core.logging.AppLogger
                .pruneExpiredLogs(dir, nowMs = now)
            assertFalse("Expired export should be pruned", staleExport.exists())
            assertFalse("Expired rotated log should be pruned", rotated.exists())
            assertTrue("Fresh active log should be kept", freshLog.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
