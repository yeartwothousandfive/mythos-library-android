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

    @Test
    fun encodesAndRoundTripsPdfCbzAndTxtPositions() {
        assertEquals(14, ReaderHelpers.parsePdfStartPage(ReaderHelpers.encodePdfPosition(14)))
        assertEquals(9, ReaderHelpers.parseCbzStartIndex(ReaderHelpers.encodeCbzPosition(9, 0.45)))
        assertEquals(18, ReaderHelpers.parseTxtStartParagraph(ReaderHelpers.encodeTxtPosition(18, 0.36), 50))
    }

    @Test
    fun naturalOrderComparatorHandlesLeadingZerosAndLargeNumbers() {
        val raw = listOf("p010.png", "p2.png", "p001.png", "p100000000000000000000.png", "p20.png")
        val sorted = raw.sortedWith(ReaderHelpers.naturalOrderComparator)
        assertEquals(
            listOf("p001.png", "p2.png", "p010.png", "p20.png", "p100000000000000000000.png"),
            sorted,
        )
    }

    @Test
    fun paragraphSpacingScalesWithFontSizeAndExceedsLineLeading() {
        val small = ReaderHelpers.paragraphSpacingSp(13)
        val default = ReaderHelpers.paragraphSpacingSp(18)
        val large = ReaderHelpers.paragraphSpacingSp(30)
        assertTrue(small < default && default < large)
        // Must clearly exceed the inter-line leading (~0.55-0.65em) so paragraph breaks are visible.
        for (size in 13..30) {
            assertTrue(ReaderHelpers.paragraphSpacingSp(size) > size * 0.65f)
        }
    }

    @Test
    fun paragraphSpacingIsPositiveForDegenerateFontSize() {
        assertTrue(ReaderHelpers.paragraphSpacingSp(0) > 0f)
        assertTrue(ReaderHelpers.paragraphSpacingSp(-5) > 0f)
    }

    @Test
    fun pdfRenderDimensionsGuardInvalidBoundsAndCapExtremeAspectRatios() {
        assertEquals(null, ReaderHelpers.computePdfRenderDimensions(0, 800))
        assertEquals(null, ReaderHelpers.computePdfRenderDimensions(600, -1))

        val normal = ReaderHelpers.computePdfRenderDimensions(612, 792)!!
        assertEquals(1224, normal.first)
        assertEquals(1584, normal.second)

        val tallBanner = ReaderHelpers.computePdfRenderDimensions(10, 100_000)!!
        assertTrue(tallBanner.first >= 1)
        assertEquals(ReaderHelpers.MAX_PDF_RENDER_HEIGHT, tallBanner.second)
    }
}
