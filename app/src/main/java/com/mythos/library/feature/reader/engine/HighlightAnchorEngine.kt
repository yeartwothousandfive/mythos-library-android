package com.mythos.library.feature.reader.engine

import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.database.AnnotationEntity
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Character range inside a single text block or TXT paragraph that should be rendered highlighted.
 */
data class HighlightSpan(
    val highlightId: Long,
    val color: HighlightColor,
    val start: Int,
    val end: Int,
)

/**
 * Visible slice of text rendered on screen, used to anchor a user text selection back to its
 * exact chapter, block, and character offsets.
 */
data class VisibleTextSlice(
    val chapterIndex: Int,
    val blockIndex: Int,
    val charStartInBlock: Int,
    val text: String,
)

data class ResolvedBookHighlightAnchor(
    val chapterIndex: Int,
    val startBlock: Int,
    val startOffset: Int,
    val endBlock: Int,
    val endOffset: Int,
)

data class ResolvedTxtHighlightAnchor(
    val paraIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * Pure-JVM engine for anchoring user text selections and resolving saved highlights (created on
 * either Mythos Web or Mythos Android) into inline character spans for EPUB/MOBI and TXT readers.
 */
object HighlightAnchorEngine {

    /**
     * Locates [selectedText] within the currently visible [slices] (either a single paginated page
     * or the visible window in continuous-scroll mode). Handles both single-block and cross-block
     * selections, including minor whitespace normalization differences.
     */
    fun findSelectionAnchor(
        selectedText: String,
        slices: List<VisibleTextSlice>,
    ): ResolvedBookHighlightAnchor? {
        val rawQuery = selectedText.trim()
        if (rawQuery.isEmpty() || slices.isEmpty()) return null

        // 1. Direct exact substring match inside a single visible slice
        for (slice in slices) {
            val idx = slice.text.indexOf(rawQuery)
            if (idx >= 0) {
                val start = slice.charStartInBlock + idx
                return ResolvedBookHighlightAnchor(
                    chapterIndex = slice.chapterIndex,
                    startBlock = slice.blockIndex,
                    startOffset = start,
                    endBlock = slice.blockIndex,
                    endOffset = start + rawQuery.length,
                )
            }
        }

        // 2. Whitespace-tolerant match inside a single visible slice
        for (slice in slices) {
            val match = findWhitespaceFlexibleRange(slice.text, rawQuery)
            if (match != null) {
                return ResolvedBookHighlightAnchor(
                    chapterIndex = slice.chapterIndex,
                    startBlock = slice.blockIndex,
                    startOffset = slice.charStartInBlock + match.first,
                    endBlock = slice.blockIndex,
                    endOffset = slice.charStartInBlock + match.second,
                )
            }
        }

        // 3. Cross-block selection (Compose SelectionContainer joins sibling texts with '\n')
        val sameChapterGroups = slices.groupBy { it.chapterIndex }
        for ((chapterIdx, group) in sameChapterGroups) {
            if (group.size < 2) continue
            val combined = StringBuilder()
            val boundaries = ArrayList<Triple<VisibleTextSlice, Int, Int>>(group.size)
            group.forEachIndexed { idx, slice ->
                if (idx > 0) combined.append('\n')
                val startInCombined = combined.length
                combined.append(slice.text)
                boundaries.add(Triple(slice, startInCombined, combined.length))
            }
            val joined = combined.toString()
            val directIdx = joined.indexOf(rawQuery)
            val range = if (directIdx >= 0) {
                directIdx to (directIdx + rawQuery.length)
            } else {
                findWhitespaceFlexibleRange(joined, rawQuery)
            } ?: continue

            val startBoundary = boundaries.firstOrNull { (_, s, e) -> range.first in s..e }
                ?: boundaries.first()
            val endBoundary = boundaries.lastOrNull { (_, s, e) -> range.second in s..e }
                ?: boundaries.last()

            val startOffset = startBoundary.first.charStartInBlock +
                (range.first - startBoundary.second).coerceIn(0, startBoundary.first.text.length)
            val endOffset = endBoundary.first.charStartInBlock +
                (range.second - endBoundary.second).coerceIn(0, endBoundary.first.text.length)

            return ResolvedBookHighlightAnchor(
                chapterIndex = chapterIdx,
                startBlock = startBoundary.first.blockIndex,
                startOffset = startOffset,
                endBlock = endBoundary.first.blockIndex,
                endOffset = endOffset,
            )
        }

        return null
    }

    /**
     * Locates [selectedText] in visible TXT paragraphs (`paraIndex -> text`).
     */
    fun findTxtSelectionAnchor(
        selectedText: String,
        visibleParagraphs: List<Pair<Int, String>>,
    ): ResolvedTxtHighlightAnchor? {
        val rawQuery = selectedText.trim()
        if (rawQuery.isEmpty() || visibleParagraphs.isEmpty()) return null

        for ((paraIdx, text) in visibleParagraphs) {
            val idx = text.indexOf(rawQuery)
            if (idx >= 0) {
                return ResolvedTxtHighlightAnchor(paraIdx, idx, idx + rawQuery.length)
            }
        }
        for ((paraIdx, text) in visibleParagraphs) {
            val range = findWhitespaceFlexibleRange(text, rawQuery)
            if (range != null) {
                return ResolvedTxtHighlightAnchor(paraIdx, range.first, range.second)
            }
        }
        // Fallback: if selection spans paragraphs, anchor on the first paragraph whose prefix matches.
        val firstLine = rawQuery.substringBefore('\n').trim()
        if (firstLine.isNotEmpty() && firstLine != rawQuery) {
            for ((paraIdx, text) in visibleParagraphs) {
                val idx = text.indexOf(firstLine)
                if (idx >= 0) {
                    return ResolvedTxtHighlightAnchor(paraIdx, idx, text.length)
                }
            }
        }
        return null
    }

    fun encodeTxtHighlightPosition(
        paraIndex: Int,
        startOffset: Int,
        endOffset: Int,
        totalParagraphs: Int,
    ): String {
        val fraction = if (totalParagraphs > 1) {
            (paraIndex.toDouble() / (totalParagraphs - 1)).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
        return "{\"paraIndex\":$paraIndex,\"startOffset\":$startOffset,\"endOffset\":$endOffset,\"fraction\":$fraction}"
    }

    /**
     * Resolves all highlights belonging to [chapterIndex] into per-block character spans.
     * Supports both Android-created highlights (with explicit block/char offsets) and Mythos Web
     * highlights (CFI + selected_text).
     */
    fun resolveChapterHighlights(
        content: BookContent,
        chapterIndex: Int,
        highlights: List<AnnotationEntity>,
    ): Map<Int, List<HighlightSpan>> {
        val chapter = content.chapters.getOrNull(chapterIndex) ?: return emptyMap()
        if (highlights.isEmpty()) return emptyMap()
        val blocks = chapter.blocks
        if (blocks.isEmpty()) return emptyMap()

        val result = HashMap<Int, MutableList<HighlightSpan>>()

        fun addSpan(blockIdx: Int, highlightId: Long, color: HighlightColor, start: Int, end: Int) {
            val textBlock = blocks.getOrNull(blockIdx) as? Block.Text ?: return
            val len = textBlock.text.text.length
            val safeStart = start.coerceIn(0, len)
            val safeEnd = end.coerceIn(safeStart, len)
            if (safeEnd <= safeStart) return
            result.getOrPut(blockIdx) { ArrayList() }.add(
                HighlightSpan(
                    highlightId = highlightId,
                    color = color,
                    start = safeStart,
                    end = safeEnd,
                ),
            )
        }

        for (hl in highlights) {
            if (hl.type != AnnotationType.HIGHLIGHT) continue
            val posObj = AnnotationHelpers.parsePositionObject(hl.positionJson) ?: continue
            val sectionIndex = (posObj["sectionIndex"] as? JsonPrimitive)?.intOrNull
            val cfi = (posObj["cfi"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            val cfiLocator = if (cfi != null) BookLocations.locatorFromCfi(content, cfi, sectionIndex) else null

            val targetChapter = cfiLocator?.chapter ?: sectionIndex
            if (targetChapter != null && targetChapter != chapterIndex) continue
            if (targetChapter == null) {
                val fraction = (posObj["fraction"] as? JsonPrimitive)?.doubleOrNull ?: continue
                if (content.locatorForFraction(fraction).chapter != chapterIndex) continue
            }

            val color = HighlightColor.fromKey(hl.color)
            val blockIndex = (posObj["blockIndex"] as? JsonPrimitive)?.intOrNull
            val startOffset = (posObj["startOffset"] as? JsonPrimitive)?.intOrNull
            val endOffset = (posObj["endOffset"] as? JsonPrimitive)?.intOrNull
            val endBlockIndex = (posObj["endBlockIndex"] as? JsonPrimitive)?.intOrNull
            val endCharOffset = (posObj["endCharOffset"] as? JsonPrimitive)?.intOrNull

            // 1. Exact Android-stored multi-block range
            if (blockIndex != null && startOffset != null && endBlockIndex != null && endCharOffset != null && endBlockIndex > blockIndex) {
                for (b in blockIndex..endBlockIndex.coerceAtMost(blocks.lastIndex)) {
                    val tb = blocks.getOrNull(b) as? Block.Text ?: continue
                    val s = if (b == blockIndex) startOffset else 0
                    val e = if (b == endBlockIndex) endCharOffset else tb.text.text.length
                    addSpan(b, hl.id, color, s, e)
                }
                continue
            }

            // 2. Exact Android-stored single-block range
            if (blockIndex != null && startOffset != null && endOffset != null && endOffset > startOffset) {
                addSpan(blockIndex, hl.id, color, startOffset, endOffset)
                continue
            }

            // 3. Web-created CFI / section highlight — match selected_text near the CFI locator
            val quote = hl.selectedText?.trim().orEmpty()
            if (quote.isEmpty()) continue

            val hintBlock = cfiLocator?.block ?: blockIndex ?: 0
            val hintOffset = cfiLocator?.charOffset ?: 0
            val matched = matchQuoteInChapterBlocks(blocks, quote, hintBlock, hintOffset)
            for ((bIdx, s, e) in matched) {
                addSpan(bIdx, hl.id, color, s, e)
            }
        }

        return result.mapValues { (_, list) ->
            list.sortedWith(compareBy<HighlightSpan> { it.start }.thenByDescending { it.end - it.start })
        }
    }

    /**
     * Resolves TXT highlights into per-paragraph spans, matching Mythos Web `engine-txt.js`.
     */
    fun resolveTxtHighlights(
        paragraphs: List<String>,
        highlights: List<AnnotationEntity>,
    ): Map<Int, List<HighlightSpan>> {
        if (paragraphs.isEmpty() || highlights.isEmpty()) return emptyMap()
        val result = HashMap<Int, MutableList<HighlightSpan>>()

        for (hl in highlights) {
            if (hl.type != AnnotationType.HIGHLIGHT) continue
            val posObj = AnnotationHelpers.parsePositionObject(hl.positionJson) ?: continue
            val paraIdx = (posObj["paraIndex"] as? JsonPrimitive)?.intOrNull ?: continue
            val raw = paragraphs.getOrNull(paraIdx) ?: continue

            var start = (posObj["startOffset"] as? JsonPrimitive)?.intOrNull ?: -1
            var end = (posObj["endOffset"] as? JsonPrimitive)?.intOrNull ?: -1
            if (start < 0 || end <= start) {
                val quote = hl.selectedText?.trim().orEmpty()
                if (quote.isNotEmpty()) {
                    val idx = raw.indexOf(quote)
                    if (idx >= 0) {
                        start = idx
                        end = idx + quote.length
                    } else {
                        val flex = findWhitespaceFlexibleRange(raw, quote)
                        if (flex != null) {
                            start = flex.first
                            end = flex.second
                        }
                    }
                }
            }

            val safeStart = start.coerceIn(0, raw.length)
            val safeEnd = end.coerceIn(safeStart, raw.length)
            if (safeEnd > safeStart) {
                result.getOrPut(paraIdx) { ArrayList() }.add(
                    HighlightSpan(
                        highlightId = hl.id,
                        color = HighlightColor.fromKey(hl.color),
                        start = safeStart,
                        end = safeEnd,
                    ),
                )
            }
        }

        return result.mapValues { (_, list) ->
            list.sortedWith(compareBy<HighlightSpan> { it.start }.thenByDescending { it.end - it.start })
        }
    }

    private fun matchQuoteInChapterBlocks(
        blocks: List<Block>,
        quote: String,
        hintBlock: Int,
        hintOffset: Int,
    ): List<Triple<Int, Int, Int>> {
        // Order candidate blocks by distance from the CFI hint block so repeated phrases match the right place.
        val candidateOrder = buildList {
            val clamped = hintBlock.coerceIn(0, blocks.lastIndex)
            add(clamped)
            var delta = 1
            while (clamped - delta >= 0 || clamped + delta <= blocks.lastIndex) {
                if (clamped + delta <= blocks.lastIndex) add(clamped + delta)
                if (clamped - delta >= 0) add(clamped - delta)
                delta++
            }
        }

        // Single-block exact or whitespace-flexible match
        for (bIdx in candidateOrder) {
            val tb = blocks.getOrNull(bIdx) as? Block.Text ?: continue
            val text = tb.text.text
            val searchFrom = if (bIdx == hintBlock && hintOffset in 0..text.length) {
                (hintOffset - 8).coerceAtLeast(0)
            } else {
                0
            }
            val direct = text.indexOf(quote, startIndex = searchFrom)
                .takeIf { it >= 0 }
                ?: text.indexOf(quote)
            if (direct >= 0) {
                return listOf(Triple(bIdx, direct, direct + quote.length))
            }
            val flex = findWhitespaceFlexibleRange(text, quote)
            if (flex != null) {
                return listOf(Triple(bIdx, flex.first, flex.second))
            }
        }

        // Multi-block window around hintBlock (e.g. a quote spanning two adjacent paragraphs)
        val winStart = (hintBlock - 2).coerceAtLeast(0)
        val winEnd = (hintBlock + 5).coerceAtMost(blocks.lastIndex)
        val textBlocks = (winStart..winEnd).mapNotNull { idx ->
            (blocks[idx] as? Block.Text)?.let { idx to it.text.text }
        }
        if (textBlocks.size >= 2) {
            val combined = StringBuilder()
            val bounds = ArrayList<Triple<Int, Int, Int>>(textBlocks.size)
            textBlocks.forEachIndexed { i, (bIdx, txt) ->
                if (i > 0) combined.append(' ')
                val s = combined.length
                combined.append(txt)
                bounds.add(Triple(bIdx, s, combined.length))
            }
            val match = findWhitespaceFlexibleRange(combined.toString(), quote)
            if (match != null) {
                val out = ArrayList<Triple<Int, Int, Int>>()
                for ((bIdx, bStart, bEnd) in bounds) {
                    val overlapStart = maxOf(match.first, bStart)
                    val overlapEnd = minOf(match.second, bEnd)
                    if (overlapEnd > overlapStart) {
                        out.add(Triple(bIdx, overlapStart - bStart, overlapEnd - bStart))
                    }
                }
                if (out.isNotEmpty()) return out
            }
        }

        return emptyList()
    }

    /**
     * Finds [needle] inside [haystack] while treating any run of whitespace characters as equivalent
     * to a single space, returning exact `(startIndex, endIndex)` bounds in [haystack].
     */
    internal fun findWhitespaceFlexibleRange(haystack: String, needle: String): Pair<Int, Int>? {
        val normNeedle = normalizeWhitespace(needle)
        if (normNeedle.isEmpty()) return null

        val normChars = StringBuilder(haystack.length)
        val origStartForNorm = IntArray(haystack.length + 1)
        val origEndForNorm = IntArray(haystack.length + 1)
        var inSpace = false
        var i = 0
        while (i < haystack.length) {
            val ch = haystack[i]
            if (ch.isWhitespace()) {
                if (normChars.isNotEmpty() && !inSpace) {
                    val pos = normChars.length
                    origStartForNorm[pos] = i
                    origEndForNorm[pos] = i + 1
                    normChars.append(' ')
                    inSpace = true
                } else if (inSpace && normChars.isNotEmpty()) {
                    origEndForNorm[normChars.length - 1] = i + 1
                }
            } else {
                val pos = normChars.length
                origStartForNorm[pos] = i
                origEndForNorm[pos] = i + 1
                normChars.append(ch)
                inSpace = false
            }
            i++
        }
        val normalizedHaystack = normChars.toString().trimEnd()
        val matchIdx = normalizedHaystack.indexOf(normNeedle)
        if (matchIdx < 0) return null
        val matchLastNormIdx = matchIdx + normNeedle.length - 1
        val origStart = origStartForNorm[matchIdx]
        val origEnd = origEndForNorm[matchLastNormIdx]
        return if (origEnd > origStart) origStart to origEnd else null
    }

    private fun normalizeWhitespace(input: String): String {
        val sb = StringBuilder(input.length)
        var inSpace = false
        for (ch in input.trim()) {
            if (ch.isWhitespace()) {
                if (!inSpace) {
                    sb.append(' ')
                    inSpace = true
                }
            } else {
                sb.append(ch)
                inSpace = false
            }
        }
        return sb.toString()
    }
}
