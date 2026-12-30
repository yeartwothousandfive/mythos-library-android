package com.mythos.library.feature.reader.engine

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.Locale

/**
 * Native DRM-free MOBI6 / MOBI KF8 / AZW3 parser.
 *
 * Ported from the relevant parts of foliate-js's MOBI implementation (PDB record layout, PalmDOC /
 * HUFF-CDIC decompression, KF8 SKEL/FRAG/FDST reconstruction and INDX/NCX parsing) so the
 * resulting [BookContent] is plain JVM Kotlin and the Android app no longer needs a WebView.
 *
 * Section indices deliberately match foliate-js: every MOBI6 `<mbp:pagebreak>` yields one section,
 * and every KF8 SKEL entry (including empty ones) is kept in place.
 */
class MobiParser private constructor(
    private val raf: RandomAccessFile,
) : Closeable {
    private val recordOffsets: LongArray
    private val fileLength: Long = raf.length()
    private lateinit var headers: ParsedHeader
    private var startRecord = 0
    private var charset: Charset = Charsets.UTF_8
    private var fullText: ByteArray? = null
    private var huffDecompress: ((ByteArray) -> ByteArray)? = null

    // MOBI6 state
    private var mobi6Sections: List<Mobi6Section> = emptyList()
    private var mobi6Filepos: List<Pair<String, Int>> = emptyList()
    private val mobi6TextCache = HashMap<Int, String>()
    private var mobi6TextCacheChars = 0

    // KF8 state
    private var fdstTable: List<Pair<Int, Int>> = emptyList()
    private var kf8Sections: List<Kf8Section> = emptyList()
    private val kf8TextCache = HashMap<Int, String>()
    private var kf8TextCacheChars = 0
    private val kf8CssCache = HashMap<String, SimpleCss>()
    private val fragmentAnchorCache = HashMap<Long, String?>()
    private val fidSectionCache = HashMap<Int, Int>()

    @Volatile
    private var closed = false

    init {
        val pdbHeader = ByteArray(78)
        raf.seek(0)
        raf.readFully(pdbHeader)
        val numRecords = pdbHeader.u16(76)
        require(numRecords > 0) { "PDB has no records" }
        val table = ByteArray(numRecords * 8)
        raf.seek(78)
        raf.readFully(table)
        recordOffsets =
            LongArray(numRecords + 1) { i ->
                if (i < numRecords) table.u32(i * 8) else fileLength
            }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        raf.close()
    }

    fun read(): BookContent {
        val record0 = readAbsoluteRecord(0)
        var parsed = parseHeader(record0)
        headers = parsed
        startRecord = 0

        // Combo MOBI/KF8 files carry a second MOBI header at the EXTH boundary record.
        if (parsed.mobi.version < 8) {
            val boundary = parsed.exth.boundary
            if (boundary != null && boundary < 0xFFFFFFFFL) {
                val boundaryIndex = boundary.toInt()
                val boundaryRecord = runCatching { readAbsoluteRecord(boundaryIndex) }.getOrNull()
                val boundaryHeader = boundaryRecord?.let { runCatching { parseHeader(it) }.getOrNull() }
                if (boundaryHeader != null) {
                    parsed = boundaryHeader
                    headers = boundaryHeader
                    startRecord = boundaryIndex
                }
            }
        }

        charset = charsetFor(headers.mobi.encoding)
        if (headers.palmdoc.compression == 17480) setupHuffCdic()

        return if (headers.mobi.version >= 8) readKf8() else readMobi6()
    }

    // ---------------------------------------------------------------------------------------------
    // PDB records & text decompression
    // ---------------------------------------------------------------------------------------------

    @Synchronized
    private fun readAbsoluteRecord(index: Int): ByteArray {
        if (closed) throw IllegalStateException("MobiParser is closed")
        if (index !in 0 until recordOffsets.size - 1) {
            throw IndexOutOfBoundsException("PDB record $index out of bounds")
        }
        val start = recordOffsets[index]
        val end = recordOffsets[index + 1]
        require(start in 0..end && end <= fileLength) { "Invalid PDB record offsets for record $index" }
        val lengthLong = end - start
        require(lengthLong <= MAX_RECORD_BYTES) {
            "PDB record $index exceeds safety limit ($lengthLong bytes)"
        }
        val out = ByteArray(lengthLong.toInt())
        raf.seek(start)
        raf.readFully(out)
        return out
    }

    private fun mobiRecord(index: Int): ByteArray = readAbsoluteRecord(startRecord + index)

    @Synchronized
    private fun loadAllText(): ByteArray {
        fullText?.let { return it }
        val count = headers.palmdoc.numTextRecords
        val out = ByteArrayOutputStream()
        var totalBytes = 0L
        for (i in 0 until count) {
            val chunk = loadTextRecord(i)
            totalBytes += chunk.size.toLong()
            if (totalBytes > MAX_TOTAL_TEXT_BYTES) {
                error("MOBI text exceeds safety size limit ($MAX_TOTAL_TEXT_BYTES bytes)")
            }
            out.write(chunk)
        }
        val bytes = out.toByteArray()
        fullText = bytes
        return bytes
    }

    private fun loadTextRecord(index: Int): ByteArray {
        val record = mobiRecord(index + 1)
        val stripped = removeTrailingEntries(record)
        return when (headers.palmdoc.compression) {
            1 -> stripped
            2 -> decompressPalmDoc(stripped)
            17480 -> (huffDecompress ?: setupHuffCdic())(stripped)
            else -> error("Unsupported MOBI compression type ${headers.palmdoc.compression}")
        }
    }

    private fun removeTrailingEntries(input: ByteArray): ByteArray {
        var end = input.size
        val flags = headers.mobi.trailingFlags.toInt()
        val multiByte = (flags and 1) != 0
        val count = Integer.bitCount(flags ushr 1)
        repeat(count) {
            if (end <= 0) return ByteArray(0)
            val length = getVarLenFromEnd(input, end)
            if (length <= 0 || length > end) return if (end == input.size) input else input.copyOfRange(0, end)
            end -= length
        }
        if (multiByte && end > 0) {
            val length = (input[end - 1].toInt() and 0b11) + 1
            if (length <= end) end -= length
        }
        return if (end == input.size) input else input.copyOfRange(0, end)
    }

    private fun decompressPalmDoc(input: ByteArray): ByteArray {
        val initialCap = minOf(MAX_RECORD_BYTES.toLong(), maxOf(1024L, input.size.toLong() * 3L)).toInt()
        var out = ByteArray(initialCap)
        var outSize = 0

        fun ensure(extra: Int) {
            val neededLong = outSize.toLong() + extra.toLong()
            if (neededLong > MAX_RECORD_BYTES.toLong()) {
                error("PalmDOC record exceeded safety size limit ($MAX_RECORD_BYTES bytes)")
            }
            val needed = neededLong.toInt()
            if (needed <= out.size) return
            val doubled = out.size.toLong() * 2L
            val newSize = minOf(MAX_RECORD_BYTES.toLong(), maxOf(doubled, neededLong + 1024L)).toInt()
            out = out.copyOf(newSize)
        }

        fun put(value: Int) {
            ensure(1)
            out[outSize++] = (value and 0xFF).toByte()
        }
        var i = 0
        while (i < input.size) {
            val c = input[i++].toInt() and 0xFF
            when {
                c == 0 -> put(0)
                c <= 8 -> {
                    val n = minOf(c, input.size - i)
                    ensure(n)
                    System.arraycopy(input, i, out, outSize, n)
                    outSize += n
                    i += c // match foliate/Calibre behaviour even at truncated EOF
                }
                c <= 0x7F -> put(c)
                c <= 0xBF -> {
                    if (i >= input.size) break
                    val next = input[i++].toInt() and 0xFF
                    val pair = (c shl 8) or next
                    val distance = (pair and 0x3FFF) ushr 3
                    val length = (pair and 0x7) + 3
                    if (distance <= 0 || distance > outSize) break
                    repeat(length) { put(out[outSize - distance].toInt() and 0xFF) }
                }
                else -> {
                    put(32)
                    put(c xor 0x80)
                }
            }
        }
        return out.copyOf(outSize)
    }

    // ---------------------------------------------------------------------------------------------
    // HUFF/CDIC compression (compression type 17480)
    // ---------------------------------------------------------------------------------------------

    private data class HuffEntry(
        var value: ByteArray,
        var decompressed: Boolean,
    )

    private data class HuffCode(
        val found: Boolean,
        val codeLength: Int,
        val value: Int,
    )

    private fun setupHuffCdic(): (ByteArray) -> ByteArray {
        huffDecompress?.let { return it }
        val huffRecord = mobiRecord(headers.mobi.huffcdic.toInt())
        if (huffRecord.size < 16 || huffRecord.ascii(0, 4) != "HUFF") error("Invalid HUFF record")
        val offset1 = huffRecord.u32(8).toInt()
        val offset2 = huffRecord.u32(12).toInt()

        val table1 =
            Array(256) { i ->
                val offset = offset1 + i * 4
                require(offset >= 0 && offset + 4 <= huffRecord.size) { "Truncated HUFF table1" }
                val x = huffRecord.u32(offset)
                HuffCode(
                    found = (x and 0x80L) != 0L,
                    codeLength = (x and 0x1FL).toInt(),
                    value = (x ushr 8).toInt(),
                )
            }
        val table2 = arrayOfNulls<Pair<Long, Long>>(33)
        for (i in 0 until 32) {
            val offset = offset2 + i * 8
            require(offset >= 0 && offset + 8 <= huffRecord.size) { "Truncated HUFF table2" }
            table2[i + 1] = huffRecord.u32(offset) to huffRecord.u32(offset + 4)
        }

        val numHuffcdic = headers.mobi.numHuffcdic
        require(numHuffcdic in 1..recordOffsets.size) { "Invalid HUFF/CDIC record count $numHuffcdic" }
        val dictionary = ArrayList<HuffEntry>()
        for (i in 1 until numHuffcdic) {
            val record = mobiRecord(headers.mobi.huffcdic.toInt() + i)
            if (record.size < 16 || record.ascii(0, 4) != "CDIC") error("Invalid CDIC record")
            val length = record.u32(4).toInt()
            val numEntries = record.u32(8).toInt()
            val codeLength = record.u32(12).toInt()
            require(codeLength in 0..MAX_CDIC_CODE_LENGTH) { "Invalid CDIC codeLength $codeLength" }
            require(numEntries >= 0) { "Invalid CDIC numEntries $numEntries" }
            val requested = 1 shl codeLength
            val remaining = (numEntries - dictionary.size).coerceAtLeast(0)
            val capRemaining = (MAX_HUFF_DICT_ENTRIES - dictionary.size).coerceAtLeast(0)
            val n = minOf(requested, remaining, capRemaining)
            val data = record.copyOfRange(length.coerceIn(0, record.size), record.size)
            for (j in 0 until n) {
                if (j * 2 + 2 > data.size) break
                val offset = data.u16(j * 2)
                if (offset + 2 > data.size) break
                val x = data.u16(offset)
                val bytes = x and 0x7FFF
                val compressed = (x and 0x8000) != 0
                val a = (offset + 2).coerceAtMost(data.size)
                val b = (a + bytes).coerceAtMost(data.size)
                dictionary.add(HuffEntry(data.copyOfRange(a, b), compressed))
            }
        }

        fun decompress(
            bytes: ByteArray,
            depth: Int,
            visiting: HashSet<Int>,
        ): ByteArray {
            if (depth > MAX_HUFF_DEPTH) error("HUFF decompression exceeded max recursion depth")
            val out = ByteArrayOutputStream(minOf(MAX_HUFF_OUTPUT_BYTES, bytes.size * 2))
            val bitLength = bytes.size * 8
            var i = 0
            var iterations = 0
            while (i < bitLength && iterations++ < 10_000_000) {
                val bits = read32Bits(bytes, i)
                val base = table1[(bits ushr 24).toInt() and 0xFF]
                var codeLength = base.codeLength
                var value = base.value
                if (!base.found) {
                    if (codeLength <= 0) codeLength = 1
                    while (codeLength < 32) {
                        val threshold = table2[codeLength]?.first ?: Long.MAX_VALUE
                        val prefix = bits ushr (32 - codeLength)
                        if (prefix < threshold) codeLength++ else break
                    }
                    if (codeLength >= 32) break
                    val entry = table2[codeLength] ?: break
                    value = entry.second.toInt()
                }
                i += codeLength
                if (i > bitLength) break
                if (codeLength <= 0 || codeLength > 32) break
                val code = value - (bits ushr (32 - codeLength)).toInt()
                val entry = dictionary.getOrNull(code) ?: break
                var result = entry.value
                if (!entry.decompressed) {
                    if (!visiting.add(code)) error("Cyclic HUFF dictionary entry $code")
                    try {
                        result = decompress(result, depth + 1, visiting)
                    } finally {
                        visiting.remove(code)
                    }
                    dictionary[code] = HuffEntry(result, true)
                }
                if (out.size().toLong() + result.size.toLong() > MAX_HUFF_OUTPUT_BYTES.toLong()) {
                    error("HUFF decompression exceeded safety size limit ($MAX_HUFF_OUTPUT_BYTES bytes)")
                }
                out.write(result)
            }
            return out.toByteArray()
        }

        val fn: (ByteArray) -> ByteArray = { decompress(it, 0, HashSet()) }
        huffDecompress = fn
        return fn
    }

    private fun read32Bits(
        bytes: ByteArray,
        from: Int,
    ): Long {
        val startByte = from ushr 3
        val end = from + 32
        val endByte = end ushr 3
        var bits = 0L
        for (i in startByte..endByte) {
            val b = if (i in bytes.indices) (bytes[i].toLong() and 0xFFL) else 0L
            bits = (bits shl 8) or b
        }
        return (bits ushr (8 - (end and 7))) and 0xFFFFFFFFL
    }

    // ---------------------------------------------------------------------------------------------
    // INDX / TAGX index records (SKEL, FRAG, NCX, guide)
    // ---------------------------------------------------------------------------------------------

    private data class IndexEntry(
        val name: String,
        val tagMap: Map<Int, List<Int>>,
    )

    private data class IndexData(
        val table: List<IndexEntry>,
        val cncx: Map<Int, String>,
    )

    private fun getIndexData(indxIndex: Int): IndexData {
        val header = mobiRecord(indxIndex)
        if (header.size < 56 || header.ascii(0, 4) != "INDX") error("Invalid INDX record at $indxIndex")
        val indxLength = header.u32(4).toInt()
        val numRecords = header.u32(24).toInt()
        val encoding = header.u32(28).toInt()
        val numCncx = header.u32(52).toInt()
        require(numRecords >= 0 && numCncx >= 0) { "Invalid INDX counts (records=$numRecords, cncx=$numCncx)" }
        val decoder = charsetFor(encoding)

        if (indxLength !in 16..header.size) error("Invalid INDX length")
        val tagxBuffer = header.copyOfRange(indxLength, header.size)
        if (tagxBuffer.size < 12 || tagxBuffer.ascii(0, 4) != "TAGX") error("Invalid TAGX section")
        val tagxLength = tagxBuffer.u32(4).toInt()
        val numControlBytes = tagxBuffer.u32(8).toInt()
        if (tagxLength !in 12..tagxBuffer.size || numControlBytes < 0) {
            error("Invalid TAGX bounds (length=$tagxLength, buffer=${tagxBuffer.size}, control=$numControlBytes)")
        }
        val numTags = ((tagxLength - 12) / 4).coerceAtMost(MAX_TAGX_TAGS)
        val tagTable = ArrayList<ByteArray>(numTags)
        for (i in 0 until numTags) {
            val start = 12 + i * 4
            if (start + 4 > tagxBuffer.size) break
            tagTable.add(tagxBuffer.copyOfRange(start, start + 4))
        }

        val cncx = HashMap<Int, String>()
        var cncxRecordOffset = 0
        for (i in 0 until numCncx) {
            val record = mobiRecord(indxIndex + numRecords + i + 1)
            var pos = 0
            while (pos < record.size) {
                val index = pos
                val (value, length) = getVarLen(record, pos)
                pos += length
                if (value < 0 || pos + value > record.size) break
                val result = record.copyOfRange(pos, pos + value)
                pos += value
                cncx[cncxRecordOffset + index] = String(result, decoder)
            }
            cncxRecordOffset += 0x10000
        }

        val table = ArrayList<IndexEntry>()
        for (i in 0 until numRecords) {
            val record = mobiRecord(indxIndex + 1 + i)
            if (record.size < 28 || record.ascii(0, 4) != "INDX") error("Invalid INDX entry record")
            val recordNumRecords = record.u32(24).toInt()
            val recordIdxt = record.u32(20).toInt()
            if (recordNumRecords < 0 || recordIdxt < 0) error("Invalid INDX entry table offsets")
            for (j in 0 until recordNumRecords) {
                val offsetOffset = recordIdxt + 4 + 2 * j
                if (offsetOffset + 2 > record.size) break
                val offset = record.u16(offsetOffset)
                if (offset >= record.size) continue
                val nameLength = record.u8(offset)
                val nameEnd = (offset + 1 + nameLength).coerceAtMost(record.size)
                val name = String(record, offset + 1, nameEnd - (offset + 1), Charsets.UTF_8)
                val startPos = offset + 1 + nameLength
                val tags = ArrayList<TagValue>()

                var controlByteIndex = 0
                var pos = startPos + numControlBytes
                for (tagBytes in tagTable) {
                    val tag = tagBytes[0].toInt() and 0xFF
                    val numValues = tagBytes[1].toInt() and 0xFF
                    val mask = tagBytes[2].toInt() and 0xFF
                    val end = tagBytes[3].toInt() and 0xFF
                    if ((end and 1) != 0) {
                        controlByteIndex++
                        continue
                    }
                    val controlOffset = startPos + controlByteIndex
                    val control = if (controlOffset in record.indices) record.u8(controlOffset) else 0
                    val value = control and mask
                    if (value == mask) {
                        if (Integer.bitCount(mask) > 1) {
                            val (byteCount, length) = getVarLen(record, pos)
                            tags.add(TagValue(tag, null, byteCount, numValues))
                            pos += length
                        } else {
                            tags.add(TagValue(tag, 1, null, numValues))
                        }
                    } else {
                        tags.add(TagValue(tag, value ushr countUnsetEnd(mask), null, numValues))
                    }
                }

                val tagMap = HashMap<Int, List<Int>>()
                for (tag in tags) {
                    val values = ArrayList<Int>()
                    if (tag.valueCount != null) {
                        val total = tag.valueCount * tag.numValues
                        for (k in 0 until total) {
                            if (pos >= record.size) break
                            val (value, length) = getVarLen(record, pos)
                            if (length <= 0) break
                            values.add(value)
                            pos += length
                        }
                    } else {
                        var consumed = 0
                        val target = tag.valueBytes ?: 0
                        while (consumed < target && pos < record.size) {
                            val (value, length) = getVarLen(record, pos)
                            if (length <= 0) break
                            values.add(value)
                            pos += length
                            consumed += length
                        }
                    }
                    tagMap[tag.tag] = values
                }
                table.add(IndexEntry(name, tagMap))
            }
        }
        return IndexData(table, cncx)
    }

    private data class TagValue(
        val tag: Int,
        val valueCount: Int?,
        val valueBytes: Int?,
        val numValues: Int,
    )

    private fun getVarLen(
        bytes: ByteArray,
        start: Int,
    ): Pair<Int, Int> {
        var value = 0
        var length = 0
        for (i in start until minOf(start + 4, bytes.size)) {
            val b = bytes[i].toInt() and 0xFF
            value = (value shl 7) or (b and 0x7F)
            length++
            if ((b and 0x80) != 0) break
        }
        return value to length
    }

    private fun getVarLenFromEnd(
        bytes: ByteArray,
        end: Int = bytes.size,
    ): Int {
        var value = 0
        for (i in maxOf(0, end - 4) until end) {
            val b = bytes[i].toInt() and 0xFF
            if ((b and 0x80) != 0) value = 0
            value = (value shl 7) or (b and 0x7F)
        }
        return value
    }

    private fun countUnsetEnd(x: Int): Int {
        if (x == 0) return 0
        var value = x
        var count = 0
        while ((value and 1) == 0 && count < 32) {
            value = value ushr 1
            count++
        }
        return count
    }

    // ---------------------------------------------------------------------------------------------
    // MOBI6
    // ---------------------------------------------------------------------------------------------

    private data class Mobi6Section(
        val start: Int,
        val end: Int,
    )

    private fun readMobi6(): BookContent {
        val full = loadAllText()
        // ISO-8859-1 makes one char == one byte, preserving MOBI's byte offsets.
        val latin = String(full, Charsets.ISO_8859_1)
        val boundaries = ArrayList<Int>()
        boundaries.add(0)
        for (match in PAGEBREAK_REGEX.findAll(latin)) boundaries.add(match.range.first)
        mobi6Sections =
            boundaries.mapIndexed { index, start ->
                val end = boundaries.getOrNull(index + 1) ?: full.size
                Mobi6Section(start, end)
            }

        val seenFilepos = LinkedHashMap<String, Int>()
        for (match in FILEPOS_REGEX.findAll(latin)) {
            val text = match.groupValues[1]
            if (!seenFilepos.containsKey(text)) {
                seenFilepos[text] = text.toIntOrNull() ?: 0
            }
        }
        mobi6Filepos = seenFilepos.entries.map { it.key to it.value }.sortedBy { it.second }

        fun sectionForNumber(number: Int): Int {
            val index = mobi6Sections.indexOfFirst { it.end > number }
            return if (index >= 0) index else mobi6Sections.lastIndex.coerceAtLeast(0)
        }

        fun resolveLinkFor(chapterIndex: Int): (String) -> String? =
            { rawHref ->
                val href = rawHref.trim()
                when {
                    href.startsWith("filepos:") -> {
                        val filepos = href.removePrefix("filepos:")
                        val number = filepos.toIntOrNull()
                        if (number == null) {
                            null
                        } else {
                            BookContent.internalLink(sectionForNumber(number), "filepos$filepos")
                        }
                    }
                    href.startsWith(
                        "#",
                    ) -> BookContent.internalLink(chapterIndex, ParserUtils.urlDecode(href.substring(1)))
                    ParserUtils.isExternalHref(href) && ParserUtils.isWebHref(href) -> href
                    else -> null
                }
            }

        val chapters =
            mobi6Sections.mapIndexed { index, _ ->
                val markup = loadMobi6Text(index)
                val doc = HtmlBlockParser.parseDocument(markup, xhtml = false)
                val css = ParserUtils.collectInlineStyleCss(doc)
                val parser =
                    HtmlBlockParser(
                        resolveLink = resolveLinkFor(index),
                        resolveImage = { src -> resolveMobiImage(src) },
                        css = css,
                        trackPaths = false,
                    )
                val blocks = parser.parse(doc)
                Chapter(
                    index = index,
                    href = "mobi6-section-$index",
                    blocks = blocks,
                    title = chapterTitleFrom(blocks),
                )
            }

        val toc = runCatching { readMobi6Toc { number -> sectionForNumber(number) } }.getOrNull() ?: emptyList()
        mobi6TextCache.clear()
        mobi6TextCacheChars = 0
        fullText = null
        val title = headers.title?.takeIf { it.isNotBlank() }
        return BookContent(
            title = title,
            format = BookFormat.MOBI,
            chapters = chapters,
            toc = toc,
            resources = ResourceLoader { key -> loadResourceKey(key) },
        )
    }

    private fun loadMobi6Text(sectionIndex: Int): String {
        mobi6TextCache[sectionIndex]?.let { return it }
        val section = mobi6Sections[sectionIndex]
        val full = loadAllText()
        val start = section.start.coerceIn(0, full.size)
        val end = section.end.coerceIn(start, full.size)
        if (end - start > MAX_SECTION_BYTES) {
            error("MOBI6 section $sectionIndex exceeds safety size limit ($MAX_SECTION_BYTES bytes)")
        }
        val inserts = mobi6Filepos.filter { it.second in start until end }
        val raw = full.copyOfRange(start, end)
        val withAnchors =
            if (inserts.isEmpty()) {
                raw
            } else {
                val out = ByteArrayOutputStream(raw.size + inserts.size * 32)
                var cursor = 0
                for ((filepos, number) in inserts) {
                    val offset = (number - start).coerceIn(0, raw.size)
                    if (offset > cursor) out.write(raw, cursor, offset - cursor)
                    out.write("<a id=\"filepos$filepos\"></a>".toByteArray(Charsets.UTF_8))
                    cursor = offset
                }
                if (cursor < raw.size) out.write(raw, cursor, raw.size - cursor)
                out.toByteArray()
            }
        val decoded = String(withAnchors, charset)
        val text = PAGEBREAK_REGEX.replace(decoded, "")
        if (text.length <= MAX_TEXT_CACHE_CHARS) {
            if (mobi6TextCacheChars + text.length > MAX_TEXT_CACHE_CHARS) {
                mobi6TextCache.clear()
                mobi6TextCacheChars = 0
            }
            mobi6TextCache[sectionIndex] = text
            mobi6TextCacheChars += text.length
        }
        return text
    }

    private fun readMobi6Toc(sectionForNumber: (Int) -> Int): List<TocEntry> {
        if (mobi6Sections.isEmpty()) return emptyList()
        val firstDoc = HtmlBlockParser.parseDocument(loadMobi6Text(0), xhtml = false)
        val tocReference =
            firstDoc.getElementsByTag("reference").firstOrNull { ref ->
                ref
                    .attr("type")
                    .lowercase(Locale.ROOT)
                    .split(' ', '\t', '\n')
                    .any { "toc" in it }
            } ?: return emptyList()
        val rawTarget =
            tocReference.attr("filepos").ifBlank {
                tocReference.attr("href").removePrefix("filepos:")
            }
        val targetNumber = rawTarget.toIntOrNull() ?: return emptyList()
        val tocSection = sectionForNumber(targetNumber)
        val tocDoc = HtmlBlockParser.parseDocument(loadMobi6Text(tocSection), xhtml = false)
        val links = tocDoc.getElementsByTag("a").filter { it.hasAttr("filepos") }
        if (links.isEmpty()) return emptyList()

        val out = ArrayList<TocEntry>()
        var lastLevel = 0
        var lastIndent = 0.0
        val lastLevelOfIndent = HashMap<Double, Int>()
        for (a in links) {
            val label = a.text().trim()
            val filepos = a.attr("filepos")
            val number = filepos.toIntOrNull() ?: continue
            if (label.isEmpty()) continue
            val indent = indentOf(a)
            val level =
                when {
                    indent > lastIndent -> lastLevel + 1
                    indent == lastIndent -> lastLevel
                    else -> lastLevelOfIndent[indent] ?: maxOf(0, lastLevel - 1)
                }
            lastLevelOfIndent[indent] = level
            lastLevel = level
            lastIndent = indent
            out.add(
                TocEntry(
                    label = unescapeHtml(label),
                    chapter = sectionForNumber(number),
                    anchor = "filepos$filepos",
                    depth = level,
                ),
            )
        }
        return out
    }

    private fun indentOf(el: Element): Double {
        var x = 0.0
        var parent = el.parent()
        while (parent != null) {
            when (HtmlBlockParser.localName(parent)) {
                "p" -> x += 1.5
                "blockquote" -> x += 2.0
            }
            parent = parent.parent()
        }
        return x
    }

    // ---------------------------------------------------------------------------------------------
    // KF8 / AZW3
    // ---------------------------------------------------------------------------------------------

    private data class SkelEntry(
        val index: Int,
        val numFrag: Int,
        val offset: Int,
        val length: Int,
    )

    private data class FragEntry(
        val insertOffset: Int,
        val index: Int,
        val offset: Int,
        val length: Int,
    )

    private data class Kf8Section(
        val skel: SkelEntry,
        val frags: List<FragEntry>,
        val length: Int,
    )

    private fun readKf8(): BookContent {
        val kf8 = headers.kf8 ?: error("Missing KF8 header")

        val fdstRecord = runCatching { mobiRecord(kf8.fdst.toInt()) }.getOrNull()
        if (fdstRecord != null && fdstRecord.size >= 12 && fdstRecord.ascii(0, 4) == "FDST") {
            val numEntries = fdstRecord.u32(8).toInt()
            fdstTable =
                (0 until numEntries).mapNotNull { i ->
                    val offset = 12 + i * 8
                    if (offset + 8 > fdstRecord.size) {
                        null
                    } else {
                        fdstRecord.u32(offset).toInt() to fdstRecord.u32(offset + 4).toInt()
                    }
                }
        }

        val skelData = getIndexData(kf8.skel.toInt())
        val skelTable =
            skelData.table.mapIndexed { index, entry ->
                val offsetPair = entry.tagMap[6]
                SkelEntry(
                    index = index,
                    numFrag = entry.tagMap[1]?.firstOrNull() ?: 0,
                    offset = offsetPair?.getOrNull(0) ?: 0,
                    length = offsetPair?.getOrNull(1) ?: 0,
                )
            }
        val fragData = getIndexData(kf8.frag.toInt())
        val fragTable =
            fragData.table.map { entry ->
                val lengthPair = entry.tagMap[6]
                FragEntry(
                    insertOffset = entry.name.toIntOrNull() ?: 0,
                    index = entry.tagMap[4]?.firstOrNull() ?: 0,
                    offset = lengthPair?.getOrNull(0) ?: 0,
                    length = lengthPair?.getOrNull(1) ?: 0,
                )
            }

        kf8Sections =
            buildList {
                var previousFragEnd = 0
                for (skel in skelTable) {
                    val fragStart = previousFragEnd
                    val fragEnd = fragStart + skel.numFrag
                    val frags =
                        if (fragStart < fragTable.size && fragEnd > fragStart) {
                            fragTable.subList(
                                fragStart.coerceAtMost(fragTable.size),
                                fragEnd.coerceAtMost(fragTable.size),
                            )
                        } else {
                            emptyList()
                        }
                    previousFragEnd = fragEnd
                    val length = skel.length + frags.sumOf { it.length }
                    add(Kf8Section(skel, frags, length))
                }
            }

        val chapters =
            kf8Sections.mapIndexed { index, _ ->
                val markup = loadKf8Text(index)
                if (markup.isBlank()) {
                    Chapter(index = index, href = "kf8-section-$index", blocks = emptyList(), title = null)
                } else {
                    val doc = HtmlBlockParser.parseDocument(markup, xhtml = true)
                    val css = collectKf8Css(doc)
                    val parser =
                        HtmlBlockParser(
                            resolveLink = { href -> resolveKf8Href(href, index) },
                            resolveImage = { src -> resolveMobiImage(src) },
                            css = css,
                            trackPaths = false,
                            extraAnchorAttrs = listOf("aid"),
                        )
                    val blocks = parser.parse(doc)
                    Chapter(
                        index = index,
                        href = "kf8-section-$index",
                        blocks = blocks,
                        title = chapterTitleFrom(blocks),
                    )
                }
            }

        val toc = runCatching { readKf8Toc() }.getOrNull() ?: emptyList()
        kf8TextCache.clear()
        kf8TextCacheChars = 0
        if (fdstTable.isEmpty()) fullText = null
        val title = headers.title?.takeIf { it.isNotBlank() }
        return BookContent(
            title = title,
            format = BookFormat.AZW3,
            chapters = chapters,
            toc = toc,
            resources = ResourceLoader { key -> loadResourceKey(key) },
        )
    }

    private fun loadKf8Text(sectionIndex: Int): String {
        kf8TextCache[sectionIndex]?.let { return it }
        val section = kf8Sections[sectionIndex]
        if (section.length < 0 ||
            section.length > MAX_SECTION_BYTES ||
            section.skel.length < 0 ||
            section.skel.length > MAX_SECTION_BYTES
        ) {
            error("KF8 section $sectionIndex exceeds safety size limit ($MAX_SECTION_BYTES bytes)")
        }
        val raw = loadRaw(section.skel.offset, section.skel.offset + section.length)
        val initialLen = section.skel.length.coerceIn(0, raw.size)
        if (section.frags.isEmpty()) {
            val text = String(raw, 0, initialLen, charset)
            cacheKf8Text(sectionIndex, text)
            return text
        }
        var totalFragLen = 0L
        for (frag in section.frags) {
            if (frag.length < 0) continue
            val fragStart = (section.skel.length + frag.offset).coerceIn(0, raw.size)
            val fragEnd =
                (fragStart.toLong() + frag.length.toLong())
                    .coerceIn(
                        fragStart.toLong(),
                        raw.size.toLong(),
                    ).toInt()
            totalFragLen += (fragEnd - fragStart).toLong()
            if (initialLen.toLong() + totalFragLen > MAX_SECTION_BYTES.toLong()) {
                error("KF8 section $sectionIndex fragment expansion exceeds safety limit ($MAX_SECTION_BYTES bytes)")
            }
        }
        val buf = ByteArray((initialLen.toLong() + totalFragLen).toInt())
        System.arraycopy(raw, 0, buf, 0, initialLen)
        var currentSize = initialLen
        for (frag in section.frags) {
            if (frag.length <= 0) continue
            val insertOffset = (frag.insertOffset - section.skel.offset).coerceIn(0, currentSize)
            val fragStart = (section.skel.length + frag.offset).coerceIn(0, raw.size)
            val fragLen =
                (fragStart.toLong() + frag.length.toLong()).coerceIn(fragStart.toLong(), raw.size.toLong()).toInt() -
                    fragStart
            if (fragLen > 0) {
                System.arraycopy(buf, insertOffset, buf, insertOffset + fragLen, currentSize - insertOffset)
                System.arraycopy(raw, fragStart, buf, insertOffset, fragLen)
                currentSize += fragLen
            }
        }
        val text = String(buf, 0, currentSize, charset)
        cacheKf8Text(sectionIndex, text)
        return text
    }

    private fun cacheKf8Text(
        sectionIndex: Int,
        text: String,
    ) {
        if (text.length > MAX_TEXT_CACHE_CHARS) return
        if (kf8TextCacheChars + text.length > MAX_TEXT_CACHE_CHARS) {
            kf8TextCache.clear()
            kf8TextCacheChars = 0
        }
        kf8TextCache[sectionIndex] = text
        kf8TextCacheChars += text.length
    }

    private fun loadRaw(
        start: Int,
        end: Int,
    ): ByteArray {
        val full = loadAllText()
        val from = start.coerceIn(0, full.size)
        val to = end.coerceIn(from, full.size)
        return full.copyOfRange(from, to)
    }

    private fun getIndexDataSafe(index: Int): IndexData? = runCatching { getIndexData(index) }.getOrNull()

    private fun readKf8Toc(): List<TocEntry> {
        val ncxIndex = headers.mobi.indx
        if (ncxIndex < 0 || ncxIndex >= 0xFFFFFFFFL) return emptyList()
        val data = getIndexDataSafe(ncxIndex.toInt()) ?: return emptyList()

        data class NcxItem(
            val index: Int,
            val label: String,
            val pos: List<Int>?,
            val headingLevel: Int,
            val parent: Int?,
        )
        val items =
            data.table.mapIndexed { index, entry ->
                val labelIndex = entry.tagMap[3]?.firstOrNull()
                NcxItem(
                    index = index,
                    label = labelIndex?.let { data.cncx[it] }.orEmpty(),
                    pos = entry.tagMap[6],
                    headingLevel = entry.tagMap[4]?.firstOrNull() ?: 0,
                    parent = entry.tagMap[21]?.firstOrNull(),
                )
            }
        val childrenByParent = items.filter { it.parent != null }.groupBy { it.parent!! }
        val roots = items.filter { it.headingLevel == 0 }.ifEmpty { items.filter { it.parent == null } }
        val out = ArrayList<TocEntry>()
        val visited = HashSet<Int>()

        fun walk(
            item: NcxItem,
            depth: Int,
        ) {
            if (depth >= MAX_TOC_DEPTH || !visited.add(item.index)) return
            val pos = item.pos
            val fid = pos?.getOrNull(0)
            val off = pos?.getOrNull(1) ?: 0
            if (fid != null) {
                val section = findIndexByFid(fid)
                if (section >= 0) {
                    val label = unescapeHtml(item.label).trim()
                    if (label.isNotEmpty()) {
                        val anchor = resolvePosAnchor(fid, off)
                        out.add(TocEntry(label, section, anchor, depth))
                    }
                }
            }
            childrenByParent[item.index]?.forEach { walk(it, depth + 1) }
        }
        roots.forEach { walk(it, 0) }
        return out
    }

    private fun collectKf8Css(doc: Document): SimpleCss {
        var css = ParserUtils.collectInlineStyleCss(doc)
        for (link in doc.getElementsByTag("link")) {
            if (!link.attr("rel").contains("stylesheet", ignoreCase = true)) continue
            val href = link.attr("href")
            if (!href.startsWith("kindle:flow:")) continue
            val flowCss =
                kf8CssCache.getOrPut(href) {
                    val bytes = loadFlowFromUri(href)
                    if (bytes == null) SimpleCss.EMPTY else SimpleCss.parse(String(bytes, charset))
                }
            css += flowCss
        }
        return css
    }

    private fun resolveKf8Href(
        rawHref: String,
        currentChapter: Int,
    ): String? {
        val href = rawHref.trim()
        if (href.startsWith("kindle:pos:")) {
            val match = KINDLE_POS_REGEX.find(href) ?: return null
            val fid = parseBase32(match.groupValues[1]) ?: return null
            val off = parseBase32(match.groupValues[2]) ?: return null
            val section = findIndexByFid(fid)
            if (section < 0) return null
            val anchor = resolvePosAnchor(fid, off)
            return BookContent.internalLink(section, anchor)
        }
        if (href.startsWith("#")) {
            return BookContent.internalLink(currentChapter, ParserUtils.urlDecode(href.substring(1)))
        }
        if (ParserUtils.isExternalHref(href) && ParserUtils.isWebHref(href)) return href
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Shared MOBI / KF8 helpers
    // ---------------------------------------------------------------------------------------------

    private fun resolveMobiImage(rawSrc: String): String? {
        val src = rawSrc.trim()
        if (src.isEmpty()) return null
        if (src.startsWith("kindle:embed:")) {
            val idText = src.removePrefix("kindle:embed:").substringBefore('?')
            val id = parseBase32(idText) ?: return null
            return "mobi-res:${id - 1}"
        }
        if (src.startsWith("kindle:flow:")) {
            val id = parseBase32(src.removePrefix("kindle:flow:").substringBefore('?')) ?: return null
            val bytes = loadFlowFromBytes(id) ?: return null
            val mime = src.substringAfter("?mime=", "").lowercase(Locale.ROOT)
            if (mime == "image/svg+xml" || (bytes.size >= 5 && bytes.ascii(0, 5).lowercase(Locale.ROOT) == "<svg ")) {
                // SVG wrappers in KF8 usually wrap a raster <image xlink:href="kindle:embed:...">.
                val text = String(bytes, charset)
                val embedded = KINDLE_EMBED_HREF_REGEX.find(text)?.groupValues?.get(1) ?: return null
                return resolveMobiImage(embedded)
            }
            return "mobi-flow:$id"
        }
        if (src.startsWith("recindex:")) {
            val id = src.removePrefix("recindex:").toIntOrNull() ?: return null
            return "mobi-res:${id - 1}"
        }
        return null
    }

    @Synchronized
    private fun loadResourceKey(key: String): ByteArray? {
        if (closed) return null
        return when {
            key.startsWith("mobi-res:") -> {
                val index = key.removePrefix("mobi-res:").toIntOrNull()
                if (index == null || index < 0) {
                    null
                } else {
                    runCatching {
                        val recordIndex = headers.mobi.resourceStart.toInt() + index
                        readAbsoluteRecord(recordIndex)
                    }.getOrNull()
                }
            }
            key.startsWith("mobi-flow:") -> {
                val id = key.removePrefix("mobi-flow:").toIntOrNull() ?: return null
                runCatching { loadFlowFromBytes(id) }.getOrNull()
            }
            else -> null
        }
    }

    private fun loadFlowFromUri(uri: String): ByteArray? {
        if (!uri.startsWith("kindle:flow:")) return null
        val id = parseBase32(uri.removePrefix("kindle:flow:").substringBefore('?')) ?: return null
        return loadFlowFromBytes(id)
    }

    private fun loadFlowFromBytes(id: Int): ByteArray? {
        val range = fdstTable.getOrNull(id) ?: return null
        return loadRaw(range.first, range.second)
    }

    private fun findIndexByFid(fid: Int): Int {
        fidSectionCache[fid]?.let { return it }
        val index = kf8Sections.indexOfFirst { section -> section.frags.any { it.index == fid } }
        if (index >= 0) fidSectionCache[fid] = index
        return index
    }

    private fun resolvePosAnchor(
        fid: Int,
        off: Int,
    ): String? {
        val key = (fid.toLong() shl 32) or (off.toLong() and 0xFFFFFFFFL)
        if (fragmentAnchorCache.containsKey(key)) return fragmentAnchorCache[key]
        val sectionIndex = findIndexByFid(fid)
        if (sectionIndex < 0) {
            fragmentAnchorCache[key] = null
            return null
        }
        val section = kf8Sections[sectionIndex]
        val frag = section.frags.firstOrNull { it.index == fid }
        if (frag == null) {
            fragmentAnchorCache[key] = null
            return null
        }
        val fragRawStart = section.skel.offset + section.skel.length + frag.offset
        val raw = loadRaw(fragRawStart, fragRawStart + frag.length)
        val start = off.coerceIn(0, raw.size)
        val text = String(raw, start, raw.size - start, charset)
        val match = FRAGMENT_ANCHOR_REGEX.find(text)
        val anchor = match?.groupValues?.get(2)
        fragmentAnchorCache[key] = anchor
        return anchor
    }

    private fun parseBase32(text: String): Int? {
        if (text.isEmpty()) return null
        var out = 0L
        for (ch in text) {
            val digit =
                when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'z' -> ch - 'a' + 10
                    in 'A'..'Z' -> ch - 'A' + 10
                    else -> return null
                }
            out = out * 32 + digit
            if (out > Int.MAX_VALUE) return null
        }
        return out.toInt()
    }

    private fun chapterTitleFrom(blocks: List<Block>): String? =
        blocks
            .asSequence()
            .filterIsInstance<Block.Text>()
            .firstOrNull { it.role == TextRole.HEADING && it.text.text.isNotBlank() }
            ?.text
            ?.text
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    // ---------------------------------------------------------------------------------------------
    // Binary header parsing
    // ---------------------------------------------------------------------------------------------

    private data class ParsedHeader(
        val palmdoc: PalmDoc,
        val mobi: MobiFields,
        val exth: ExthFields,
        val kf8: Kf8Fields?,
        val title: String?,
    )

    private data class PalmDoc(
        val compression: Int,
        val numTextRecords: Int,
    )

    private data class MobiFields(
        val encoding: Int,
        val version: Int,
        val resourceStart: Long,
        val huffcdic: Long,
        val numHuffcdic: Int,
        val trailingFlags: Long,
        val indx: Long,
    )

    private data class ExthFields(
        val boundary: Long?,
        val title: String?,
    )

    private data class Kf8Fields(
        val fdst: Long,
        val frag: Long,
        val skel: Long,
    )

    private fun parseHeader(buf: ByteArray): ParsedHeader {
        if (buf.size < 132 || buf.ascii(16, 4) != "MOBI") error("Missing or truncated MOBI header")
        val compression = buf.u16(0)
        val numTextRecords = buf.u16(8)
        val encoding = buf.u32(28).toInt()
        val version = buf.u32(36).toInt()
        val titleOffset = buf.u32(84)
        val titleLength = buf.u32(88)
        val resourceStart = buf.u32(108)
        val huffcdic = buf.u32(112)
        val numHuffcdic = buf.u32(116).toInt()
        val exthFlag = buf.u32(128)
        val trailingFlags = if (buf.size >= 244) buf.u32(240) else 0L
        val indx = if (buf.size >= 248) buf.u32(244) else 0xFFFFFFFFL
        val mobiLength = buf.u32(20)
        if (mobiLength > buf.size.toLong()) error("Invalid MOBI header length ($mobiLength)")

        val exth =
            if ((exthFlag and 0x40L) != 0L) {
                parseExth(buf, (16L + mobiLength).toInt(), encoding)
            } else {
                ExthFields(null, null)
            }
        val rawTitle =
            if (titleOffset >= 0 && titleLength > 0) {
                val from = titleOffset.coerceAtMost(buf.size.toLong()).toInt()
                val to = (titleOffset + titleLength).coerceIn(from.toLong(), buf.size.toLong()).toInt()
                String(buf, from, to - from, charsetFor(encoding)).trim()
            } else {
                null
            }
        val title = exth.title ?: rawTitle?.takeIf { it.isNotEmpty() }?.let(::unescapeHtml)

        val kf8 =
            if (version >= 8) {
                if (buf.size < 256) error("Truncated KF8 header (${buf.size} bytes)")
                Kf8Fields(
                    fdst = buf.u32(192),
                    frag = buf.u32(248),
                    skel = buf.u32(252),
                )
            } else {
                null
            }

        return ParsedHeader(
            palmdoc = PalmDoc(compression, numTextRecords),
            mobi =
                MobiFields(
                    encoding = encoding,
                    version = version,
                    resourceStart = resourceStart,
                    huffcdic = huffcdic,
                    numHuffcdic = numHuffcdic,
                    trailingFlags = trailingFlags,
                    indx = indx,
                ),
            exth = exth,
            kf8 = kf8,
            title = title,
        )
    }

    private fun parseExth(
        buf: ByteArray,
        offset: Int,
        encoding: Int,
    ): ExthFields {
        if (offset < 0 || offset + 12 > buf.size || buf.ascii(offset, 4) != "EXTH") {
            return ExthFields(null, null)
        }
        val count = buf.u32(offset + 8).toInt()
        val decoder = charsetFor(encoding)
        var boundary: Long? = null
        var title: String? = null
        var pos = offset + 12
        var index = 0
        while (index < count && pos + 8 <= buf.size) {
            val type = buf.u32(pos).toInt()
            val length = buf.u32(pos + 4).toInt()
            if (length < 8 || pos + length > buf.size) break
            val dataStart = pos + 8
            val dataLength = length - 8
            when (type) {
                121 -> if (dataLength >= 4) boundary = buf.u32(dataStart)
                503 -> title = String(buf, dataStart, dataLength, decoder)
            }
            pos += length
            index++
        }
        return ExthFields(boundary, title)
    }

    private fun charsetFor(encoding: Int): Charset =
        when (encoding) {
            1252 -> runCatching { charset("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
            65001 -> Charsets.UTF_8
            else -> runCatching { Charset.forName("cp$encoding") }.getOrDefault(Charsets.UTF_8)
        }

    private fun unescapeHtml(value: String): String =
        runCatching { Parser.unescapeEntities(value, false) }.getOrDefault(value)

    // ---------------------------------------------------------------------------------------------
    // Byte helpers
    // ---------------------------------------------------------------------------------------------

    private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

    private fun ByteArray.u16(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)

    private fun ByteArray.u32(offset: Int): Long =
        (u8(offset).toLong() shl 24) or
            (u8(offset + 1).toLong() shl 16) or
            (u8(offset + 2).toLong() shl 8) or
            u8(offset + 3).toLong()

    private fun ByteArray.ascii(
        offset: Int,
        length: Int,
    ): String = if (offset < 0 || offset + length > size) "" else String(this, offset, length, Charsets.US_ASCII)

    companion object {
        internal const val MAX_RECORD_BYTES = 16 * 1024 * 1024
        internal const val MAX_TOTAL_TEXT_BYTES = 64L * 1024 * 1024
        internal const val MAX_SECTION_BYTES = 16 * 1024 * 1024
        private const val MAX_HUFF_OUTPUT_BYTES = 16 * 1024 * 1024
        private const val MAX_HUFF_DEPTH = 32
        private const val MAX_HUFF_DICT_ENTRIES = 1 shl 20
        private const val MAX_CDIC_CODE_LENGTH = 20
        private const val MAX_TAGX_TAGS = 4096
        private const val MAX_TOC_DEPTH = 64
        private const val MAX_TEXT_CACHE_CHARS = 8 * 1024 * 1024

        private val PAGEBREAK_REGEX = Regex("<\\s*(?:mbp:)?pagebreak[^>]*>", RegexOption.IGNORE_CASE)
        private val FILEPOS_REGEX = Regex("<[^<>]+filepos=['\"]?([0-9]+)[^<>]*>", RegexOption.IGNORE_CASE)
        private val KINDLE_POS_REGEX = Regex("^kindle:pos:fid:([0-9A-Za-z]+):off:([0-9A-Za-z]+)")
        private val KINDLE_EMBED_HREF_REGEX =
            Regex("(?:xlink:)?href\\s*=\\s*[\"'](kindle:embed:[^\"']+)[\"']", RegexOption.IGNORE_CASE)
        private val FRAGMENT_ANCHOR_REGEX =
            Regex("\\s(id|name|aid)\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)

        fun open(file: File): MobiParser {
            val raf = RandomAccessFile(file, "r")
            return try {
                MobiParser(raf)
            } catch (err: Throwable) {
                try {
                    raf.close()
                } catch (_: Throwable) {
                }
                throw err
            }
        }
    }
}
