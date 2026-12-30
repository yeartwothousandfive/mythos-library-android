package com.mythos.library.core.transfer

import java.io.File
import java.io.IOException

internal class TransferHttpException(
    val httpCode: Int,
    message: String,
) : Exception(message)

internal object TransferRetryPolicy {
    const val MAX_RETRY_ATTEMPTS = 5

    fun isRetryable(
        err: Throwable,
        runAttemptCount: Int,
        maxRetries: Int = MAX_RETRY_ATTEMPTS,
    ): Boolean {
        if (runAttemptCount >= maxRetries) return false
        return when (err) {
            is TransferHttpException -> err.httpCode == 408 || err.httpCode == 429 || err.httpCode >= 500
            is IOException -> true
            else -> false
        }
    }
}

/**
 * Pure helpers for the final steps of a download: integrity verification and moving the
 * staged `.part` file into place. Extracted from [DownloadBookWorker] so the failure paths
 * (checksum mismatch, missing/truncated file, overwrite on rename) are unit-testable.
 */
internal object DownloadIntegrity {

    /**
     * Returns a user-facing failure message when the download must be rejected, or null.
     *
     * Only an empty body and a full 64-char SHA-256 mismatch are rejected today: a blank or
     * abbreviated expected checksum means the server did not provide one, so the file is
     * accepted on its byte count alone.
     */
    fun verify(bytesRead: Long, expectedSha: String?, actualSha: String): String? {
        if (bytesRead <= 0L) return "Downloaded file was empty"
        val expected = expectedSha.orEmpty().lowercase()
        if (expected.length != 64 || expected == actualSha.lowercase()) return null
        return "Downloaded file failed SHA-256 integrity verification " +
            "(expected=${expected.take(12)}…, actual=${actualSha.take(12)}…)"
    }

    /**
     * Atomically (single rename on the same filesystem) replaces [targetFile] with [partFile].
     *
     * @throws IllegalStateException when the staged file cannot be moved (missing, cross-device)
     */
    fun moveIntoPlace(partFile: File, targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            throw IllegalStateException("Unable to finalize downloaded file")
        }
    }
}
