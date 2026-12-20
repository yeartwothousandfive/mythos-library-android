package com.mythos.library.feature.reader.tts

import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.Locator
import kotlin.math.roundToLong

/**
 * Pure-JVM extractor that turns book chapters (EPUB/MOBI/AZW3 or TXT) into clean,
 * sentence-bounded speakable [NarratorPassage]s while preserving exact character anchors
 * for synchronized text highlighting and position sync.
 */
object NarratorPassageExtractor {

    /**
     * Paragraphs under this threshold stay as a single passage (mirroring natural paragraph cards
     * in the synced audiobook transcript). Longer paragraphs split on sentence boundaries so
     * neural synthesis remains responsive and highlighting stays focused.
     */
    const val MAX_PASSAGE_CHARS = 380
    private const val MIN_SPLIT_CHARS = 90
    private const val BASE_WORDS_PER_MINUTE = 165.0
    private const val MIN_PASSAGE_MS = 700L

    private val WORD_REGEX = Regex("\\S+")
    private val HAS_SPEAKABLE_CHAR = Regex("[\\p{L}\\p{N}]")

    fun extractChapterPassages(content: BookContent, chapterIndex: Int): List<NarratorPassage> {
        val chapter = content.chapters.getOrNull(chapterIndex) ?: return emptyList()
        return extractFromBlocks(chapterIndex, chapter.blocks)
    }

    fun extractFromBlocks(chapterIndex: Int, blocks: List<Block>): List<NarratorPassage> {
        val out = ArrayList<NarratorPassage>()
        blocks.forEachIndexed { blockIndex, block ->
            if (block !is Block.Text) return@forEachIndexed
            val raw = block.text.text
            if (raw.isBlank() || !HAS_SPEAKABLE_CHAR.containsMatchIn(raw)) return@forEachIndexed
            appendSplitText(
                out = out,
                chapterIndex = chapterIndex,
                blockIndex = blockIndex,
                raw = raw,
            )
        }
        return out
    }

    fun extractFromTxtParagraphs(paragraphs: List<String>): List<NarratorPassage> {
        val out = ArrayList<NarratorPassage>()
        paragraphs.forEachIndexed { paraIndex, raw ->
            if (raw.isBlank() || !HAS_SPEAKABLE_CHAR.containsMatchIn(raw)) return@forEachIndexed
            appendSplitText(
                out = out,
                chapterIndex = 0,
                blockIndex = paraIndex,
                raw = raw,
            )
        }
        return out
    }

    fun findPassageIndexForLocator(passages: List<NarratorPassage>, locator: Locator): Int {
        if (passages.isEmpty()) return 0
        for (i in passages.indices) {
            val p = passages[i]
            if (p.blockIndex > locator.block) return i
            if (p.blockIndex == locator.block && p.charEnd > locator.charOffset) return i
        }
        return passages.lastIndex
    }

    fun locatorForPassage(passage: NarratorPassage): Locator =
        Locator(
            chapter = passage.chapterIndex,
            block = passage.blockIndex,
            charOffset = passage.charStart,
        )

    fun estimatePassageDurationMs(wordCount: Int, speed: Float): Long {
        val safeSpeed = speed.coerceIn(0.5f, 3.0f).toDouble()
        val safeWords = wordCount.coerceAtLeast(1)
        val ms = (safeWords / BASE_WORDS_PER_MINUTE) * 60_000.0 / safeSpeed
        return ms.roundToLong().coerceAtLeast(MIN_PASSAGE_MS)
    }

