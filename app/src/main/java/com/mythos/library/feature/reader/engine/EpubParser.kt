package com.mythos.library.feature.reader.engine

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Native EPUB 2/3 reader: container.xml -> OPF (manifest, spine, metadata) -> XHTML chapters,
 * EPUB 3 nav or EPUB 2 NCX for the table of contents. Every spine item (linear or not) becomes a
 * chapter so chapter indices equal spine indices, matching the web reader's `sectionIndex`.
 */
class EpubParser private constructor(private val zip: ZipFile) : Closeable {

    private data class ManifestItem(val id: String, val path: String, val mediaType: String, val properties: String)

    private val entryNames: Map<String, String> by lazy {
        val map = LinkedHashMap<String, String>()
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            count++
            if (count > MAX_ZIP_ENTRIES) {
                throw java.io.IOException("EPUB archive exceeded max entry count ($MAX_ZIP_ENTRIES)")
            }
            val name = entries.nextElement().name
            map[name.lowercase()] = name
        }
        map
    }

    @Volatile
    private var closed = false

    private var cumulativeBytesRead = 0L

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        zip.close()
    }

    fun read(textEntry: (String) -> String? = ::readText): BookContent {
        val opfPath = findOpfPath() ?: error("EPUB has no OPF package document")
        val opf = Jsoup.parse(textEntry(opfPath) ?: error("Missing OPF '$opfPath'"), "", Parser.xmlParser())
        val opfDir = opfPath.substringBeforeLast('/', "")

        val manifest = LinkedHashMap<String, ManifestItem>()
        for (item in opf.select("manifest > item, manifest > opf|item")) {
            val id = item.attr("id")
            val href = item.attr("href")
            if (id.isEmpty() || href.isEmpty()) continue
            manifest[id] = ManifestItem(id, resolvePath(opfDir, href), item.attr("media-type"), item.attr("properties"))
        }
        val spineEl = opf.selectFirst("spine") ?: opf.selectFirst("opf|spine")
        val spineIds = spineEl?.children()?.filter { HtmlBlockParser.localName(it) == "itemref" }?.map { it.attr("idref") }.orEmpty()
        val spine = spineIds.mapNotNull { manifest[it] }
        if (spine.isEmpty()) error("EPUB spine is empty")
        val spineIndexByPath = HashMap<String, Int>().apply { spine.forEachIndexed { i, it -> putIfAbsent(it.path, i) } }

        val title = opf.getElementsByTag("dc:title").firstOrNull()?.text()?.trim()?.ifEmpty { null }
            ?: opf.getElementsByTag("title").firstOrNull()?.text()?.trim()?.ifEmpty { null }

        val cssCache = ConcurrentHashMap<String, SimpleCss>()
        val chapters = spine.mapIndexed { index, item ->
            val estimatedWeight = entryUncompressedSize(item.path)
            Chapter.lazy(index = index, href = item.path, estimatedWeight = estimatedWeight) {
                val markup = textEntry(item.path).orEmpty()
                if (markup.isBlank()) {
                    ParsedChapter(emptyList(), null)
                } else {
                    val doc = HtmlBlockParser.parseDocument(markup, xhtml = item.mediaType != "text/html")
                    val chapterDir = item.path.substringBeforeLast('/', "")
                    val css = collectCss(doc, chapterDir, textEntry, cssCache)
                    val parser = HtmlBlockParser(
                        resolveLink = { href -> resolveHref(chapterDir, item.path, href, spineIndexByPath) },
                        resolveImage = { src -> if (src.startsWith("data:")) null else resolvePath(chapterDir, src) },
                        css = css,
                        trackPaths = true,
                    )
                    ParsedChapter(blocks = parser.parse(doc), title = doc.title().ifBlank { null })
                }
            }
        }

        val toc = runCatching { readNavToc(manifest.values, spineIndexByPath, textEntry) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: runCatching { readNcxToc(spineEl?.attr("toc"), manifest, spineIndexByPath, textEntry) }.getOrNull()
            ?: emptyList()

        return BookContent(
            title = title,
            format = BookFormat.EPUB,
            chapters = chapters,
            toc = toc,
            resources = ResourceLoader { key -> runCatching { readBytes(key) }.getOrNull() },
        )
    }

    // ---------------------------------------------------------------- container / zip helpers

    private fun findOpfPath(): String? {
        val container = readText("META-INF/container.xml")
        if (container != null) {
            val doc = Jsoup.parse(container, "", Parser.xmlParser())
            val path = doc.getElementsByTag("rootfile").firstOrNull { it.attr("media-type").contains("oebps-package") || it.hasAttr("full-path") }
                ?.attr("full-path")
            if (!path.isNullOrBlank()) return path
        }
        return entryNames.values.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
    }

    private fun entry(path: String) = zip.getEntry(path) ?: entryNames[path.lowercase()]?.let(zip::getEntry)

    @Synchronized
    private fun entryUncompressedSize(path: String): Long {
        if (closed) return 1L
        return entry(path)?.size?.takeIf { it > 0L }?.coerceAtMost(MAX_ENTRY_BYTES) ?: 1L
    }

    @Synchronized
    fun readBytes(
        path: String,
        maxEntryBytes: Long = MAX_ENTRY_BYTES,
    ): ByteArray? {
        if (closed) return null
        val e = entry(path) ?: return null
        val remainingBudget = (MAX_BOOK_READ_BYTES - cumulativeBytesRead).coerceAtLeast(0L)
        if (remainingBudget == 0L) {
            throw java.io.IOException("EPUB cumulative read budget exceeded ($MAX_BOOK_READ_BYTES bytes)")
        }
        val effectiveCap = minOf(maxEntryBytes, remainingBudget)
        val bytes =
            zip.getInputStream(e).use { stream ->
                ParserUtils.readStreamBounded(stream, effectiveCap)
            }
        cumulativeBytesRead += bytes.size.toLong()
        return bytes
    }

    fun readText(path: String): String? = readBytes(path, MAX_TEXT_ENTRY_BYTES)?.let(::decodeText)

    private fun collectCss(
        doc: Document,
        chapterDir: String,
        textEntry: (String) -> String?,
        cache: ConcurrentHashMap<String, SimpleCss>,
    ): SimpleCss {
        var css = SimpleCss.EMPTY
        for (link in doc.getElementsByTag("link")) {
            if (!link.attr("rel").contains("stylesheet", ignoreCase = true)) continue
            val path = resolvePath(chapterDir, link.attr("href"))
            css += cache.computeIfAbsent(path) { SimpleCss.parse(textEntry(path)) }
        }
        return css + ParserUtils.collectInlineStyleCss(doc)
    }

    // ---------------------------------------------------------------- TOC

    private fun readNavToc(
        manifest: Collection<ManifestItem>,
        spineIndexByPath: Map<String, Int>,
        textEntry: (String) -> String?,
    ): List<TocEntry> {
        val navItem = manifest.firstOrNull { it.properties.split(' ').contains("nav") } ?: return emptyList()
        val doc = HtmlBlockParser.parseDocument(textEntry(navItem.path) ?: return emptyList())
        val navDir = navItem.path.substringBeforeLast('/', "")
        val navs = doc.getElementsByTag("nav")
        val tocNav = navs.firstOrNull { it.attr("epub:type").split(' ').contains("toc") || it.attr("role") == "doc-toc" }
            ?: navs.firstOrNull() ?: return emptyList()
        val rootList = tocNav.children().firstOrNull { HtmlBlockParser.localName(it) == "ol" || HtmlBlockParser.localName(it) == "ul" }
            ?: return emptyList()
        val out = ArrayList<TocEntry>()

        fun walk(
            list: Element,
            depth: Int,
        ) {
            if (depth >= MAX_TOC_DEPTH) return
            for (li in list.children()) {
                if (HtmlBlockParser.localName(li) != "li") continue
                val link = li.children().firstOrNull { HtmlBlockParser.localName(it) == "a" || HtmlBlockParser.localName(it) == "span" }
                val label = link?.text()?.trim().orEmpty()
                val target = link?.attr("href")?.takeIf { it.isNotBlank() }?.let { splitTarget(navDir, it, spineIndexByPath) }
                if (label.isNotEmpty() && target != null) out += TocEntry(label, target.first, target.second, depth)
                li.children().filter { HtmlBlockParser.localName(it) == "ol" || HtmlBlockParser.localName(it) == "ul" }
                    .forEach { walk(it, depth + 1) }
            }
        }
        walk(rootList, 0)
        return out
    }

    private fun readNcxToc(
        tocId: String?,
        manifest: Map<String, ManifestItem>,
        spineIndexByPath: Map<String, Int>,
        textEntry: (String) -> String?,
    ): List<TocEntry> {
        val ncxItem = tocId?.let(manifest::get)
            ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            ?: return emptyList()
        val doc = Jsoup.parse(textEntry(ncxItem.path) ?: return emptyList(), "", Parser.xmlParser())
        val ncxDir = ncxItem.path.substringBeforeLast('/', "")
        val out = ArrayList<TocEntry>()

        fun walk(
            parent: Element,
            depth: Int,
        ) {
            if (depth >= MAX_TOC_DEPTH) return
            for (np in parent.children()) {
                if (HtmlBlockParser.localName(np) != "navpoint") continue
                val label = np.children().firstOrNull { HtmlBlockParser.localName(it) == "navlabel" }?.text()?.trim().orEmpty()
                val src = np.children().firstOrNull { HtmlBlockParser.localName(it) == "content" }?.attr("src").orEmpty()
                val target = src.takeIf { it.isNotBlank() }?.let { splitTarget(ncxDir, it, spineIndexByPath) }
                if (label.isNotEmpty() && target != null) out += TocEntry(label, target.first, target.second, depth)
                walk(np, depth + 1)
            }
        }
        val navMap = doc.getElementsByTag("navMap").firstOrNull() ?: doc.getElementsByTag("navmap").firstOrNull() ?: return emptyList()
        walk(navMap, 0)
        return out
    }

    // ---------------------------------------------------------------- links

    private fun splitTarget(baseDir: String, href: String, spineIndexByPath: Map<String, Int>): Pair<Int, String?>? {
        if (isExternal(href)) return null
        val path = resolvePath(baseDir, href.substringBefore('#'))
        val fragment = href.substringAfter('#', "").ifEmpty { null }?.let(ParserUtils::urlDecode)
        val idx = spineIndexByPath[path] ?: spineIndexByPath.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }?.value ?: return null
        return idx to fragment
    }

    private fun resolveHref(chapterDir: String, chapterPath: String, href: String, spineIndexByPath: Map<String, Int>): String? {
        if (isExternal(href)) {
            return href.takeIf(ParserUtils::isWebHref)
        }
        val target = if (href.startsWith("#")) {
            val idx = spineIndexByPath[chapterPath] ?: return null
            idx to ParserUtils.urlDecode(href.substring(1)).ifEmpty { null }
        } else {
            splitTarget(chapterDir, href, spineIndexByPath) ?: return null
        }
        return BookContent.internalLink(target.first, target.second)
    }

    companion object {
        internal const val MAX_ENTRY_BYTES = 16L * 1024 * 1024
        internal const val MAX_TEXT_ENTRY_BYTES = 8L * 1024 * 1024
        internal const val MAX_BOOK_READ_BYTES = 256L * 1024 * 1024
        private const val MAX_ZIP_ENTRIES = 20_000
        private const val MAX_TOC_DEPTH = 64
        private val XML_ENCODING_REGEX = Regex("encoding=[\"']([A-Za-z0-9._-]+)[\"']")

        fun open(file: File): EpubParser = EpubParser(ZipFile(file))

        fun isExternal(href: String): Boolean = ParserUtils.isExternalHref(href)

        /** Resolves [href] relative to [baseDir] inside the zip ("a/b" + "../c.png" -> "a/c.png"). */
        fun resolvePath(baseDir: String, href: String): String {
            val clean = ParserUtils.urlDecode(href.substringBefore('#').substringBefore('?'))
            if (clean.startsWith("/")) return normalize(clean.trimStart('/'))
            return normalize(if (baseDir.isEmpty()) clean else "$baseDir/$clean")
        }

        private fun normalize(path: String): String {
            val out = ArrayList<String>()
            for (part in path.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                    else -> out.add(part)
                }
            }
            return out.joinToString("/")
        }

        /** Decodes XML/HTML bytes honouring a BOM or an XML encoding declaration (UTF-8 default). */
        fun decodeText(bytes: ByteArray): String {
            if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
            if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE)
            if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE)
            val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
            val declared = XML_ENCODING_REGEX.find(head)?.groupValues?.get(1)
            val charset = declared?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
            return String(bytes, charset)
        }
    }
}
