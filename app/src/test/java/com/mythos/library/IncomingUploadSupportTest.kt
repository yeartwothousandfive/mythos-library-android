package com.mythos.library

import com.mythos.library.core.transfer.UploadFormatResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingUploadSupportTest {

    @Test
    fun resolvesStandardAndMultiDotEbookFilenamesDirectly() {
        val epub = UploadFormatResolver.resolve(
            rawDisplayName = "\$accidental...31521.epub",
            mimeType = "application/epub+zip",
        ).getOrThrow()
        assertEquals("\$accidental...31521.epub", epub.displayFilename)
        assertEquals("\$accidental...31521.epub", epub.uploadFilename)
        assertEquals("epub", epub.uploadExtension)

        val mobi = UploadFormatResolver.resolve(
            rawDisplayName = "Dune.MESSIAH.MOBI",
            mimeType = "application/octet-stream",
        ).getOrThrow()
        assertEquals("Dune.MESSIAH.MOBI", mobi.uploadFilename)
        assertEquals("mobi", mobi.uploadExtension)
    }

    @Test
    fun normalizesKindleAzwAndAzw3ToMobiForServerCompatibility() {
        val azw3 = UploadFormatResolver.resolve(
            rawDisplayName = "Foundation.azw3",
            mimeType = "application/octet-stream",
        ).getOrThrow()
        assertEquals("Foundation.azw3", azw3.displayFilename)
        assertEquals("Foundation.mobi", azw3.uploadFilename)
        assertEquals("mobi", azw3.uploadExtension)

        val dotOnly = UploadFormatResolver.resolve(
            rawDisplayName = ".azw",
            mimeType = null,
            nowMs = 12345L,
        ).getOrThrow()
        assertEquals("book_12345.mobi", dotOnly.uploadFilename)
        assertEquals("mobi", dotOnly.uploadExtension)
    }

    @Test
    fun infersExtensionFromMimeTypeWhenContentProviderOmitsExtension() {
        val gmailEpub = UploadFormatResolver.resolve(
            rawDisplayName = "attachment_1",
            mimeType = "application/epub+zip",
        ).getOrThrow()
        assertEquals("attachment_1.epub", gmailEpub.uploadFilename)
        assertEquals("epub", gmailEpub.uploadExtension)

        val gmailMobi = UploadFormatResolver.resolve(
            rawDisplayName = null,
            mimeType = "application/x-mobipocket-ebook",
            nowMs = 999L,
        ).getOrThrow()
        assertEquals("book_999.mobi", gmailMobi.uploadFilename)
        assertEquals("mobi", gmailMobi.uploadExtension)

        val txtWithCharset = UploadFormatResolver.resolve(
            rawDisplayName = "notes",
            mimeType = "text/plain; charset=utf-8",
        ).getOrThrow()
        assertEquals("notes.txt", txtWithCharset.uploadFilename)
        assertEquals("txt", txtWithCharset.uploadExtension)
    }

    @Test
    fun mapsAllSupportedMimeTypeVariantsAccurately() {
        assertEquals("epub", UploadFormatResolver.extensionForMimeType("application/epub+zip"))
        assertEquals("epub", UploadFormatResolver.extensionForMimeType("application/epub"))
        assertEquals("pdf", UploadFormatResolver.extensionForMimeType("application/pdf"))
        assertEquals("cbz", UploadFormatResolver.extensionForMimeType("application/vnd.comicbook+zip"))
        assertEquals("cbz", UploadFormatResolver.extensionForMimeType("application/x-cbz"))
        assertEquals("cbr", UploadFormatResolver.extensionForMimeType("application/vnd.comicbook-rar"))
        assertEquals("cbr", UploadFormatResolver.extensionForMimeType("application/x-cbr"))
        assertEquals("mobi", UploadFormatResolver.extensionForMimeType("application/x-mobipocket-ebook"))
        assertEquals("mobi", UploadFormatResolver.extensionForMimeType("application/vnd.amazon.ebook"))
        assertEquals("mobi", UploadFormatResolver.extensionForMimeType("application/x-mobi8-ebook"))
        assertEquals("mobi", UploadFormatResolver.extensionForMimeType("application/vnd.amazon.mobi8-ebook"))
        assertEquals("mobi", UploadFormatResolver.extensionForMimeType("application/mobi"))
        assertEquals("txt", UploadFormatResolver.extensionForMimeType("text/plain"))
        assertNull(UploadFormatResolver.extensionForMimeType("application/octet-stream"))
        assertNull(UploadFormatResolver.extensionForMimeType("*/*"))
        assertNull(UploadFormatResolver.extensionForMimeType(null))
    }

    @Test
    fun sanitizesPathSeparatorsAndRejectsUnsupportedFormats() {
        val sanitized = UploadFormatResolver.resolve(
            rawDisplayName = "../../Downloads/book.pdf",
            mimeType = null,
        ).getOrThrow()
        assertEquals("book.pdf", sanitized.uploadFilename)

        val winPath = UploadFormatResolver.resolve(
            rawDisplayName = "C:\\Books\\comic.cbz",
            mimeType = null,
        ).getOrThrow()
        assertEquals("comic.cbz", winPath.uploadFilename)

        val badExt = UploadFormatResolver.resolve(
            rawDisplayName = "archive.zip",
            mimeType = "application/octet-stream",
        )
        assertTrue(badExt.isFailure)
        assertTrue(badExt.exceptionOrNull()?.message.orEmpty().contains(".zip"))

        val noInfo = UploadFormatResolver.resolve(
            rawDisplayName = "..",
            mimeType = "image/png",
        )
        assertTrue(noInfo.isFailure)
    }

    @Test
    fun detectsSelfFileProviderAuthorityToPreventExternalOpenLoops() {
        assertTrue(
            UploadFormatResolver.isSelfFileProviderAuthority(
                authority = "com.mythos.library.fileprovider",
                packageName = "com.mythos.library",
            ),
        )
        assertTrue(
            UploadFormatResolver.isSelfFileProviderAuthority(
                authority = "com.mythos.library.debug.fileprovider",
                packageName = "com.mythos.library.debug",
            ),
        )
        assertFalse(
            UploadFormatResolver.isSelfFileProviderAuthority(
                authority = "com.google.android.gm.sapi",
                packageName = "com.mythos.library",
            ),
        )
        assertFalse(
            UploadFormatResolver.isSelfFileProviderAuthority(
                authority = null,
                packageName = "com.mythos.library",
            ),
        )
    }
}
