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
    fun redactorMasksBearerTokensPinsAndPresignedUrls() {
        val raw = """Authorization: Bearer mythos_m1_supersecret12345 {"pin":"123456","token":"abc_xyz"} https://r2.example.com/file.epub?X-Amz-Signature=deadbeef&X-Amz-Credential=key123&safe=1"""
        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("supersecret12345"))
        assertFalse(redacted.contains("123456"))
        assertFalse(redacted.contains("abc_xyz"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("key123"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("\"pin\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"token\":\"[REDACTED]\""))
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
}
