package com.mythos.library.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadIntegrityTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun acceptsMatchingChecksum() {
        assertNull(DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = EXPECTED, actualSha = EXPECTED))
        assertNull(
            "Expected checksum comparison is case-insensitive",
            DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = EXPECTED.uppercase(), actualSha = EXPECTED),
        )
    }

    @Test
    fun rejectsChecksumMismatch() {
        val message = DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = EXPECTED, actualSha = OTHER)

        assertTrue(message != null && message.contains("SHA-256 integrity"))
        assertTrue(message!!.contains(EXPECTED.take(12)))
        assertTrue(message.contains(OTHER.take(12)))
    }

    @Test
    fun acceptsWhenServerDidNotProvideAFullChecksum() {
        assertNull(DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = null, actualSha = OTHER))
        assertNull(DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = "", actualSha = OTHER))
        assertNull(DownloadIntegrity.verify(bytesRead = 1_024, expectedSha = "abc123", actualSha = OTHER))
    }

    @Test
    fun rejectsEmptyDownloadEvenWhenChecksumMatches() {
        assertEquals(
            "Downloaded file was empty",
            DownloadIntegrity.verify(bytesRead = 0, expectedSha = EXPECTED, actualSha = EXPECTED),
        )
    }

    @Test
    fun truncatedDownloadIsRejectedWhenAChecksumIsKnown() {
        assertTrue(DownloadIntegrity.verify(bytesRead = 512, expectedSha = EXPECTED, actualSha = OTHER) != null)
    }

    @Test
    fun truncatedDownloadIsCurrentlyAcceptedWithoutAChecksum() {
        // Characterization: byte length is not compared to the declared size, so only the
        // checksum catches truncation. Kept as-is until the transfer hardening phase.
        assertNull(DownloadIntegrity.verify(bytesRead = 512, expectedSha = null, actualSha = OTHER))
    }

    @Test
    fun movesPartFileIntoPlaceReplacingAnExistingTarget() {
        val dir = temp.newFolder()
        val part = File(dir, "book.epub.part").apply { writeText("new content") }
        val target = File(dir, "book.epub").apply { writeText("old content") }

        DownloadIntegrity.moveIntoPlace(part, target)

        assertEquals("new content", target.readText())
        assertTrue(!part.exists())
    }

    @Test
    fun movesPartFileWhenTargetDoesNotExistYet() {
        val dir = temp.newFolder()
        val part = File(dir, "book.epub.part").apply { writeText("content") }
        val target = File(dir, "book.epub")

        DownloadIntegrity.moveIntoPlace(part, target)

        assertEquals("content", target.readText())
    }

    @Test
    fun failsWhenPartFileIsMissing() {
        val dir = temp.newFolder()

        assertThrows(IllegalStateException::class.java) {
            DownloadIntegrity.moveIntoPlace(File(dir, "missing.part"), File(dir, "book.epub"))
        }
    }

    @Test
    fun retryPolicyRetriesTransientErrorsUpToCapAndRejectsClientErrors() {
        assertTrue(TransferRetryPolicy.isRetryable(java.io.IOException("reset"), runAttemptCount = 0))
        assertTrue(TransferRetryPolicy.isRetryable(TransferHttpException(503, "unavailable"), runAttemptCount = 0))
        assertTrue(TransferRetryPolicy.isRetryable(TransferHttpException(429, "rate limited"), runAttemptCount = 0))
        assertTrue(!TransferRetryPolicy.isRetryable(TransferHttpException(404, "not found"), runAttemptCount = 0))
        assertTrue(!TransferRetryPolicy.isRetryable(TransferHttpException(422, "invalid"), runAttemptCount = 0))
        assertTrue(!TransferRetryPolicy.isRetryable(IllegalStateException("bad sha"), runAttemptCount = 0))
        assertTrue(
            !TransferRetryPolicy.isRetryable(
                java.io.IOException("still down"),
                runAttemptCount = TransferRetryPolicy.MAX_RETRY_ATTEMPTS,
            ),
        )
    }

    private companion object {
        const val EXPECTED = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val OTHER = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
    }
}