    fun computeChapterTiming(
        passages: List<NarratorPassage>,
        currentIndex: Int,
        progressInPassage: Float,
        speed: Float,
    ): ChapterTiming {
        if (passages.isEmpty()) {
            return ChapterTiming(elapsedMs = 0L, remainingMs = 0L, totalMs = 0L, fraction = 0f)
        }
        val safeIdx = currentIndex.coerceIn(0, passages.lastIndex)
        val safeProgress = progressInPassage.coerceIn(0f, 1f)
        var totalMs = 0L
        var elapsedMs = 0L
        passages.forEachIndexed { i, p ->
            val dur = estimatePassageDurationMs(p.wordCount, speed)
            totalMs += dur
            when {
                i < safeIdx -> elapsedMs += dur
                i == safeIdx -> elapsedMs += (dur * safeProgress).roundToLong()
            }
        }
        val remainingMs = (totalMs - elapsedMs).coerceAtLeast(0L)
        val fraction = if (totalMs > 0L) {
            (elapsedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        return ChapterTiming(
            elapsedMs = elapsedMs,
            remainingMs = remainingMs,
            totalMs = totalMs,
            fraction = fraction,
        )
    }

    /** Finds the passage index matching a target chapter fraction (0..1) when scrubbing. */
    fun passageIndexForChapterFraction(
        passages: List<NarratorPassage>,
        fraction: Float,
        speed: Float,
    ): Int {
        if (passages.isEmpty()) return 0
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped >= 0.999f) return passages.lastIndex
        val durations = passages.map { estimatePassageDurationMs(it.wordCount, speed) }
        val total = durations.sum().coerceAtLeast(1L)
        val targetMs = (total * clamped).roundToLong()
        var acc = 0L
        for (i in durations.indices) {
            acc += durations[i]
            if (acc >= targetMs) return i
        }
        return passages.lastIndex
    }

    /**
     * Jumps forward or backward by approximately [deltaMs] across passages (for -15s / +15s controls).
     */
    fun passageIndexAfterSeekDelta(
        passages: List<NarratorPassage>,
        currentIndex: Int,
        progressInPassage: Float,
        deltaMs: Long,
        speed: Float,
    ): Int {
        if (passages.isEmpty()) return 0
        val timing = computeChapterTiming(passages, currentIndex, progressInPassage, speed)
        val targetElapsed = (timing.elapsedMs + deltaMs).coerceIn(0L, timing.totalMs)
        if (timing.totalMs <= 0L) return currentIndex.coerceIn(0, passages.lastIndex)
        val targetFraction = (targetElapsed.toFloat() / timing.totalMs.toFloat()).coerceIn(0f, 1f)
        val candidate = passageIndexForChapterFraction(passages, targetFraction, speed)
        // Ensure a deliberate -15s / +15s tap moves at least one passage when not already at an edge
        // unless we're rewinding past the beginning of a long passage.
        return when {
            deltaMs > 0L && candidate == currentIndex && currentIndex < passages.lastIndex -> currentIndex + 1
            deltaMs < 0L && candidate == currentIndex && progressInPassage < 0.2f && currentIndex > 0 -> currentIndex - 1
            else -> candidate
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    private fun appendSplitText(
        out: MutableList<NarratorPassage>,
        chapterIndex: Int,
        blockIndex: Int,
        raw: String,
    ) {
        val trimmedBounds = trimBounds(raw, 0, raw.length) ?: return
        val length = trimmedBounds.second - trimmedBounds.first
        if (length <= MAX_PASSAGE_CHARS) {
            val slice = raw.substring(trimmedBounds.first, trimmedBounds.second)
            if (HAS_SPEAKABLE_CHAR.containsMatchIn(slice)) {
                out.add(
                    NarratorPassage(
                        index = out.size,
                        chapterIndex = chapterIndex,
                        blockIndex = blockIndex,
                        charStart = trimmedBounds.first,
                        charEnd = trimmedBounds.second,
                        text = slice,
                        wordCount = WORD_REGEX.findAll(slice).count().coerceAtLeast(1),
                    ),
                )
            }
            return
        }

        var cursor = trimmedBounds.first
        val endLimit = trimmedBounds.second
        while (cursor < endLimit) {
            val remaining = endLimit - cursor
            val splitEnd = if (remaining <= MAX_PASSAGE_CHARS) {
                endLimit
            } else {
                findNaturalBreak(raw, cursor, (cursor + MAX_PASSAGE_CHARS).coerceAtMost(endLimit))
            }
            val bounds = trimBounds(raw, cursor, splitEnd)
            if (bounds != null) {
                val slice = raw.substring(bounds.first, bounds.second)
                if (HAS_SPEAKABLE_CHAR.containsMatchIn(slice)) {
                    out.add(
                        NarratorPassage(
                            index = out.size,
                            chapterIndex = chapterIndex,
                            blockIndex = blockIndex,
                            charStart = bounds.first,
                            charEnd = bounds.second,
                            text = slice,
                            wordCount = WORD_REGEX.findAll(slice).count().coerceAtLeast(1),
                        ),
                    )
                }
            }
            cursor = if (splitEnd <= cursor) (cursor + MAX_PASSAGE_CHARS).coerceAtMost(endLimit) else splitEnd
        }
    }

    private fun findNaturalBreak(text: String, start: Int, maxEnd: Int): Int {
        // 1. Prefer sentence boundary (. ! ? …) followed by whitespace or quote.
        for (i in (maxEnd - 1) downTo (start + MIN_SPLIT_CHARS)) {
            val ch = text[i]
            if (ch == '.' || ch == '!' || ch == '?' || ch == '…' || ch == '。' || ch == '！' || ch == '？') {
                var end = i + 1
                while (end < maxEnd && (text[end] == '"' || text[end] == '\'' || text[end] == '”' || text[end] == '’' || text[end] == ')')) {
                    end++
                }
                if (end >= maxEnd || text[end].isWhitespace()) {
                    return end
                }
            }
        }
        // 2. Fall back to clause boundary (; : , —).
        for (i in (maxEnd - 1) downTo (start + MIN_SPLIT_CHARS)) {
            val ch = text[i]
            if (ch == ';' || ch == ':' || ch == ',' || ch == '—') {
                return i + 1
            }
        }
        // 3. Fall back to last whitespace before maxEnd.
        for (i in (maxEnd - 1) downTo (start + 1)) {
            if (text[i].isWhitespace()) return i
        }
        return maxEnd
    }

    private fun trimBounds(text: String, start: Int, end: Int): Pair<Int, Int>? {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return if (s < e) s to e else null
    }
}
