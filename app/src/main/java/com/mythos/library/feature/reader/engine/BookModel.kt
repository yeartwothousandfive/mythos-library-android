package com.mythos.library.feature.reader.engine

/**
 * Format-neutral, renderer-neutral document model produced by the native EPUB / MOBI / AZW3 parsers.
 *
 * Everything in this package is plain JVM Kotlin (jsoup + java.util.zip only, no android.*) so the
 * parsers can be unit tested on the JVM. The Compose layer converts [RichText] into AnnotatedString.
 */
class BookContent(
    val title: String?,
    val format: BookFormat,
    val chapters: List<Chapter>,
    val toc: List<TocEntry>,
    private val resources: ResourceLoader,
) {
    /** (chapterIndex, anchorId) -> blockIndex, used by TOC entries, footnotes and internal links. */
    private val anchorIndex: Map<String, Int> = buildMap {
        chapters.forEach { ch ->
            ch.blocks.forEachIndexed { b, block ->
                block.anchors.forEach { id -> putIfAbsent(key(ch.index, id), b) }
            }
        }
    }

    /** Character weight of each chapter, used for whole-book progress fractions. */
    val chapterWeights: List<Long> = chapters.map { ch -> ch.blocks.sumOf { it.weight.toLong() }.coerceAtLeast(1L) }
    val totalWeight: Long = chapterWeights.sum().coerceAtLeast(1L)
    private val chapterStartWeights: List<Long> = chapterWeights.runningFold(0L) { acc, w -> acc + w }

    fun loadResource(key: String): ByteArray? = runCatching { resources.load(key) }.getOrNull()

    fun blockForAnchor(chapterIndex: Int, anchor: String?): Int? {
        if (anchor.isNullOrEmpty()) return 0
        return anchorIndex[key(chapterIndex, anchor)]
    }

    /** Resolves an internal link target produced by the parsers ("#c<idx>" or "#c<idx>:<anchor>"). */
    fun resolveInternalLink(target: String): Locator? {
        if (!target.startsWith(INTERNAL_LINK_PREFIX)) return null
        val body = target.removePrefix(INTERNAL_LINK_PREFIX)
        val chapterPart = body.substringBefore(':')
        val anchor = body.substringAfter(':', "").ifEmpty { null }
        val chapter = chapterPart.toIntOrNull()?.takeIf { it in chapters.indices } ?: return null
        val block = blockForAnchor(chapter, anchor) ?: 0
        return Locator(chapter, block, 0)
    }

    /** Whole-book progress fraction (0..1) for a locator. */
    fun fractionOf(loc: Locator): Double {
        val ch = chapters.getOrNull(loc.chapter) ?: return 0.0
        var w = chapterStartWeights[loc.chapter]
        for (i in 0 until loc.block.coerceAtMost(ch.blocks.size)) w += ch.blocks[i].weight
        w += loc.charOffset.coerceAtLeast(0).coerceAtMost(ch.blocks.getOrNull(loc.block)?.weight ?: 0)
        return (w.toDouble() / totalWeight).coerceIn(0.0, 1.0)
    }

    /** Inverse of [fractionOf]; optionally constrained to a chapter (fraction is still whole-book). */
    fun locatorForFraction(fraction: Double, chapterHint: Int? = null): Locator {
        if (chapters.isEmpty()) return Locator(0, 0, 0)
        val target = (fraction.coerceIn(0.0, 1.0) * totalWeight).toLong()
        val chapter = chapterHint?.takeIf { it in chapters.indices }
            ?: (chapterStartWeights.indexOfLast { it <= target }.coerceIn(0, chapters.lastIndex))
        var w = chapterStartWeights[chapter]
        val blocks = chapters[chapter].blocks
        blocks.forEachIndexed { b, block ->
            if (w + block.weight > target) return Locator(chapter, b, (target - w).toInt().coerceAtLeast(0))
            w += block.weight
        }
        return Locator(chapter, (blocks.size - 1).coerceAtLeast(0), 0)
    }

    companion object {
        const val INTERNAL_LINK_PREFIX = "#c"
        private fun key(chapter: Int, anchor: String) = "$chapter\u0000$anchor"
        fun internalLink(chapter: Int, anchor: String?): String =
            if (anchor.isNullOrEmpty()) "$INTERNAL_LINK_PREFIX$chapter" else "$INTERNAL_LINK_PREFIX$chapter:$anchor"
    }
}

enum class BookFormat { EPUB, MOBI, AZW3 }

fun interface ResourceLoader {
    fun load(key: String): ByteArray?
}

class Chapter(
    val index: Int,
    /** Source document path (EPUB zip path) or synthetic id for MOBI sections. */
    val href: String,
    val blocks: List<Block>,
    val title: String? = null,
)

data class TocEntry(
    val label: String,
    val chapter: Int,
    val anchor: String?,
    val depth: Int,
)

/** A reading position: chapter (= spine/section index), block within chapter, character within block. */
data class Locator(val chapter: Int, val block: Int, val charOffset: Int)

enum class TextAlign { START, CENTER, END, JUSTIFY }

enum class TextRole { BODY, HEADING, BLOCKQUOTE, PREFORMATTED, LIST_ITEM, CAPTION }

sealed interface Block {
    /** Element ids / names that start inside this block (link and TOC targets). */
    val anchors: List<String>

    /** Child-element index path from <html> (EPUB only), used to build/resolve CFIs for web sync. */
    val path: IntArray?

    /** Approximate amount of "reading" in this block, used for progress fractions. */
    val weight: Int

    data class Text(
        val text: RichText,
        val role: TextRole = TextRole.BODY,
        val headingLevel: Int = 0,
        val align: TextAlign = TextAlign.START,
        val indent: Int = 0,
        override val anchors: List<String> = emptyList(),
        override val path: IntArray? = null,
    ) : Block {
        override val weight: Int get() = text.text.length.coerceAtLeast(1)
    }

    data class Image(
        val key: String,
        val alt: String?,
        override val anchors: List<String> = emptyList(),
        override val path: IntArray? = null,
    ) : Block {
        override val weight: Int get() = IMAGE_WEIGHT
    }

    data class Rule(
        override val anchors: List<String> = emptyList(),
        override val path: IntArray? = null,
    ) : Block {
        override val weight: Int get() = 1
    }

    companion object {
        const val IMAGE_WEIGHT = 200
    }
}

enum class InlineStyle { BOLD, ITALIC, UNDERLINE, STRIKE, SUPERSCRIPT, SUBSCRIPT, MONOSPACE, SMALL }

data class StyleRange(val start: Int, val end: Int, val style: InlineStyle)

data class LinkRange(val start: Int, val end: Int, val target: String)

data class RichText(
    val text: String,
    val styles: List<StyleRange> = emptyList(),
    val links: List<LinkRange> = emptyList(),
)
