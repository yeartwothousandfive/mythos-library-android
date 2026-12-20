package com.mythos.library.feature.reader.engine

/**
 * Navigation entry rendered in the reader's Table of Contents sheet and used for
 * prev/next chapter stepping and scrub previews.
 */
data class ReaderChapterItem(
    val id: String,
    val label: String,
    val chapterIndex: Int,
    val anchor: String?,
    val depth: Int,
    val estimatedFraction: Double,
)

/**
 * Pure-JVM builder and query helpers for the reader Table of Contents.
 *
 * Designed to stay O(toc.size) without triggering lazy HTML parsing on large webnovels
 * that can have thousands of spine sections.
 */
object ReaderTocBuilder {

    private val WHITESPACE = Regex("\\s+")

    /**
     * Builds the ordered chapter list for [content]. Uses explicit EPUB/MOBI TOC entries when
     * available and falls back to spine sections when a book lacks a TOC.
     */
    fun build(content: BookContent): List<ReaderChapterItem> {
        if (content.chapters.isEmpty()) return emptyList()

        val validToc = content.toc.filter { entry ->
            entry.chapter in content.chapters.indices && entry.label.isNotBlank()
        }

        if (validToc.isNotEmpty()) {
            return validToc.mapIndexed { idx, entry ->
                val cleanLabel = entry.label.replace(WHITESPACE, " ").trim()
                ReaderChapterItem(
                    id = "toc:$idx:${entry.chapter}:${entry.anchor.orEmpty()}",
                    label = cleanLabel,
                    chapterIndex = entry.chapter,
                    anchor = entry.anchor?.takeIf { it.isNotBlank() },
                    depth = entry.depth.coerceIn(0, 4),
                    estimatedFraction = content.chapterStartFraction(entry.chapter),
                )
            }
        }

        return content.chapters.map { chapter ->
            val fallbackTitle = if (chapter.isLoaded) {
                chapter.title?.replace(WHITESPACE, " ")?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            ReaderChapterItem(
                id = "spine:${chapter.index}",
                label = fallbackTitle ?: "Chapter ${chapter.index + 1}",
                chapterIndex = chapter.index,
                anchor = null,
                depth = 0,
                estimatedFraction = content.chapterStartFraction(chapter.index),
            )
        }
    }

    /**
     * Finds the index within [items] that corresponds to the reader's current [locator].
     * When multiple TOC entries target the same spine chapter via different anchors, picks the
     * last anchor at or before [locator.block] when [content] is provided.
     */
    fun activeItemIndex(
        items: List<ReaderChapterItem>,
        locator: Locator,
        content: BookContent? = null,
    ): Int {
        if (items.isEmpty()) return -1

        val sameChapter = items.withIndex().filter { it.value.chapterIndex == locator.chapter }
        if (sameChapter.isNotEmpty()) {
            if (sameChapter.size == 1 || content == null) {
                return sameChapter.first().index
            }
            val resolved = sameChapter.mapNotNull { indexed ->
                val anchorBlock = content.blockForAnchor(locator.chapter, indexed.value.anchor)
                    ?: return@mapNotNull null
                if (anchorBlock <= locator.block) indexed.index to anchorBlock else null
            }.maxByOrNull { it.second }?.first
            return resolved ?: sameChapter.first().index
        }

        // Otherwise pick the last TOC entry whose chapter precedes the current chapter.
        val preceding = items.indexOfLast { it.chapterIndex < locator.chapter }
        return if (preceding >= 0) preceding else 0
    }

    /** Case-insensitive substring filter for quickly navigating long chapter lists. */
    fun filter(items: List<ReaderChapterItem>, query: String): List<ReaderChapterItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return items
        return items.filter { it.label.contains(trimmed, ignoreCase = true) }
    }

    /** Returns the previous distinct TOC target before the current chapter/position, if any. */
    fun previousTarget(
        items: List<ReaderChapterItem>,
        currentLocator: Locator,
        content: BookContent? = null,
    ): ReaderChapterItem? {
        if (items.isEmpty()) return null
        val activeIdx = activeItemIndex(items, currentLocator, content)
        if (activeIdx <= 0) return null
        return items[activeIdx - 1]
    }

    /** Returns the next distinct TOC target after the current chapter/position, if any. */
    fun nextTarget(
        items: List<ReaderChapterItem>,
        currentLocator: Locator,
        content: BookContent? = null,
    ): ReaderChapterItem? {
        if (items.isEmpty()) return null
        val activeIdx = activeItemIndex(items, currentLocator, content)
        if (activeIdx < 0 || activeIdx >= items.lastIndex) return null
        return items[activeIdx + 1]
    }

    /** Returns the human-readable chapter label for a scrubbed whole-book fraction without parsing HTML. */
    fun labelForFraction(
        content: BookContent,
        items: List<ReaderChapterItem>,
        fraction: Double,
    ): String {
        if (content.chapters.isEmpty()) return ""
        val chapterIndex = content.chapterIndexForFraction(fraction)
        val exact = items.firstOrNull { it.chapterIndex == chapterIndex }
            ?: items.lastOrNull { it.chapterIndex <= chapterIndex }
        return exact?.label ?: "Chapter ${chapterIndex + 1}"
    }

    /**
     * Builds a reflowable jump JSON string for a TOC item. Leaves `fraction` null so resolution
     * lands deterministically on `sectionIndex` (and optional `anchor`) without floating-point drift.
     */
    fun encodeTocJumpJson(item: ReaderChapterItem): String {
        val anchorPart = item.anchor?.let { raw ->
            val escaped = raw.replace("\\", "\\\\").replace("\"", "\\\"")
            ",\"anchor\":\"$escaped\""
        }.orEmpty()
        return "{\"cfi\":null,\"sectionIndex\":${item.chapterIndex},\"fraction\":null$anchorPart}"
    }

    /** Builds a whole-book fraction jump JSON string for scrubbing in reflowable books. */
    fun encodeFractionJumpJson(content: BookContent, fraction: Double): String {
        val clamped = fraction.coerceIn(0.0, 1.0)
        val chapterIndex = content.chapterIndexForFraction(clamped)
        return "{\"cfi\":null,\"sectionIndex\":$chapterIndex,\"fraction\":$clamped}"
    }
}
