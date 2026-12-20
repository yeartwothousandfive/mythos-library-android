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
}
