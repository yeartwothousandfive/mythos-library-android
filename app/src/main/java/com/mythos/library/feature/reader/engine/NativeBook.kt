package com.mythos.library.feature.reader.engine

import java.io.Closeable
import java.io.File
import java.io.FileInputStream

/** A parsed book plus the parser/file handle that serves its embedded resources. */
class NativeBook(
    val content: BookContent,
    private val resourceOwner: Closeable,
) : Closeable {
    override fun close() {
        try { resourceOwner.close() } catch (_: Throwable) {}
    }
}

object NativeBookLoader {
    fun open(file: File): NativeBook {
        val header = ByteArray(68)
        val read = FileInputStream(file).use { it.read(header) }
        val zipMagic = read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        if (zipMagic) {
            val parser = EpubParser.open(file)
            return try {
                NativeBook(parser.read(), parser)
            } catch (error: Throwable) {
                try { parser.close() } catch (_: Throwable) {}
                throw error
            }
        }

        val mobiMagic = if (read >= 68) String(header, 60, 8, Charsets.US_ASCII) else ""
        val lowerName = file.name.lowercase()
        val looksLikeMobi = mobiMagic == "BOOKMOBI" || mobiMagic == "TEXtREAd" ||
            lowerName.endsWith(".mobi") || lowerName.endsWith(".azw") || lowerName.endsWith(".azw3")
        if (looksLikeMobi) {
            val parser = MobiParser.open(file)
            return try {
                NativeBook(parser.read(), parser)
            } catch (error: Throwable) {
                try { parser.close() } catch (_: Throwable) {}
                throw error
            }
        }

        // Last-resort: try EPUB (zip may not have PK magic if malformed/offset) then MOBI.
        val epubAttempt = runCatching {
            val parser = EpubParser.open(file)
            try {
                NativeBook(parser.read(), parser)
            } catch (error: Throwable) {
                try { parser.close() } catch (_: Throwable) {}
                throw error
            }
        }.getOrNull()
        if (epubAttempt != null) return epubAttempt

        val parser = MobiParser.open(file)
        return try {
            NativeBook(parser.read(), parser)
        } catch (error: Throwable) {
            try { parser.close() } catch (_: Throwable) {}
            throw error
        }
    }
}
