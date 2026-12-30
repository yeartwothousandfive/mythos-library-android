package com.mythos.library.feature.reader.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Edge-case fixtures for the native EPUB/MOBI parsers that the happy-path
 * [NativeReaderEngineTest] does not cover: PalmDOC back-references, HUFF/CDIC
 * dictionaries, truncated record tables, combo MOBI/KF8 and broken OPF packages.
 *
 * All fixtures are synthesized in-memory so no binary test assets are needed.
 */
class MobiEpubEdgeCaseTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------------------------------------------------------------- PalmDOC

    @Test
    fun decompressesPalmDocLiteralsAndBackReferences() {
        // "<p>ABC" then a copy pair (distance 3, length 3) then "</p>" -> "<p>ABCABC</p>"
        val textRecord = "<p>ABC".toByteArray(ASCII) +
            byteArrayOf(0x80.toByte(), 0x18) +
            "</p>".toByteArray(ASCII)

        val content = readMobi(buildPdb(listOf(mobiHeader(compression = 2, numTextRecords = 1), textRecord)))

        assertEquals("ABCABC", textOf(content))
    }

    // ---------------------------------------------------------------- HUFF/CDIC

    @Test
    fun decompressesHuffCdicText() {
        val html = "<p>HUFF-CDIC works</p>"
        val content = readMobi(
            buildPdb(
                listOf(
                    mobiHeader(compression = 17480, numTextRecords = 1, huffcdic = 2, numHuffcdic = 2),
                    byteArrayOf(0), // eight zero bits: every code resolves to dictionary entry 1
                    huffRecord(),
                    cdicRecord(html),
                ),
            ),
        )

        val texts = content.chapters.single().blocks.filterIsInstance<Block.Text>()
        assertEquals("one decoded entry per 8 text bits", 8, texts.size)
        assertTrue(texts.all { it.text.text == "HUFF-CDIC works" })
    }

    // ---------------------------------------------------------------- truncated

    @Test
    fun truncatedTextRecordTableFailsInsteadOfHanging() {
        val file = writeTemp(
            ".mobi",
            buildPdb(
                listOf(
                    mobiHeader(compression = 1, numTextRecords = 2), // only one text record follows
                    "<p>only record</p>".toByteArray(ASCII),
                ),
            ),
        )

        assertThrows(IndexOutOfBoundsException::class.java) { NativeBookLoader.open(file) }
    }

    @Test
    fun recordOffsetsPastEndOfFileAreRejected() {
        val bytes = buildPdb(listOf(mobiHeader(compression = 1, numTextRecords = 1), "<p>x</p>".toByteArray(ASCII)))
        bytes.putU32(78, bytes.size.toLong() + 10) // first record starts past EOF

        val file = writeTemp(".mobi", bytes)
        assertThrows(IllegalArgumentException::class.java) { NativeBookLoader.open(file) }
    }

    // ---------------------------------------------------------------- KF8 combo

    @Test
    fun comboMobiUsesTheKf8BoundaryHeader() {
        val markup = "<html><body><p>Hello KF8</p></body></html>"
        val markupBytes = markup.toByteArray(ASCII)
        // Records (absolute): 0 MOBI6 header, 1 KF8 header, 2 text, 3 SKEL INDX, 4 SKEL entry, 5 FRAG INDX.
        // KF8 record indices are relative to record 1, hence skel = 2 and frag = 4.
        val content = readMobi(
            buildPdb(
                listOf(
                    mobiHeader(version = 6, compression = 1, numTextRecords = 0, exthBoundary = 1),
                    mobiHeader(
                        version = 8,
                        compression = 1,
                        numTextRecords = 1,
                        skel = 2,
                        frag = 4,
                    ),
                    markupBytes,
                    skelIndxHeader(),
                    skelEntryRecord(markupBytes.size),
                    emptyIndxHeader(),
                ),
            ),
        )

        assertEquals(BookFormat.AZW3, content.format)
        assertEquals("Hello KF8", textOf(content))
    }

    // ---------------------------------------------------------------- broken OPF

    @Test
    fun containerPointingToAMissingOpfFailsWithAClearError() {
        val file = writeEpub(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles><rootfile full-path="OEBPS/missing.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                """.trimIndent(),
            ),
        )

        val error = assertThrows(IllegalStateException::class.java) { NativeBookLoader.open(file) }
        assertTrue(error.message.orEmpty().contains("Missing OPF"))
    }

    @Test
    fun opfWithASpineThatHasNoManifestItemsFailsWithAClearError() {
        val file = writeEpub(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                """.trimIndent(),
                "OEBPS/content.opf" to """
                    <?xml version="1.0"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
                      <spine><itemref idref="ghost"/></spine>
                    </package>
                """.trimIndent(),
            ),
        )

        val error = assertThrows(IllegalStateException::class.java) { NativeBookLoader.open(file) }
        assertTrue(error.message.orEmpty().contains("spine is empty"))
    }

    // ---------------------------------------------------------------- SEC-02 / COR-11 / SEC-05

    @Test
    fun epubZipBombChapterAbortsGracefullyInsteadOfOom() {
        // Compress > MAX_TEXT_ENTRY_BYTES of spaces into a tiny zip (~10 KB on disk).
        val file = temp.newFile("bomb-${System.nanoTime()}.epub")
        val opf =
            """
            <?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
            """.trimIndent()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(opf.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            val chunk = ByteArray(64 * 1024) { ' '.code.toByte() }
            val chunksNeeded = ((EpubParser.MAX_TEXT_ENTRY_BYTES / chunk.size) + 2).toInt()
            repeat(chunksNeeded) { zip.write(chunk) }
            zip.closeEntry()
        }

        NativeBookLoader.open(file).use { book ->
            assertThrows(java.io.IOException::class.java) {
                book.content.chapters
                    .single()
                    .blocks
            }
        }
    }

    @Test
    fun hostileMobiHeadersTagxAndCyclicHuffAbortGracefully() {
        // 1. Truncated MOBI header (<132 bytes)
        val shortHeader = ByteArray(64).apply { "MOBI".toByteArray(ASCII).copyInto(this, 16) }
        assertThrows(IllegalStateException::class.java) {
            NativeBookLoader.open(writeTemp(".mobi", buildPdb(listOf(shortHeader))))
        }

        // 2. Cyclic HUFF dictionary entry (entry 1 marked compressed -> decodes entry 1 -> cycle)
        val cyclicCdic =
            ByteArray(16 + 10 + 1).apply {
                "CDIC".toByteArray(ASCII).copyInto(this, 0)
                putU32(4, 16)
                putU32(8, 2)
                putU32(12, 1)
                putU16(16, 4)
                putU16(18, 8)
                putU16(20, 0x8001)
                this[22] = 'A'.code.toByte()
                putU16(24, 1) // 0x8000 NOT set -> recursively decompresses byte 0x00 -> entry 1 again!
                this[26] = 0
            }
        val cyclicMobi =
            buildPdb(
                listOf(
                    mobiHeader(compression = 17480, numTextRecords = 1, huffcdic = 2, numHuffcdic = 2),
                    byteArrayOf(0),
                    huffRecord(),
                    cyclicCdic,
                ),
            )
        val err =
            assertThrows(IllegalStateException::class.java) {
                NativeBookLoader.open(writeTemp(".mobi", cyclicMobi))
            }
        assertTrue(err.message.orEmpty().contains("Cyclic HUFF"))

        // 3. Malicious tagxLength far exceeding TAGX buffer must fail without huge allocation
        val badTagx =
            ByteArray(12).apply {
                "TAGX".toByteArray(ASCII).copyInto(this, 0)
                putU32(4, 0x70000000L)
                putU32(8, 0)
            }
        val badSkelMobi =
            buildPdb(
                listOf(
                    mobiHeader(version = 8, compression = 1, numTextRecords = 1, skel = 2, frag = 3),
                    "<html><body><p>x</p></body></html>".toByteArray(ASCII),
                    indxHeader(numRecords = 0, tagx = badTagx),
                    emptyIndxHeader(),
                ),
            )
        assertThrows(IllegalStateException::class.java) {
            NativeBookLoader.open(writeTemp(".azw3", badSkelMobi))
        }
    }

    @Test
    fun deeplyNestedHtmlAndCssCompleteWithoutStackOverflow() {
        val deepHtml =
            buildString {
                append("<html><body>")
                repeat(1500) { append("<div>") }
                append("<p>Bottom</p>")
                repeat(1500) { append("</div>") }
                append("</body></html>")
            }
        val doc = HtmlBlockParser.parseDocument(deepHtml, xhtml = false)
        val blocks = HtmlBlockParser(resolveLink = { null }, resolveImage = { null }).parse(doc)
        assertTrue(blocks.size <= 1) // safely capped, never StackOverflowError

        val deepCss =
            buildString {
                repeat(300) { append("@media screen { ") }
                append("p { font-weight: bold; }")
                repeat(300) { append(" }") }
            }
        val parsedCss = SimpleCss.parse(deepCss)
        assertTrue(parsedCss.declarationsFor("p", emptyList(), null).isEmpty())
    }

    @Test
    fun closedMobiParserReturnsNullForResourceLookupsSafely() {
        val bytes = buildPdb(listOf(mobiHeader(compression = 1, numTextRecords = 1), "<p>Hi</p>".toByteArray(ASCII)))
        val book = NativeBookLoader.open(writeTemp(".mobi", bytes))
        book.close()
        book.close() // idempotent close
        assertEquals(null, book.content.loadResource("mobi-flow:0"))
        assertEquals(null, book.content.loadResource("mobi-res:0"))
    }

    // ---------------------------------------------------------------- helpers

    private fun readMobi(bytes: ByteArray): BookContent {
        val book = NativeBookLoader.open(writeTemp(".mobi", bytes))
        return book.use { it.content }
    }

    private fun textOf(content: BookContent): String =
        content.chapters.flatMap { it.blocks }.filterIsInstance<Block.Text>().joinToString("") { it.text.text }

    private fun writeTemp(extension: String, bytes: ByteArray): File =
        temp.newFile("fixture-${System.nanoTime()}$extension").apply { writeBytes(bytes) }

    private fun writeEpub(entries: Map<String, String>): File {
        val file = temp.newFile("fixture-${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray(ASCII))
            zip.closeEntry()
            for ((name, body) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }

    /** PDB header plus records, with record offsets pointing straight at each record. */
    private fun buildPdb(records: List<ByteArray>): ByteArray {
        val headerSize = 78 + 8 * records.size
        val header = ByteArray(headerSize)
        "MobiEdgeCase".toByteArray(ASCII).copyInto(header, 0)
        "BOOK".toByteArray(ASCII).copyInto(header, 60)
        "MOBI".toByteArray(ASCII).copyInto(header, 64)
        header.putU16(76, records.size)
        var offset = headerSize
        records.forEachIndexed { index, record ->
            header.putU32(78 + index * 8, offset.toLong())
            offset += record.size
        }
        val out = ByteArrayOutputStream()
        out.write(header)
        records.forEach(out::write)
        return out.toByteArray()
    }

    /**
     * MOBI header record (record 0 of the PDB header section). Offsets follow the fields
     * read by [MobiParser.parseHeader].
     */
    private fun mobiHeader(
        version: Int = 6,
        compression: Int = 1,
        numTextRecords: Int = 1,
        huffcdic: Int = -1,
        numHuffcdic: Int = 0,
        skel: Long = 0,
        frag: Long = 0,
        exthBoundary: Int? = null,
    ): ByteArray {
        val title = "Edge Case"
        val titleBytes = title.toByteArray(ASCII)
        val exth = exthBoundary?.let(::exthRecord)
        val headerLength = 16 + 232
        val exthOffset = headerLength
        // Keep the title clear of the KF8 fields at offsets 248/252.
        val titleOffset = maxOf(exthOffset + (exth?.size ?: 0), 256)
        val record = ByteArray(titleOffset + titleBytes.size)
        "MOBI".toByteArray(ASCII).copyInto(record, 16)
        record.putU16(0, compression)
        record.putU16(8, numTextRecords)
        record.putU16(10, 4096)
        record.putU32(20, 232)
        record.putU32(28, 65001)
        record.putU32(36, version.toLong())
        record.putU32(84, titleOffset.toLong())
        record.putU32(88, titleBytes.size.toLong())
        record.putU32(108, 2)
        record.putU32(112, huffcdic.toUInt().toLong())
        record.putU32(116, numHuffcdic.toLong())
        record.putU32(128, if (exth != null) 0x40L else 0L)
        record.putU32(192, 0xFFFFFFFFL) // FDST absent
        record.putU32(244, 0xFFFFFFFFL) // no NCX
        record.putU32(248, frag)
        record.putU32(252, skel)
        if (exth != null) exth.copyInto(record, exthOffset)
        titleBytes.copyInto(record, titleOffset)
        return record
    }

    private fun exthRecord(boundaryRecordIndex: Int): ByteArray {
        val record = ByteArray(12 + 12)
        "EXTH".toByteArray(ASCII).copyInto(record, 0)
        record.putU32(4, record.size.toLong())
        record.putU32(8, 1)
        record.putU32(12, 121) // KF8 boundary record
        record.putU32(16, 12)
        record.putU32(20, boundaryRecordIndex.toLong())
        return record
    }

    // HUFF table 1 entry 0: found (0x80), code length 1, value 1 -> dictionary entry 1.
    private fun huffRecord(): ByteArray {
        val offset1 = 16
        val offset2 = offset1 + 256 * 4
        val record = ByteArray(offset2 + 32 * 8)
        "HUFF".toByteArray(ASCII).copyInto(record, 0)
        record.putU32(8, offset1.toLong())
        record.putU32(12, offset2.toLong())
        record.putU32(offset1, 0x181L)
        return record
    }

    private fun cdicRecord(html: String): ByteArray {
        val htmlBytes = html.toByteArray(ASCII)
        val record = ByteArray(16 + 10 + htmlBytes.size)
        "CDIC".toByteArray(ASCII).copyInto(record, 0)
        record.putU32(4, 16)
        record.putU32(8, 2)
        record.putU32(12, 1)
        record.putU16(16, 4) // entry 0 offset
        record.putU16(18, 8) // entry 1 offset
        // The 0x8000 bit marks an entry as already decompressed, so the parser
        // does not recursively HUFF-decode the plain HTML payload.
        record.putU16(20, 0x8001)
        record[22] = 'A'.code.toByte()
        record.putU16(24, htmlBytes.size or 0x8000)
        htmlBytes.copyInto(record, 26)
        return record
    }

    private fun skelIndxHeader(): ByteArray {
        val tagx = tagx(
            2,
            tag(tag = 1, numValues = 1, mask = 1, end = 1), // skipped, advances control byte
            tag(tag = 6, numValues = 2, mask = 1, end = 0), // reads offset + length
        )
        return indxHeader(numRecords = 1, tagx = tagx)
    }

    private fun emptyIndxHeader(): ByteArray =
        indxHeader(numRecords = 0, tagx = tagx(numControlBytes = 0))

    private fun indxHeader(numRecords: Int, tagx: ByteArray): ByteArray {
        val indxLength = 192
        val header = ByteArray(indxLength + tagx.size)
        "INDX".toByteArray(ASCII).copyInto(header, 0)
        header.putU32(4, indxLength.toLong())
        header.putU32(24, numRecords.toLong())
        header.putU32(28, 65001)
        tagx.copyInto(header, indxLength)
        return header
    }

    private fun skelEntryRecord(markupLength: Int): ByteArray {
        val entryOffset = 32
        val idxtOffset = 96
        val record = ByteArray(idxtOffset + 4 + 2)
        "INDX".toByteArray(ASCII).copyInto(record, 0)
        record.putU32(20, idxtOffset.toLong())
        record.putU32(24, 1)

        val entry = buildList {
            add(1) // name length
            add('0'.code.toByte())
            add(0) // control byte for the skipped tag 1
            add(1) // control byte for tag 6: emit both values
            addAll(varLen(0).toList()) // skeleton offset
            addAll(varLen(markupLength).toList()) // skeleton length
        }.toByteArray()
        entry.copyInto(record, entryOffset)

        "IDXT".toByteArray(ASCII).copyInto(record, idxtOffset)
        record.putU16(idxtOffset + 4, entryOffset)
        return record
    }

    private fun tagx(numControlBytes: Int, vararg tags: ByteArray): ByteArray {
        val out = ByteArray(12 + tags.size * 4)
        "TAGX".toByteArray(ASCII).copyInto(out, 0)
        out.putU32(4, out.size.toLong())
        out.putU32(8, numControlBytes.toLong())
        tags.forEachIndexed { index, bytes -> bytes.copyInto(out, 12 + index * 4) }
        return out
    }

    private fun tag(tag: Int, numValues: Int, mask: Int, end: Int): ByteArray =
        byteArrayOf(tag.toByte(), numValues.toByte(), mask.toByte(), end.toByte())

    /** Big-endian 7-bit groups; the final byte has its high bit set (MOBI varint). */
    private fun varLen(value: Int): ByteArray {
        require(value in 0..0x0FFFFFFF)
        val groups = mutableListOf(value and 0x7F)
        var rest = value ushr 7
        while (rest > 0) {
            groups.add(0, rest and 0x7F)
            rest = rest ushr 7
        }
        groups[groups.lastIndex] = groups.last() or 0x80
        return groups.map { it.toByte() }.toByteArray()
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

    private companion object {
        val ASCII = StandardCharsets.US_ASCII
    }
}
