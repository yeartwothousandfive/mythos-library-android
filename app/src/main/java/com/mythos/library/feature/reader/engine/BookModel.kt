package com.mythos.library.feature.reader.engine

import java.util.concurrent.ConcurrentHashMap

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
    /** Per-chapter anchor lookup populated lazily so opening an EPUB does not parse every chapter. */
    private val chapterAnchors = ConcurrentHashMap<Int, Map<String, Int>>()

    /** Cached actual character weight of chapters that have been parsed. */
    private val chapterActualWeights = ConcurrentHashMap<Int, Long>()

    /** Estimated weight of each chapter (exact for eager chapters, uncompressed size for lazy EPUBs). */
    val chapterWeights: List<Long> = chapters.map { it.estimatedWeight.coerceAtLeast(1L) }
    val totalWeight: Long = chapterWeights.sum().coerceAtLeast(1L)
    private val chapterStartWeights: List<Long> = chapterWeights.runningFold(0L) { acc, w -> acc + w }

    /** Estimated whole-book start fraction (0..1) for [chapterIndex] without triggering lazy HTML parsing. */
    fun chapterStartFraction(chapterIndex: Int): Double {
        if (chapters.isEmpty()) return 0.0
        val clamped = chapterIndex.coerceIn(0, chapters.lastIndex)
        return (chapterStartWeights[clamped].toDouble() / totalWeight.toDouble()).coerceIn(0.0, 1.0)
    }

    /** Estimated chapter index corresponding to a whole-book fraction (0..1) without parsing chapters. */
    fun chapterIndexForFraction(fraction: Double): Int {
        if (chapters.isEmpty()) return 0
        val target = fraction.coerceIn(0.0, 1.0) * totalWeight.toDouble()
        return chapterStartWeights.indexOfLast { it.toDouble() <= target }.coerceIn(0, chapters.lastIndex)
    }

    fun loadResource(key: String): ByteArray? = runCatching { resources.load(key) }.getOrNull()

    fun blockForAnchor(chapterIndex: Int, anchor: String?): Int? {
        if (anchor.isNullOrEmpty()) return 0
        val ch = chapters.getOrNull(chapterIndex) ?: return null
        val anchors = chapterAnchors.computeIfAbsent(chapterIndex) {
            buildMap {
                ch.blocks.forEachIndexed { b, block ->
                    block.anchors.forEach { id -> putIfAbsent(id, b) }
                }
            }
        }
        return anchors[anchor]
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
        val blocks = ch.blocks
        val actualWeight = actualChapterWeight(loc.chapter, ch)
        var inChapterWeight = 0L
        for (i in 0 until loc.block.coerceAtMost(blocks.size)) inChapterWeight += blocks[i].weight
        inChapterWeight += loc.charOffset.coerceAtLeast(0).coerceAtMost(blocks.getOrNull(loc.block)?.weight ?: 0)
        val withinFraction = (inChapterWeight.toDouble() / actualWeight.toDouble()).coerceIn(0.0, 1.0)
        val overallWeight = chapterStartWeights[loc.chapter].toDouble() + withinFraction * chapterWeights[loc.chapter].toDouble()
        return (overallWeight / totalWeight.toDouble()).coerceIn(0.0, 1.0)
    }

    /** Inverse of [fractionOf]; optionally constrained to a chapter (fraction is still whole-book). */
    fun locatorForFraction(fraction: Double, chapterHint: Int? = null): Locator {
        if (chapters.isEmpty()) return Locator(0, 0, 0)
        val target = fraction.coerceIn(0.0, 1.0) * totalWeight.toDouble()
        val chapter = chapterHint?.takeIf { it in chapters.indices }
            ?: (chapterStartWeights.indexOfLast { it.toDouble() <= target }.coerceIn(0, chapters.lastIndex))
        val chWeight = chapterWeights[chapter].toDouble().coerceAtLeast(1.0)
        val withinFraction = ((target - chapterStartWeights[chapter].toDouble()) / chWeight).coerceIn(0.0, 1.0)
        val ch = chapters[chapter]
        val blocks = ch.blocks
        if (blocks.isEmpty()) return Locator(chapter, 0, 0)
        val actualTarget = (withinFraction * actualChapterWeight(chapter, ch).toDouble()).toLong()
        var w = 0L
        blocks.forEachIndexed { b, block ->
            if (w + block.weight > actualTarget) return Locator(chapter, b, (actualTarget - w).toInt().coerceAtLeast(0))
            w += block.weight
        }
        return Locator(chapter, (blocks.size - 1).coerceAtLeast(0), 0)
    }

    private fun actualChapterWeight(chapterIndex: Int, chapter: Chapter): Long =
        chapterActualWeights.computeIfAbsent(chapterIndex) {
            chapter.blocks.sumOf { it.weight.toLong() }.coerceAtLeast(1L)
        }

    companion object {
        const val INTERNAL_LINK_PREFIX = "#c"
        fun internalLink(chapter: Int, anchor: String?): String =
            if (anchor.isNullOrEmpty()) "$INTERNAL_LINK_PREFIX$chapter" else "$INTERNAL_LINK_PREFIX$chapter:$anchor"
    }
}

enum class BookFormat { EPUB, MOBI, AZW3 }

fun interface ResourceLoader {
    fun load(key: String): ByteArray?
}

data class ParsedChapter(
    val blocks: List<Block>,
    val title: String? = null,
)

class Chapter private constructor(
    val index: Int,
    /** Source document path (EPUB zip path) or synthetic id for MOBI sections. */
    val href: String,
    /** Weight estimate available without parsing the chapter (exact for eager chapters). */
    val estimatedWeight: Long,
    eagerBlocks: List<Block>?,
    eagerTitle: String?,
    loader: (() -> ParsedChapter)?,
) {
    @Volatile
    private var cachedBlocks: List<Block>? = eagerBlocks

    @Volatile
    private var cachedTitle: String? = eagerTitle

    @Volatile
    private var chapterLoader: (() -> ParsedChapter)? = loader

    constructor(
        index: Int,
        href: String,
        blocks: List<Block>,
        title: String? = null,
    ) : this(
        index = index,
        href = href,
        estimatedWeight = blocks.sumOf { it.weight.toLong() }.coerceAtLeast(1L),
        eagerBlocks = blocks,
        eagerTitle = title,
        loader = null,
    )

    val isLoaded: Boolean
        get() = cachedBlocks != null

    val blocks: List<Block>
        get() {
            cachedBlocks?.let { return it }
            return ensureLoaded().first
        }

    val title: String?
        get() {
            if (cachedBlocks != null) return cachedTitle
            return ensureLoaded().second
        }

    private fun ensureLoaded(): Pair<List<Block>, String?> = synchronized(this) {
        cachedBlocks?.let { return it to cachedTitle }
        val parsed = chapterLoader?.invoke() ?: ParsedChapter(emptyList(), cachedTitle)
        cachedTitle = parsed.title
        cachedBlocks = parsed.blocks
        chapterLoader = null
        parsed.blocks to parsed.title
    }

    companion object {
        fun lazy(
            index: Int,
            href: String,
            estimatedWeight: Long = 1L,
            loader: () -> ParsedChapter,
        ): Chapter = Chapter(
            index = index,
            href = href,
            estimatedWeight = estimatedWeight.coerceAtLeast(1L),
            eagerBlocks = null,
            eagerTitle = null,
            loader = loader,
        )
    }
}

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
