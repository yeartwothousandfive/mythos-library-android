package com.mythos.library.feature.reader.engine

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/**
 * Converts one (X)HTML chapter into a flat list of [Block]s with inline [RichText] styling.
 *
 * Scripts, forms, iframes, media and event handlers never make it into the model, so untrusted book
 * markup cannot execute anything: the output is plain text + style ranges + resource keys.
 */
class HtmlBlockParser(
    /** Maps a raw `href` to a link target ([BookContent.internalLink] or an absolute http(s) URL), or null to drop. */
    private val resolveLink: (String) -> String?,
    /** Maps a raw image `src` to a resource key understood by the book's [ResourceLoader], or null to drop. */
    private val resolveImage: (String) -> String?,
    private val css: SimpleCss = SimpleCss.EMPTY,
    /** Record child-element paths for CFI interop (EPUB). */
    private val trackPaths: Boolean = false,
    /** Extra attributes that act as anchors (KF8 uses `aid`). */
    private val extraAnchorAttrs: List<String> = emptyList(),
) {
    private val blocks = ArrayList<Block>()
    private val sb = StringBuilder()
    private val styleRanges = ArrayList<StyleRange>()
    private val linkRanges = ArrayList<LinkRange>()
    private val openStyles = ArrayList<OpenRange<InlineStyle>>()
    private val openLinks = ArrayList<OpenRange<String>>()
    private val pendingAnchors = ArrayList<String>()
    private var blockPath: IntArray? = null
    private var pathStack = IntArray(16)
    private var pathDepth = 0
    private var ctx = BlockCtx()

    private class OpenRange<T>(val value: T, var start: Int)

    private data class BlockCtx(
        val role: TextRole = TextRole.BODY,
        val headingLevel: Int = 0,
        val align: TextAlign = TextAlign.START,
        val indent: Int = 0,
        val pre: Boolean = false,
        val listOrdered: Boolean = false,
    )

    fun parse(doc: Document): List<Block> {
        val body = findBody(doc) ?: doc
        if (trackPaths) {
            val initial = pathOf(body)
            if (initial.size > pathStack.size) pathStack = IntArray(maxOf(initial.size * 2, 16))
            initial.copyInto(pathStack)
            pathDepth = initial.size
        }
        walkChildren(body, depth = 0)
        flush()
        // Anchors at the very end of a chapter attach to the last block so links still resolve.
        if (pendingAnchors.isNotEmpty() && blocks.isNotEmpty()) {
            val last = blocks.removeAt(blocks.lastIndex)
            blocks.add(withExtraAnchors(last, pendingAnchors.toList()))
            pendingAnchors.clear()
        }
        return blocks.toList()
    }

    private fun pushPath(index: Int) {
        if (!trackPaths) return
        if (pathDepth >= pathStack.size) {
            pathStack = pathStack.copyOf(pathStack.size * 2)
        }
        pathStack[pathDepth++] = index
    }

    private fun popPath() {
        if (trackPaths && pathDepth > 0) pathDepth--
    }

    private fun snapshotPath(depth: Int = pathDepth): IntArray =
        pathStack.copyOf(depth.coerceAtLeast(0))

    private fun walkChildren(
        el: Element,
        depth: Int,
    ) {
        if (depth >= MAX_DOM_DEPTH) return
        var elementIndex = 0
        for (child in el.childNodes()) {
            when (child) {
                is TextNode -> appendText(child)
                is Element -> {
                    val idx = elementIndex++
                    pushPath(idx)
                    visitElement(child, idx, depth + 1)
                    popPath()
                }
                else -> Unit
            }
        }
    }

    private fun appendText(node: TextNode) {
        val raw = node.wholeText
        if (raw.isEmpty()) return
        if (ctx.pre) {
            markBlockStart()
            sb.append(raw.replace("\r\n", "\n"))
            return
        }
        var firstNonWs = -1
        for (i in raw.indices) {
            if (!isHtmlWhitespace(raw[i])) {
                firstNonWs = i
                break
            }
        }
        if (firstNonWs < 0) {
            if (sb.isNotEmpty() && !sb.last().isWhitespace()) sb.append(' ')
            return
        }
        markBlockStart()
        var pendingSpace = firstNonWs > 0 && sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n'
        for (i in firstNonWs until raw.length) {
            val ch = raw[i]
            if (isHtmlWhitespace(ch)) {
                pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
            }
        }
        if (pendingSpace) sb.append(' ')
    }

    private fun markBlockStart(depth: Int = pathDepth) {
        if (trackPaths && blockPath == null) blockPath = snapshotPath(depth)
    }

    private fun visitElement(
        el: Element,
        elementIndex: Int,
        depth: Int,
    ) {
        val tag = localName(el)
        if (tag in SKIPPED_TAGS) return
        if (el.hasAttr("hidden")) return

        val classes = if (el.hasAttr("class")) el.classNames() else emptySet()
        val decls = css.declarationsFor(tag, classes, el.attr("style").ifEmpty { null })
        val display = decls["display"]
        if (display == "none" || decls["visibility"] == "hidden") return

        collectAnchors(el)

        when (tag) {
            "br" -> {
                markBlockStart(pathDepth - 1)
                sb.append('\n')
                return
            }
            "hr" -> {
                flush()
                blocks.add(Block.Rule(takeAnchors(), if (trackPaths) snapshotPath() else null))
                return
            }
            "img", "image" -> {
                emitImage(el, if (trackPaths) snapshotPath() else null)
                return
            }
            "svg" -> {
                // Vector art is not rendered; SVG wrappers around raster images (covers) are.
                val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Element, Boolean>())
                for (image in el.getElementsByTag("image") + el.getElementsByTag("svg:image")) {
                    if (seen.add(image)) emitImage(image, if (trackPaths) pathOf(image) else null)
                }
                return
            }
        }

        val isBlock = when {
            display == "block" || display == "list-item" || display == "table" || display == "flex" -> true
            display == "inline" || display == "inline-block" -> false
            else -> tag in BLOCK_TAGS
        }

        val inlineStyles = inlineStylesFor(tag, decls)
        val rawHref = if (tag == "a") {
            el.attr("href").ifBlank {
                el.attr("filepos").takeIf { it.isNotBlank() }?.let { "filepos:$it" }.orEmpty()
            }
        } else {
            ""
        }
        val linkTarget = if (tag == "a") rawHref.takeIf { it.isNotBlank() }?.let(resolveLink) else null

        if (!isBlock) {
            if (tag == "td" || tag == "th") {
                if (sb.isNotEmpty() && sb.last() != '\n') sb.append(CELL_SEPARATOR)
            }
            withInline(inlineStyles, linkTarget) { walkChildren(el, depth) }
            return
        }

        // Block-level element: flush whatever inline content preceded it, then render with new context.
        flush()
        val saved = ctx
        ctx = deriveCtx(saved, tag, el, decls)
        if (tag == "li") {
            val marker = if (saved.listOrdered) "${elementIndex + 1}. " else "\u2022 "
            markBlockStart()
            sb.append(marker)
        }
        withInline(inlineStyles, linkTarget) { walkChildren(el, depth) }
        flush()
        ctx = saved
    }

    private inline fun withInline(styles: List<InlineStyle>, link: String?, body: () -> Unit) {
        val pushedStyles = styles.map { OpenRange(it, sb.length).also(openStyles::add) }
        val pushedLink = link?.let { OpenRange(it, sb.length).also(openLinks::add) }
        body()
        for (open in pushedStyles.asReversed()) {
            openStyles.remove(open)
            if (sb.length > open.start) styleRanges.add(StyleRange(open.start, sb.length, open.value))
        }
        if (pushedLink != null) {
            openLinks.remove(pushedLink)
            if (sb.length > pushedLink.start) linkRanges.add(LinkRange(pushedLink.start, sb.length, pushedLink.value))
        }
    }

    private fun deriveCtx(parent: BlockCtx, tag: String, el: Element, decls: Map<String, String>): BlockCtx {
        var c = parent
        when (tag) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> c = c.copy(role = TextRole.HEADING, headingLevel = tag[1] - '0')
            "blockquote" -> c = c.copy(role = TextRole.BLOCKQUOTE, indent = parent.indent + 1)
            "pre" -> c = c.copy(role = TextRole.PREFORMATTED, pre = true)
            "ul" -> c = c.copy(indent = parent.indent + 1, listOrdered = false)
            "ol" -> c = c.copy(indent = parent.indent + 1, listOrdered = true)
            "li" -> c = c.copy(role = if (parent.role == TextRole.BODY) TextRole.LIST_ITEM else parent.role)
            "dd" -> c = c.copy(indent = parent.indent + 1)
            "figcaption", "caption" -> c = c.copy(role = TextRole.CAPTION, align = TextAlign.CENTER)
            "center" -> c = c.copy(align = TextAlign.CENTER)
        }
        val align = decls["text-align"] ?: el.attr("align").lowercase().ifEmpty { null }
        when (align) {
            "center" -> c = c.copy(align = TextAlign.CENTER)
            "right", "end" -> c = c.copy(align = TextAlign.END)
            "left", "start" -> c = c.copy(align = TextAlign.START)
            "justify" -> c = c.copy(align = TextAlign.JUSTIFY)
        }
        if (decls["white-space"]?.startsWith("pre") == true) c = c.copy(pre = true)
        return c
    }

    private fun inlineStylesFor(tag: String, decls: Map<String, String>): List<InlineStyle> {
        val out = ArrayList<InlineStyle>(2)
        when (tag) {
            "b", "strong" -> out += InlineStyle.BOLD
            "i", "em", "cite", "dfn", "var" -> out += InlineStyle.ITALIC
            "u", "ins" -> out += InlineStyle.UNDERLINE
            "s", "strike", "del" -> out += InlineStyle.STRIKE
            "sup" -> out += InlineStyle.SUPERSCRIPT
            "sub" -> out += InlineStyle.SUBSCRIPT
            "code", "kbd", "samp", "tt" -> out += InlineStyle.MONOSPACE
            "small" -> out += InlineStyle.SMALL
        }
        decls["font-weight"]?.let { w ->
            val bold = w == "bold" || w == "bolder" || (w.toIntOrNull() ?: 0) >= 600
            if (bold && InlineStyle.BOLD !in out) out += InlineStyle.BOLD
            if ((w == "normal" || (w.toIntOrNull() ?: 1000) < 600)) out.remove(InlineStyle.BOLD)
        }
        decls["font-style"]?.let { s ->
            if ((s == "italic" || s == "oblique") && InlineStyle.ITALIC !in out) out += InlineStyle.ITALIC
            if (s == "normal") out.remove(InlineStyle.ITALIC)
        }
        val deco = decls["text-decoration-line"] ?: decls["text-decoration"]
        if (deco != null) {
            if ("underline" in deco && InlineStyle.UNDERLINE !in out) out += InlineStyle.UNDERLINE
            if ("line-through" in deco && InlineStyle.STRIKE !in out) out += InlineStyle.STRIKE
        }
        when (decls["vertical-align"]) {
            "super" -> if (InlineStyle.SUPERSCRIPT !in out) out += InlineStyle.SUPERSCRIPT
            "sub" -> if (InlineStyle.SUBSCRIPT !in out) out += InlineStyle.SUBSCRIPT
        }
        if (decls["font-family"]?.contains("monospace") == true && InlineStyle.MONOSPACE !in out) out += InlineStyle.MONOSPACE
        return out
    }

    private fun emitImage(el: Element, imagePath: IntArray?) {
        val src = el.attr("src").ifEmpty { el.attr("xlink:href") }.ifEmpty { el.attr("href") }
            .ifEmpty { el.attr("recindex").takeIf { it.isNotEmpty() }?.let { "recindex:$it" } ?: "" }
        val key = src.takeIf { it.isNotBlank() }?.let(resolveImage) ?: return
        flush()
        blocks.add(
            Block.Image(
                key = key,
                alt = el.attr("alt").ifBlank { null },
                anchors = takeAnchors(),
                path = imagePath,
            ),
        )
    }

    private fun collectAnchors(el: Element) {
        el.attr("id").takeIf { it.isNotEmpty() }?.let(pendingAnchors::add)
        if (localName(el) == "a") el.attr("name").takeIf { it.isNotEmpty() }?.let(pendingAnchors::add)
        for (attr in extraAnchorAttrs) el.attr(attr).takeIf { it.isNotEmpty() }?.let(pendingAnchors::add)
    }

    private fun takeAnchors(): List<String> {
        if (pendingAnchors.isEmpty()) return emptyList()
        val out = pendingAnchors.toList()
        pendingAnchors.clear()
        return out
    }

    /** Emits the accumulated inline content as a text block (if it has any visible characters). */
    private fun flush() {
        // Trim trailing whitespace (keep content in <pre> intact apart from a final newline).
        var end = sb.length
        while (end > 0 && (sb[end - 1] == ' ' || sb[end - 1] == '\n' || (!ctx.pre && sb[end - 1].isWhitespace()))) end--
        var start = 0
        while (start < end && (sb[start] == ' ' || sb[start] == '\n')) start++
        val hasContent = end > start

        if (hasContent) {
            // Close ranges that are still open (inline element spanning a block boundary).
            for (open in openStyles) if (end > open.start) styleRanges.add(StyleRange(open.start, end, open.value))
            for (open in openLinks) if (end > open.start) linkRanges.add(LinkRange(open.start, end, open.value))

            val text = sb.substring(start, end)
            val shift = start
            fun clampS(r: StyleRange) = StyleRange((r.start - shift).coerceIn(0, text.length), (r.end - shift).coerceIn(0, text.length), r.style)
            fun clampL(r: LinkRange) = LinkRange((r.start - shift).coerceIn(0, text.length), (r.end - shift).coerceIn(0, text.length), r.target)
            blocks.add(
                Block.Text(
                    text = RichText(
                        text = text,
                        styles = styleRanges.map(::clampS).filter { it.end > it.start },
                        links = linkRanges.map(::clampL).filter { it.end > it.start },
                    ),
                    role = ctx.role,
                    headingLevel = ctx.headingLevel,
                    align = ctx.align,
                    indent = ctx.indent,
                    anchors = takeAnchors(),
                    path = blockPath,
                ),
            )
        }
        sb.setLength(0)
        styleRanges.clear()
        linkRanges.clear()
        for (open in openStyles) open.start = 0
        for (open in openLinks) open.start = 0
        blockPath = null
    }

    private fun withExtraAnchors(block: Block, extra: List<String>): Block = when (block) {
        is Block.Text -> block.copy(anchors = block.anchors + extra)
        is Block.Image -> block.copy(anchors = block.anchors + extra)
        is Block.Rule -> block.copy(anchors = block.anchors + extra)
    }

    companion object {
        internal const val MAX_DOM_DEPTH = 128
        private const val CELL_SEPARATOR = "  \u00B7  "

        private fun isHtmlWhitespace(ch: Char): Boolean =
            ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'

        private val SKIPPED_TAGS = setOf(
            "head", "script", "style", "noscript", "template", "title", "meta", "link", "base",
            "iframe", "frame", "frameset", "object", "embed", "applet", "audio", "video", "source",
            "track", "canvas", "map", "input", "select", "textarea", "button", "math", "form",
        )

        private val BLOCK_TAGS = setOf(
            "p", "div", "section", "article", "header", "footer", "aside", "nav", "main", "address",
            "center", "figure", "figcaption", "blockquote", "pre", "ul", "ol", "li", "dl", "dt", "dd",
            "h1", "h2", "h3", "h4", "h5", "h6", "table", "thead", "tbody", "tfoot", "tr", "caption",
            "details", "summary", "body", "hgroup", "pagebreak",
        )

        fun localName(el: Element): String = el.normalName().substringAfterLast(':')

        /** Child-element indices from (excluding) the root <html> element down to [el]. */
        fun pathOf(el: Element): IntArray {
            val steps = ArrayList<Int>(8)
            var cur: Element? = el
            while (cur != null && cur.parent() != null && cur.parent() !is Document) {
                steps.add(cur.elementSiblingIndex())
                cur = cur.parent()
            }
            return steps.asReversed().toIntArray()
        }

        /** Fast lookup for `<body>` via root children before falling back to a full DOM search. */
        private fun findBody(doc: Document): Element? {
            for (root in doc.children()) {
                val rootTag = localName(root)
                if (rootTag == "body") return root
                if (rootTag == "html") {
                    for (child in root.children()) {
                        if (localName(child) == "body") return child
                    }
                }
            }
            return doc.selectFirst("body")
        }

        /**
         * Parses XHTML strictly (structure preserved for CFIs) and falls back to the lenient HTML
         * parser when the document is not well-formed or has no <body>.
         */
        fun parseDocument(markup: String, baseUri: String = "", xhtml: Boolean = true): Document {
            if (xhtml) {
                val xml = runCatching { Jsoup.parse(markup, baseUri, Parser.xmlParser()) }.getOrNull()
                if (xml != null && findBody(xml) != null) {
                    xml.outputSettings().prettyPrint(false)
                    return xml
                }
            }
            return Jsoup.parse(markup, baseUri)
        }
    }
}
