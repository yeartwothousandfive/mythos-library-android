package com.mythos.library

import com.mythos.library.feature.reader.ReaderHelpers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderHelpersTest {

    @Test
    fun sortsComicPagesInNaturalNumericOrder() {
        val raw = listOf("ch1/page10.jpg", "ch1/page2.jpg", "ch1/page1.jpg", "ch1/page20.jpg")
        val sorted = raw.sortedWith(ReaderHelpers.naturalOrderComparator)
        assertEquals(
            listOf("ch1/page1.jpg", "ch1/page2.jpg", "ch1/page10.jpg", "ch1/page20.jpg"),
            sorted,
        )
    }

    @Test
    fun filtersMacOsMetadataAndNonImagesFromCbz() {
        assertTrue(ReaderHelpers.isComicImageEntry("pages/001.png"))
        assertTrue(ReaderHelpers.isComicImageEntry("002.WEBP"))
        assertFalse(ReaderHelpers.isComicImageEntry("__MACOSX/._001.png"))
        assertFalse(ReaderHelpers.isComicImageEntry("ComicInfo.xml"))
        assertFalse(ReaderHelpers.isComicImageEntry("pages/"))
    }

    @Test
    fun restoresPdfCbzAndTxtPositionsAccurately() {
        assertEquals(14, ReaderHelpers.parsePdfStartPage("""{"page":14,"zoom":1.2}"""))
        assertEquals(1, ReaderHelpers.parsePdfStartPage(null))
        assertEquals(7, ReaderHelpers.parseCbzStartIndex("""{"index":7,"fraction":0.35}"""))
        assertEquals(12, ReaderHelpers.parseTxtStartParagraph("""{"paraIndex":12,"fraction":0.4}""", 50))
        assertEquals(24, ReaderHelpers.parseTxtStartParagraph("""{"fraction":0.5}""", 49))
    }
}
