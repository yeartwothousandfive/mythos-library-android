package com.mythos.library.core.transfer

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * Represents a single external file delivered to the app via Android "Open With" (`ACTION_VIEW`),
 * the Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`), or the in-app document picker.
 */
data class IncomingUploadRequest(
    val uri: Uri,
    val mimeType: String? = null,
)

/**
 * Validated upload filename metadata ready to be staged into local app cache.
 */
data class ResolvedUploadFile(
    val displayFilename: String,
    val uploadFilename: String,
    val uploadExtension: String,
)

/**
 * Pure-Kotlin filename and MIME-type resolver for incoming ebook uploads.
 *
 * Handles opaque `content://` display names (such as Gmail or Drive attachments that omit a file
 * extension), strips unsafe path segments, and normalizes Kindle `.azw`/`.azw3` containers to
 * `.mobi` for server compatibility.
 */
object UploadFormatResolver {
    val SUPPORTED_UPLOAD_FORMATS: Set<String> =
        setOf(
            "epub",
            "pdf",
            "cbz",
            "cbr",
            "mobi",
            "azw",
            "azw3",
            "txt",
        )

    private val MIME_TO_EXTENSION: Map<String, String> =
        mapOf(
            "application/epub+zip" to "epub",
            "application/epub" to "epub",
            "application/pdf" to "pdf",
            "application/vnd.comicbook+zip" to "cbz",
            "application/x-cbz" to "cbz",
            "application/vnd.comicbook-rar" to "cbr",
            "application/x-cbr" to "cbr",
            "application/x-mobipocket-ebook" to "mobi",
            "application/vnd.amazon.ebook" to "mobi",
            "application/x-mobi8-ebook" to "mobi",
            "application/vnd.amazon.mobi8-ebook" to "mobi",
            "application/mobi" to "mobi",
            "text/plain" to "txt",
        )

    private const val ALLOWED_FORMATS_LABEL = "EPUB, PDF, CBZ, CBR, MOBI, AZW3, TXT"

    fun extensionForMimeType(mimeType: String?): String? {
        val normalized =
            mimeType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        return MIME_TO_EXTENSION[normalized]
    }

    fun sanitizeDisplayName(rawName: String?): String? {
        val leaf =
            rawName
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.trim()
                ?: return null
        if (leaf.isEmpty() || leaf == "." || leaf == "..") return null
        return leaf
    }

    fun isSelfFileProviderAuthority(
        authority: String?,
        packageName: String,
    ): Boolean {
        if (authority.isNullOrBlank() || packageName.isBlank()) return false
        return authority == "$packageName.fileprovider" ||
            authority == packageName ||
            authority.startsWith("$packageName.")
    }

    fun isAllowedContentUri(
        uri: Uri,
        packageName: String,
    ): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        if (isSelfFileProviderAuthority(uri.authority, packageName)) return false
        return true
    }

    fun resolve(
        rawDisplayName: String?,
        mimeType: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<ResolvedUploadFile> {
        val cleanName = sanitizeDisplayName(rawDisplayName)
        val rawExt =
            cleanName
                ?.takeIf { it.contains('.') }
                ?.substringAfterLast('.', "")
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }

        val resolvedExt: String
        val displayFilename: String

        if (rawExt != null && rawExt in SUPPORTED_UPLOAD_FORMATS) {
            resolvedExt = rawExt
            displayFilename = cleanName
        } else {
            val mimeExt = extensionForMimeType(mimeType)
            if (mimeExt == null) {
                val msg =
                    if (rawExt != null) {
                        "Unsupported format '.$rawExt'. Allowed: $ALLOWED_FORMATS_LABEL."
                    } else {
                        "Unsupported file format. Allowed: $ALLOWED_FORMATS_LABEL."
                    }
                return Result.failure(IllegalArgumentException(msg))
            }
            resolvedExt = mimeExt
            displayFilename =
                if (cleanName != null) {
                    "$cleanName.$mimeExt"
                } else {
                    "book_$nowMs.$mimeExt"
                }
        }

        // AZW/AZW3 are Kindle MOBI-family containers. The server accepts them as `mobi`
        // (validated by BOOKMOBI/TEXtREAd magic) and the native reader detects KF8 by content.
        val uploadFilename =
            if (resolvedExt == "azw" || resolvedExt == "azw3") {
                val base = displayFilename.substringBeforeLast('.').ifBlank { "book_$nowMs" }
                "$base.mobi"
            } else {
                displayFilename
            }
        val uploadExt = uploadFilename.substringAfterLast('.', resolvedExt).lowercase()

        return Result.success(
            ResolvedUploadFile(
                displayFilename = displayFilename,
                uploadFilename = uploadFilename,
                uploadExtension = uploadExt,
            ),
        )
    }
}

/**
 * Extracts incoming file upload requests from `ACTION_VIEW`, `ACTION_SEND`, and
 * `ACTION_SEND_MULTIPLE` intents while enforcing `content://` scheme, read-URI grants,
 * self-provider exclusion, and a bounded URI count.
 */
object IncomingUploadIntentParser {
    const val MAX_INCOMING_URIS = 10

    fun extract(
        intent: Intent?,
        packageName: String,
    ): List<IncomingUploadRequest> {
        if (intent == null) return emptyList()
        if ((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return emptyList()

        val uris: List<Uri> =
            when (intent.action) {
                Intent.ACTION_VIEW -> {
                    listOfNotNull(intent.data).ifEmpty { extractClipDataUris(intent) }
                }
                Intent.ACTION_SEND -> {
                    val extraUri =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_STREAM)
                        }
                    listOfNotNull(extraUri).ifEmpty { extractClipDataUris(intent) }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val extraUris =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                        }
                    extraUris.orEmpty().ifEmpty { extractClipDataUris(intent) }
                }
                else -> emptyList()
            }

        val mimeType = intent.type?.takeIf { it.isNotBlank() }
        return uris
            .filter { uri -> UploadFormatResolver.isAllowedContentUri(uri, packageName) }
            .distinct()
            .take(MAX_INCOMING_URIS)
            .map { uri -> IncomingUploadRequest(uri = uri, mimeType = mimeType) }
    }

    private fun extractClipDataUris(intent: Intent): List<Uri> {
        val clipData = intent.clipData ?: return emptyList()
        val count = minOf(clipData.itemCount, MAX_INCOMING_URIS * 2)
        val result = ArrayList<Uri>(count)
        for (i in 0 until count) {
            clipData.getItemAt(i)?.uri?.let(result::add)
        }
        return result
    }
}
