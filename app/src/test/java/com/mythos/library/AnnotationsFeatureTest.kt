package com.mythos.library

import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.annotations.NotebookTypeFilter
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookFormat
import com.mythos.library.feature.reader.engine.BookLocations
import com.mythos.library.feature.reader.engine.Chapter
import com.mythos.library.feature.reader.engine.HighlightAnchorEngine
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.engine.VisibleTextSlice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationsFeatureTest {

    private fun sampleEpubBook(): BookContent {
        val ch0Blocks = listOf(
            Block.Text(
                text = RichText("The shadow of the mountain fell across the valley."),
                path = intArrayOf(1, 0), // /4/2
            ),
            Block.Text(
                text = RichText("A distant star rose above the silent sea, and the shadow lingered."),
                path = intArrayOf(1, 1), // /4/4
            ),
            Block.Text(
                text = RichText("Finally the travelers reached the ancient harbor."),
                path = intArrayOf(1, 2), // /4/6
            ),
        )
        val ch1Blocks = listOf(
            Block.Text(
                text = RichText("Chapter Two begins in the library of glass."),
                path = intArrayOf(1, 0),
            ),
        )
        return BookContent(
            title = "Earthsea",
            format = BookFormat.EPUB,
            chapters = listOf(
                Chapter(0, "ch1.xhtml", ch0Blocks, "Chapter 1"),
                Chapter(1, "ch2.xhtml", ch1Blocks, "Chapter 2"),
            ),
            toc = emptyList(),
            resources = { null },
        )
    }

    @Test
    fun highlightColorSanitizesAndFallsBackToAmber() {
        assertEquals(HighlightColor.AMBER, HighlightColor.fromKey("amber"))
        assertEquals(HighlightColor.SAGE, HighlightColor.fromKey("  SAGE "))
        assertEquals(HighlightColor.SKY, HighlightColor.fromKey("sky"))
        assertEquals(HighlightColor.ROSE, HighlightColor.fromKey("Rose"))
        assertEquals(HighlightColor.VIOLET, HighlightColor.fromKey("violet"))
        assertEquals(HighlightColor.AMBER, HighlightColor.fromKey("unknown"))
        assertEquals(HighlightColor.AMBER, HighlightColor.fromKey(null))
    }

    @Test
    fun detectsJumpableVsManualPositions() {
        assertTrue(AnnotationHelpers.isJumpablePosition("""{"cfi":"epubcfi(/6/2!/4/2/1:0)","sectionIndex":0,"fraction":0.1}"""))
        assertTrue(AnnotationHelpers.isJumpablePosition("""{"page":12,"zoom":1.0}"""))
        assertFalse(AnnotationHelpers.isJumpablePosition("""{"manual":true}"""))
        assertFalse(AnnotationHelpers.isJumpablePosition("{}"))
        assertFalse(AnnotationHelpers.isJumpablePosition(null))
        assertFalse(AnnotationHelpers.isJumpablePosition("not-json"))
    }

    @Test
    fun matchesBookmarkProximityAcrossFormats() {
        assertTrue(AnnotationHelpers.isNearBookmark("""{"page":5}""", """{"page":5,"zoom":1.0}""", 0.5))
        assertFalse(AnnotationHelpers.isNearBookmark("""{"page":5}""", """{"page":6,"zoom":1.0}""", 0.5))

        assertTrue(AnnotationHelpers.isNearBookmark("""{"index":3}""", """{"index":3,"fraction":0.2}""", 0.2))
        assertFalse(AnnotationHelpers.isNearBookmark("""{"index":3}""", """{"index":4,"fraction":0.2}""", 0.2))

        assertTrue(AnnotationHelpers.isNearBookmark("""{"paraIndex":10}""", """{"paraIndex":11}""", 0.3))
        assertFalse(AnnotationHelpers.isNearBookmark("""{"paraIndex":10}""", """{"paraIndex":14}""", 0.3))

        assertTrue(
            AnnotationHelpers.isNearBookmark(
                """{"cfi":"epubcfi(/6/2!/4/2/1:0)","fraction":0.1}""",
                """{"cfi":"epubcfi(/6/2!/4/2/1:0)","fraction":0.2}""",
                0.2,
            ),
        )
        assertTrue(AnnotationHelpers.isNearBookmark("""{"fraction":0.502}""", """{"fraction":0.500}""", 0.500))
        assertFalse(AnnotationHelpers.isNearBookmark("""{"fraction":0.52}""", """{"fraction":0.50}""", 0.50))
    }

    @Test
    fun buildsAndResolvesRangeCfisForSingleAndMultiBlockHighlights() {
        val book = sampleEpubBook()

        val singleCfi = BookLocations.rangeCfiFor(book, Locator(0, 0, 4), Locator(0, 0, 10))
        assertEquals("epubcfi(/6/2!/4/2,/1:4,/1:10)", singleCfi)
        val resolvedSingle = BookLocations.locatorFromCfi(book, singleCfi!!, 0)
        assertEquals(Locator(0, 0, 4), resolvedSingle)

        val multiCfi = BookLocations.rangeCfiFor(book, Locator(0, 0, 4), Locator(0, 1, 9))
        assertEquals("epubcfi(/6/2!/4,/2/1:4,/4/1:9)", multiCfi)
        val resolvedMulti = BookLocations.locatorFromCfi(book, multiCfi!!, 0)
        assertEquals(Locator(0, 0, 4), resolvedMulti)

        // Web-style range CFI starting in second block
        val webRangeLocator = BookLocations.locatorFromCfi(book, "epubcfi(/6/2!/4,/4/1:10,/4/1:24)", 0)
        assertEquals(Locator(0, 1, 10), webRangeLocator)
    }

    @Test
    fun anchorsSingleAndMultiBlockSelectionsAccurately() {
        val slices = listOf(
            VisibleTextSlice(0, 0, 0, "The shadow of the mountain fell across the valley."),
            VisibleTextSlice(0, 1, 0, "A distant star rose above the silent sea."),
        )

        val single = HighlightAnchorEngine.findSelectionAnchor("mountain fell", slices)
        assertNotNull(single)
        assertEquals(0, single!!.startBlock)
        assertEquals(0, single.endBlock)
        assertEquals(18, single.startOffset)
        assertEquals(31, single.endOffset)

        val multi = HighlightAnchorEngine.findSelectionAnchor("across the valley.\nA distant star", slices)
        assertNotNull(multi)
        assertEquals(0, multi!!.startBlock)
        assertEquals(1, multi.endBlock)
        assertEquals(32, multi.startOffset)
        assertEquals(14, multi.endOffset)

        assertNull(HighlightAnchorEngine.findSelectionAnchor("nonexistent passage", slices))
    }

    @Test
    fun resolvesBothAndroidAndWebCreatedHighlightsOnEpubBlocks() {
        val book = sampleEpubBook()
        val androidHl = AnnotationEntity(
            id = 1L,
            bookId = 10L,
            type = AnnotationType.HIGHLIGHT,
            selectedText = "shadow of the mountain",
            color = "sage",
            positionJson = BookLocations.encodeHighlightPosition(book, 0, 0, 4, 0, 26),
        )
        // Web highlight has only CFI + selected_text (no blockIndex/startOffset/endOffset),
        // targeting the second occurrence of "shadow" in block 1.
        val webHl = AnnotationEntity(
            id = 2L,
            bookId = 10L,
            type = AnnotationType.HIGHLIGHT,
            selectedText = "the shadow lingered",
            color = "violet",
            positionJson = """{"cfi":"epubcfi(/6/2!/4/4,/1:45,/1:64)","sectionIndex":0,"fraction":0.4}""",
        )
        val otherChapterHl = AnnotationEntity(
            id = 3L,
            bookId = 10L,
            type = AnnotationType.HIGHLIGHT,
            selectedText = "library of glass",
            color = "sky",
            positionJson = """{"cfi":"epubcfi(/6/4!/4/2,/1:26,/1:42)","sectionIndex":1,"fraction":0.9}""",
        )

        val ch0Spans = HighlightAnchorEngine.resolveChapterHighlights(
            content = book,
            chapterIndex = 0,
            highlights = listOf(androidHl, webHl, otherChapterHl),
        )
        assertEquals(1, ch0Spans[0]?.size)
        assertEquals(HighlightColor.SAGE, ch0Spans[0]!![0].color)
        assertEquals(4, ch0Spans[0]!![0].start)
        assertEquals(26, ch0Spans[0]!![0].end)

        assertEquals(1, ch0Spans[1]?.size)
        assertEquals(HighlightColor.VIOLET, ch0Spans[1]!![0].color)
        val block1Text = (book.chapters[0].blocks[1] as Block.Text).text.text
        val matchedWebSlice = block1Text.substring(ch0Spans[1]!![0].start, ch0Spans[1]!![0].end)
        assertEquals("the shadow lingered", matchedWebSlice)
    }

    @Test
    fun anchorsAndResolvesTxtHighlights() {
        val paras = listOf(
            "First paragraph about ancient maps.",
            "Second paragraph describing the northern sea.",
        )
        val anchor = HighlightAnchorEngine.findTxtSelectionAnchor(
            "northern sea",
            paras.mapIndexed { idx, txt -> idx to txt },
        )
        assertNotNull(anchor)
        assertEquals(1, anchor!!.paraIndex)
        assertEquals(32, anchor.startOffset)
        assertEquals(44, anchor.endOffset)

        val posJson = HighlightAnchorEngine.encodeTxtHighlightPosition(1, 32, 44, paras.size)
        val hlWithOffsets = AnnotationEntity(
            id = 1L,
            bookId = 1L,
            type = AnnotationType.HIGHLIGHT,
            selectedText = "northern sea",
            color = "rose",
            positionJson = posJson,
        )
        // Also verify fallback text lookup when offsets are omitted
        val hlWithoutOffsets = AnnotationEntity(
            id = 2L,
            bookId = 1L,
            type = AnnotationType.HIGHLIGHT,
            selectedText = "ancient maps",
            color = "amber",
            positionJson = """{"paraIndex":0,"fraction":0.0}""",
        )

        val resolved = HighlightAnchorEngine.resolveTxtHighlights(paras, listOf(hlWithOffsets, hlWithoutOffsets))
        assertEquals(1, resolved[0]?.size)
        assertEquals("ancient maps", paras[0].substring(resolved[0]!![0].start, resolved[0]!![0].end))
        assertEquals(1, resolved[1]?.size)
        assertEquals(HighlightColor.ROSE, resolved[1]!![0].color)
        assertEquals("northern sea", paras[1].substring(resolved[1]!![0].start, resolved[1]!![0].end))
    }

    @Test
    fun filtersNotebookByTypeColorBookAndMultiWordQuery() {
        val books = mapOf(
            1L to BookEntity(id = 1L, title = "Dune"),
            2L to BookEntity(id = 2L, title = "Earthsea"),
        )
        val items = listOf(
            AnnotationEntity(id = 1L, bookId = 1L, type = AnnotationType.HIGHLIGHT, selectedText = "Fear is the mind-killer", color = "amber", note = "Litany"),
            AnnotationEntity(id = 2L, bookId = 2L, type = AnnotationType.HIGHLIGHT, selectedText = "Light is the left hand of darkness", color = "sky"),
            AnnotationEntity(id = 1L, bookId = 1L, type = AnnotationType.NOTE, title = "Themes", body = "Ecology and prophecy"),
            AnnotationEntity(id = 1L, bookId = 2L, type = AnnotationType.BOOKMARK, label = "Roke Island"),
        )

        assertEquals(2, AnnotationHelpers.filterAnnotations(items, books, typeFilter = NotebookTypeFilter.HIGHLIGHT).size)
        assertEquals(1, AnnotationHelpers.filterAnnotations(items, books, colorFilter = HighlightColor.SKY).size)
        assertEquals(2, AnnotationHelpers.filterAnnotations(items, books, bookIdFilter = 1L).size)

        val multiWord = AnnotationHelpers.filterAnnotations(items, books, query = "dune litany")
        assertEquals(1, multiWord.size)
        assertEquals(1L, multiWord[0].id)
        assertEquals(AnnotationType.HIGHLIGHT, multiWord[0].type)
    }

    @Test
    fun exportsMarkdownMatchingWebStructure() {
        val items = listOf(
            AnnotationEntity(
                id = 1L,
                bookId = 1L,
                type = AnnotationType.HIGHLIGHT,
                selectedText = "Fear is the mind-killer.",
                color = "amber",
                note = "Core Bene Gesserit mantra.",
                locationLabel = "Chapter 1",
                createdAt = "2026-12-20 10:00:00",
            ),
            AnnotationEntity(
                id = 1L,
                bookId = 1L,
                type = AnnotationType.NOTE,
                title = "Desert Ecology",
                body = "Water discipline shapes Arrakis.",
                locationLabel = "Chapter 3",
                updatedAt = "2026-12-20 11:00:00",
            ),
            AnnotationEntity(
                id = 1L,
                bookId = 1L,
                type = AnnotationType.BOOKMARK,
                label = "Arrival on Arrakis",
                locationLabel = "Chapter 5",
                createdAt = "2026-12-20 12:00:00",
            ),
        )

        val md = AnnotationHelpers.exportBookMarkdown("Dune", "Frank Herbert", items, "2026-12-20 13:00")
        assertTrue(md.contains("# Dune"))
        assertTrue(md.contains("_By Frank Herbert_"))
        assertTrue(md.contains("## Highlights (1)"))
        assertTrue(md.contains("> Fear is the mind-killer."))
        assertTrue(md.contains("Core Bene Gesserit mantra."))
        assertTrue(md.contains("— _Amber · Chapter 1 · 2026-12-20_"))
        assertTrue(md.contains("## Notes (1)"))
        assertTrue(md.contains("### Desert Ecology"))
        assertTrue(md.contains("## Bookmarks (1)"))
        assertTrue(md.contains("- **Arrival on Arrakis** (Chapter 5) — 2026-12-20"))

        val emptyMd = AnnotationHelpers.exportBookMarkdown("Empty Book", "", emptyList(), "2026-12-20 13:00")
        assertTrue(emptyMd.contains("_No bookmarks, highlights, or notes saved for this book yet._"))
    }
}
