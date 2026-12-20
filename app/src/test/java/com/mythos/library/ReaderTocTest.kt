package com.mythos.library

import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookFormat
import com.mythos.library.feature.reader.engine.Chapter
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.ParsedChapter
import com.mythos.library.feature.reader.engine.ReaderTocBuilder
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.engine.TocEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTocTest {

    @Test
    fun buildsTocLazilyWithoutParsingLazyChapters() {
        var parsedCount = 0
        val chapters = (0 until 5).map { idx ->
            Chapter.lazy(
                index = idx,
                href = "ch$idx.xhtml",
                estimatedWeight = 1000L,
            ) {
                parsedCount += 1
                ParsedChapter(listOf(Block.Text(RichText("Chapter $idx body"))))
            }
        }
        val toc = listOf(
            TocEntry("Prologue", 0, null, 0),
            TocEntry("Part I", 1, null, 0),
            TocEntry("Chapter 1: Awakening", 1, "sec-1", 1),
            TocEntry("Chapter 2: Departure", 3, null, 1),
        )
        val content = BookContent(
            title = "Test Novel",
            format = BookFormat.EPUB,
            chapters = chapters,
            toc = toc,
            resources = { null },
        )

        val items = ReaderTocBuilder.build(content)
        assertEquals(4, items.size)
        assertEquals(0, parsedCount)
        assertEquals("Prologue", items[0].label)
        assertEquals(0.0, items[0].estimatedFraction, 0.001)
        assertEquals("sec-1", items[2].anchor)
        assertEquals(1, items[2].depth)
        assertEquals(0.6, items[3].estimatedFraction, 0.001)
    }

    @Test
    fun fallsBackToSpineSectionsWhenTocIsEmpty() {
        val chapters = listOf(
            Chapter(0, "c0.xhtml", listOf(Block.Text(RichText("Intro"))), title = "Introduction"),
            Chapter.lazy(1, "c1.xhtml", estimatedWeight = 500L) {
                ParsedChapter(listOf(Block.Text(RichText("Should not load"))))
            },
        )
        val content = BookContent(
            title = "No TOC Book",
            format = BookFormat.EPUB,
            chapters = chapters,
            toc = emptyList(),
            resources = { null },
        )

        val items = ReaderTocBuilder.build(content)
        assertEquals(2, items.size)
        assertEquals("Introduction", items[0].label)
        assertEquals("Chapter 2", items[1].label)
        assertFalse(chapters[1].isLoaded)
    }

    @Test
    fun resolvesActiveChapterAcrossSubChapterAnchorsAndPrevNext() {
        val ch0 = Chapter(
            index = 0,
            href = "c0.xhtml",
            blocks = listOf(
                Block.Text(RichText("Opening"), anchors = listOf("a1")),
                Block.Text(RichText("Middle")),
                Block.Text(RichText("Scene Two"), anchors = listOf("a2")),
                Block.Text(RichText("Ending")),
            ),
        )
        val ch1 = Chapter(
            index = 1,
            href = "c1.xhtml",
            blocks = listOf(Block.Text(RichText("Chapter Two"))),
        )
        val content = BookContent(
            title = "Anchored Book",
            format = BookFormat.EPUB,
            chapters = listOf(ch0, ch1),
            toc = listOf(
                TocEntry("Scene One", 0, "a1", 0),
                TocEntry("Scene Two", 0, "a2", 1),
                TocEntry("Chapter Two", 1, null, 0),
            ),
            resources = { null },
        )

        val items = ReaderTocBuilder.build(content)
        assertEquals(0, ReaderTocBuilder.activeItemIndex(items, Locator(0, 1, 0), content))
        assertEquals(1, ReaderTocBuilder.activeItemIndex(items, Locator(0, 3, 0), content))
        assertEquals(2, ReaderTocBuilder.activeItemIndex(items, Locator(1, 0, 0), content))

        assertNull(ReaderTocBuilder.previousTarget(items, Locator(0, 0, 0), content))
        assertEquals("Scene Two", ReaderTocBuilder.nextTarget(items, Locator(0, 0, 0), content)?.label)
        assertEquals("Scene One", ReaderTocBuilder.previousTarget(items, Locator(0, 3, 0), content)?.label)
        assertNull(ReaderTocBuilder.nextTarget(items, Locator(1, 0, 0), content))
    }

    @Test
    fun filtersChaptersCaseInsensitivelyAndEncodesDeterministicJumpJson() {
        val chapters = listOf(
            Chapter(0, "c0.xhtml", listOf(Block.Text(RichText("A")))),
            Chapter(1, "c1.xhtml", listOf(Block.Text(RichText("B")))),
            Chapter(2, "c2.xhtml", listOf(Block.Text(RichText("C")))),
        )
        val content = BookContent(
            title = "Webnovel",
            format = BookFormat.EPUB,
            chapters = chapters,
            toc = listOf(
                TocEntry("c1 One-click recycling system!", 0, null, 0),
                TocEntry("c2 Martial Artist Realm", 1, "start", 0),
                TocEntry("c3 The Ship Home", 2, null, 0),
            ),
            resources = { null },
        )

        val items = ReaderTocBuilder.build(content)
        assertEquals(3, ReaderTocBuilder.filter(items, "  ").size)
        val filtered = ReaderTocBuilder.filter(items, "SHIP")
        assertEquals(1, filtered.size)
        assertEquals("c3 The Ship Home", filtered.single().label)

        val jumpJson = ReaderTocBuilder.encodeTocJumpJson(items[1])
        assertTrue(jumpJson.contains("\"sectionIndex\":1"))
        assertTrue(jumpJson.contains("\"fraction\":null"))
        assertTrue(jumpJson.contains("\"anchor\":\"start\""))

        assertEquals("c3 The Ship Home", ReaderTocBuilder.labelForFraction(content, items, 0.95))
    }
}
