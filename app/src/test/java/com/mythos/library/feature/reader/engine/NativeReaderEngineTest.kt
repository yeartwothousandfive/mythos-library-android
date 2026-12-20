package com.mythos.library.feature.reader.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeReaderEngineTest {

    @Test
    fun parsesEpubContentStylesLinksTocImagesAndCfiRoundTrip() {
        val file = File.createTempFile("native-reader-test", ".epub")
        try {
            writeSyntheticEpub(file)
            val book = NativeBookLoader.open(file)
            try {
                val content = book.content
                assertEquals(BookFormat.EPUB, content.format)
                assertEquals("Synthetic Story", content.title)
                assertEquals(1, content.chapters.size)

                val blocks = content.chapters[0].blocks
                val heading = blocks.filterIsInstance<Block.Text>().first()
                assertEquals(TextRole.HEADING, heading.role)
                assertEquals(1, heading.headingLevel)
                assertTrue("top" in heading.anchors)
                assertEquals(0, content.blockForAnchor(0, "top"))

                val paragraph = blocks.filterIsInstance<Block.Text>()[1]
                assertEquals("Hello world and link.", paragraph.text.text)
                assertTrue(paragraph.text.styles.any { it.style == InlineStyle.ITALIC })
                assertTrue(paragraph.text.links.any { it.target == "https://example.com" })

                val image = blocks.filterIsInstance<Block.Image>().single()
                assertEquals("OEBPS/images/pic.jpg", image.key)
                assertEquals("JPEGDATA", String(content.loadResource(image.key)!!, StandardCharsets.US_ASCII))
                assertTrue(blocks.any { it is Block.Rule })

                val toc = content.toc.single()
                assertEquals("Opening", toc.label)
                assertEquals(0, toc.chapter)
                assertEquals("top", toc.anchor)

                val locator = Locator(0, blocks.indexOf(paragraph), 6)
                val cfi = BookLocations.cfiFor(content, locator)
                assertNotNull(cfi)
                assertTrue(cfi!!.startsWith("epubcfi(/6/2!"))
                assertEquals(locator, BookLocations.locatorFromCfi(content, cfi))

                val json = BookLocations.encodePosition(content, locator)
                assertTrue(json.contains("\"cfi\":\"epubcfi("))
                assertTrue(json.contains("\"sectionIndex\":0"))
            } finally {
                book.close()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun resolvesPositionsWithWebPriorityAndWritesMobiCompatibleJson() {
        val content = BookContent(
            title = "Position Test",
            format = BookFormat.MOBI,
            chapters = listOf(
                Chapter(0, "s0", listOf(Block.Text(RichText("a".repeat(100))))),
                Chapter(1, "s1", listOf(Block.Text(RichText("b".repeat(100))))),
            ),
            toc = listOf(TocEntry("Second Chapter", 1, null, 0)),
            resources = ResourceLoader { null },
        )

        assertNull(BookLocations.cfiFor(content, Locator(0, 0, 10)))
        val encoded = BookLocations.encodePosition(content, Locator(1, 0, 25))
        assertTrue(encoded.contains("\"cfi\":null"))
        assertTrue(encoded.contains("\"sectionIndex\":1"))
        assertTrue(encoded.contains("\"fraction\":"))

        val fromFraction = BookLocations.resolvePosition(content, cfi = null, sectionIndex = 0, fraction = 0.75)!!
        assertEquals(1, fromFraction.chapter)

        val fromSection = BookLocations.resolvePosition(content, cfi = null, sectionIndex = 1, fraction = null)!!
        assertEquals(1, fromSection.chapter)
        assertEquals(0, fromSection.block)
        assertEquals(0, fromSection.charOffset)

        assertEquals("Second Chapter", BookLocations.labelFor(content, Locator(1, 0, 0)))
        assertEquals("Section 1 / 2", BookLocations.labelFor(content, Locator(0, 0, 0)))
    }

    @Test
    fun parsesUncompressedMobi6WithPageBreakSectionsStylesAndTitle() {
        val file = File.createTempFile("native-reader-test", ".mobi")
        try {
            val html = """
                <html><head><title>Ignored</title></head><body>
                <h1 id="one">Chapter One</h1>
                <p>Hello <b>bold</b> reader.</p>
                <mbp:pagebreak/>
                <h1 id="two">Chapter Two</h1>
                <p>Second chapter text.</p>
                </body></html>
            """.trimIndent()
            file.writeBytes(buildSyntheticMobi6("Synthetic Mobi", html))

            val book = NativeBookLoader.open(file)
            try {
                val content = book.content
                assertEquals(BookFormat.MOBI, content.format)
                assertEquals("Synthetic Mobi", content.title)
                assertEquals(2, content.chapters.size)

                val firstText = content.chapters[0].blocks.filterIsInstance<Block.Text>()
                assertEquals("Chapter One", firstText[0].text.text)
                assertTrue(firstText[0].anchors.contains("one"))
                assertEquals("Hello bold reader.", firstText[1].text.text)
                assertTrue(firstText[1].text.styles.any { it.style == InlineStyle.BOLD })

                val secondText = content.chapters[1].blocks.filterIsInstance<Block.Text>()
                assertEquals("Chapter Two", secondText.first().text.text)
                assertTrue(secondText.first().anchors.contains("two"))
                assertFalse(content.chapters[1].blocks.any { it is Block.Text && it.text.text.contains("pagebreak") })
            } finally {
                book.close()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun detectsMobiByMagicEvenWithUnknownExtension() {
        val file = File.createTempFile("native-reader-magic", ".bin")
        try {
            val html = "<html><body><h1>Detected</h1><p>Magic bytes win.</p></body></html>"
            file.writeBytes(buildSyntheticMobi6("Magic Mobi", html))
            val book = NativeBookLoader.open(file)
            try {
                assertEquals(BookFormat.MOBI, book.content.format)
                assertEquals("Magic Mobi", book.content.title)
                assertEquals("Detected", book.content.chapters.single().blocks.filterIsInstance<Block.Text>().first().text.text)
            } finally {
                book.close()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun epubLoadsChaptersLazilyAndResolvesFractionAndAnchorsOnDemand() {
        val file = File.createTempFile("native-reader-lazy", ".epub")
        try {
            writeMultiChapterEpub(file, chapterCount = 5)
            val book = NativeBookLoader.open(file)
            try {
                val content = book.content
                assertEquals(5, content.chapters.size)
                assertEquals(5, content.toc.size)
                assertTrue(content.chapters.all { !it.isLoaded })

                // Resolving a fraction near the middle only parses the single target chapter.
                val midLocator = content.locatorForFraction(0.5)
                assertEquals(2, midLocator.chapter)
                assertTrue(content.chapters[2].isLoaded)
                assertFalse(content.chapters[0].isLoaded)
                assertFalse(content.chapters[1].isLoaded)
                assertFalse(content.chapters[3].isLoaded)
                assertFalse(content.chapters[4].isLoaded)

                val roundTripFraction = content.fractionOf(midLocator)
                assertTrue("Expected fraction near 0.5, was $roundTripFraction", roundTripFraction in 0.4..0.6)

                // Anchor lookup only parses the referenced chapter.
                assertEquals(0, content.blockForAnchor(4, "sec4"))
                assertTrue(content.chapters[4].isLoaded)
                assertFalse(content.chapters[0].isLoaded)
                assertFalse(content.chapters[3].isLoaded)
            } finally {
                book.close()
            }

            // Reading resources after close fails gracefully without throwing.
            assertNull(book.content.loadResource("OEBPS/ch0.xhtml"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun tracksElementPathsAndOrderedListsAccuratelyAcrossLargeChapters() {
        val paragraphs = buildString {
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Large</title></head><body>")
            for (i in 0 until 250) {
                append("<p>Paragraph   $i\twith <em>styled</em>  text.</p>")
            }
            append("<ol><li>First item</li><li>Second item</li><li>Third item</li></ol>")
            append("<p>Line one<br/>Line two</p>")
            append("</body></html>")
        }
        val doc = HtmlBlockParser.parseDocument(paragraphs, xhtml = true)
        val blocks = HtmlBlockParser(
            resolveLink = { null },
            resolveImage = { null },
            trackPaths = true,
        ).parse(doc)

        val textBlocks = blocks.filterIsInstance<Block.Text>()
        assertEquals(254, textBlocks.size)
        assertEquals("Paragraph 0 with styled text.", textBlocks[0].text.text)
        assertEquals("Paragraph 249 with styled text.", textBlocks[249].text.text)
        assertEquals(listOf(1, 0), textBlocks[0].path!!.toList())
        assertEquals(listOf(1, 249), textBlocks[249].path!!.toList())
        assertEquals("1. First item", textBlocks[250].text.text)
        assertEquals("2. Second item", textBlocks[251].text.text)
        assertEquals("3. Third item", textBlocks[252].text.text)
        assertEquals("Line one\nLine two", textBlocks[253].text.text)
        assertEquals(listOf(1, 251), textBlocks[253].path!!.toList())
    }

    private fun writeMultiChapterEpub(file: File, chapterCount: Int) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun putText(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            putText("mimetype", "application/epub+zip")
            putText(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            val manifestItems = (0 until chapterCount).joinToString("\n") { i ->
                """<item id="ch$i" href="ch$i.xhtml" media-type="application/xhtml+xml"/>"""
            }
            val spineItems = (0 until chapterCount).joinToString("\n") { i ->
                """<itemref idref="ch$i"/>"""
            }
            putText(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Lazy Book</dc:title>
                  </metadata>
                  <manifest>
                    $manifestItems
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                  </manifest>
                  <spine>$spineItems</spine>
                </package>""".trimIndent(),
            )
            val navItems = (0 until chapterCount).joinToString("\n") { i ->
                """<li><a href="ch$i.xhtml#sec$i">Chapter ${i + 1}</a></li>"""
            }
            putText(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body><nav epub:type="toc"><ol>$navItems</ol></nav></body>
                </html>""".trimIndent(),
            )
            for (i in 0 until chapterCount) {
                putText(
                    "OEBPS/ch$i.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <head><title>Chapter ${i + 1}</title></head>
                      <body>
                        <h1 id="sec$i">Chapter ${i + 1}</h1>
                        <p>${"Reading content for chapter $i. ".repeat(20)}</p>
                      </body>
                    </html>""".trimIndent(),
                )
            }
        }
    }

    private fun writeSyntheticEpub(file: File) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            fun putText(name: String, text: String) = put(name, text.toByteArray(StandardCharsets.UTF_8))

            putText("mimetype", "application/epub+zip")
            putText(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            putText(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Synthetic Story</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="pic" href="images/pic.jpg" media-type="image/jpeg"/>
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent(),
            )
            putText(
                "OEBPS/chapter1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>Opening</title></head>
                  <body>
                    <h1 id="top">Opening</h1>
                    <p>Hello <em>world</em> and <a href="https://example.com">link</a>.</p>
                    <p><img src="images/pic.jpg" alt="A picture"/></p>
                    <hr/>
                  </body>
                </html>""".trimIndent(),
            )
            putText(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body><nav epub:type="toc"><ol><li><a href="chapter1.xhtml#top">Opening</a></li></ol></nav></body>
                </html>""".trimIndent(),
            )
            put("OEBPS/images/pic.jpg", "JPEGDATA".toByteArray(StandardCharsets.US_ASCII))
        }
    }

    private fun buildSyntheticMobi6(title: String, html: String): ByteArray {
        val titleBytes = title.toByteArray(StandardCharsets.UTF_8)
        val headerLength = 16 + 232
        val record0 = ByteArray(headerLength + titleBytes.size)
        record0.putU16(0, 1) // PalmDOC compression = uncompressed
        record0.putU16(8, 1) // number of text records
        record0.putU16(10, 4096)
        record0.putU32(20, 232) // MOBI header length
        "MOBI".toByteArray(StandardCharsets.US_ASCII).copyInto(record0, 16)
        record0.putU32(28, 65001) // UTF-8
        record0.putU32(36, 6) // MOBI6
        record0.putU32(84, headerLength.toLong()) // full name offset
        record0.putU32(88, titleBytes.size.toLong())
        record0.putU32(108, 2) // first non-book index
        record0.putU32(244, 0xFFFFFFFFL) // no INDX/NCX
        titleBytes.copyInto(record0, headerLength)

        val textRecord = html.toByteArray(StandardCharsets.UTF_8)
        val record0Offset = 78 + 2 * 8
        val record1Offset = record0Offset + record0.size
        val out = ByteArrayOutputStream()
        val pdb = ByteArray(record0Offset)
        "Synthetic Mobi".toByteArray(StandardCharsets.US_ASCII).copyInto(pdb, 0, 0, minOf(31, "Synthetic Mobi".length))
        "BOOK".toByteArray(StandardCharsets.US_ASCII).copyInto(pdb, 60)
        "MOBI".toByteArray(StandardCharsets.US_ASCII).copyInto(pdb, 64)
        pdb.putU16(76, 2)
        pdb.putU32(78, record0Offset.toLong())
        pdb.putU32(86, record1Offset.toLong())
        out.write(pdb)
        out.write(record0)
        out.write(textRecord)
        return out.toByteArray()
    }

    private fun ByteArray.putU16(offset: Int, value: Int) {
        this[offset] = (value ushr 8).toByte()
        this[offset + 1] = value.toByte()
    }

    private fun ByteArray.putU32(offset: Int, value: Long) {
        this[offset] = (value ushr 24).toByte()
        this[offset + 1] = (value ushr 16).toByte()
        this[offset + 2] = (value ushr 8).toByte()
        this[offset + 3] = value.toByte()
    }
}
