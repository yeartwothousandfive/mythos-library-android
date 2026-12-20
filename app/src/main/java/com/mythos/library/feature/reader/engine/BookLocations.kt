package com.mythos.library.feature.reader.engine

/**
 * Pure-JVM helpers that convert between internal [Locator]s and the reading-position formats
 * shared with the Mythos Library web reader (`position_json`).
 *
 * The web reader writes `{ "cfi": "...", "sectionIndex": 7, "fraction": 0.42 }` for reflowable
 * EPUB/MOBI books and resolves positions by CFI first, then whole-book fraction, then section.
 * Native Android produces element-level EPUB CFIs from the XHTML paths recorded by
 * [HtmlBlockParser] so a web session can land on the same paragraph; for MOBI/AZW3 (where a CFI
 * path has no meaning) it leaves `cfi` null and relies on `sectionIndex` + `fraction`.
 */
object BookLocations {

    private val CFI_STEP = Regex("/(\\d+)(?:\\[[^\\]]*\\])?(?::(\\d+))?")
    private val WHITESPACE = Regex("\\s+")

    /** Builds an `epubcfi(...)` pointing at [locator], or null when the format/block has no CFI. */
    fun cfiFor(content: BookContent, locator: Locator): String? {
        if (content.format != BookFormat.EPUB) return null
        val chapter = content.chapters.getOrNull(locator.chapter) ?: return null
        val block = chapter.blocks.getOrNull(locator.block) ?: return null
        val path = block.path ?: return null
        if (path.isEmpty()) return null
        val spineStep = 2 * (locator.chapter + 1)
        val pathSteps = buildString {
            append("/6/").append(spineStep).append('!')
            for (index in path) append('/').append(2 * (index + 1))
            if (block is Block.Text) {
                val offset = locator.charOffset.coerceIn(0, block.text.text.length)
                append("/1:").append(offset)
            }
        }
        return "epubcfi($pathSteps)"
    }

    /**
     * Builds a range `epubcfi(parent,start,end)` spanning [startLocator]..[endLocator] within the
     * same chapter so foliate-js on Mythos Web can render Android-created highlights inline.
     */
    fun rangeCfiFor(content: BookContent, startLocator: Locator, endLocator: Locator): String? {
        if (content.format != BookFormat.EPUB) return null
        if (startLocator.chapter != endLocator.chapter) return cfiFor(content, startLocator)
        val chapter = content.chapters.getOrNull(startLocator.chapter) ?: return null
        val startBlock = chapter.blocks.getOrNull(startLocator.block) as? Block.Text ?: return cfiFor(content, startLocator)
        val endBlock = chapter.blocks.getOrNull(endLocator.block) as? Block.Text ?: return cfiFor(content, startLocator)
        val startPath = startBlock.path?.takeIf { it.isNotEmpty() } ?: return null
        val endPath = endBlock.path?.takeIf { it.isNotEmpty() } ?: return null

        val safeStart = startLocator.charOffset.coerceIn(0, startBlock.text.text.length)
        val safeEnd = endLocator.charOffset.coerceIn(0, endBlock.text.text.length)
        val spineStep = 2 * (startLocator.chapter + 1)

        var commonLen = 0
        val maxCommon = minOf(startPath.size, endPath.size)
        while (commonLen < maxCommon && startPath[commonLen] == endPath[commonLen]) {
            commonLen++
        }

        val parentPart = buildString {
            append("/6/").append(spineStep).append('!')
            for (i in 0 until commonLen) append('/').append(2 * (startPath[i] + 1))
        }
        val startPart = buildString {
            for (i in commonLen until startPath.size) append('/').append(2 * (startPath[i] + 1))
            append("/1:").append(safeStart)
        }
        val endPart = buildString {
            for (i in commonLen until endPath.size) append('/').append(2 * (endPath[i] + 1))
            append("/1:").append(safeEnd)
        }
        return "epubcfi($parentPart,$startPart,$endPart)"
    }

    /**
     * Resolves a web-written point or range CFI against the parsed document. Returns null when
     * the CFI cannot be understood so the caller can fall back to fraction/section.
     */
    fun locatorFromCfi(content: BookContent, cfi: String, sectionHint: Int? = null): Locator? {
        if (content.format != BookFormat.EPUB) return null
        val unwrapped = cfi.trim()
            .removePrefix("epubcfi(")
            .removeSuffix(")")
        if (unwrapped.isEmpty()) return null

        // Range CFIs have the form `parent,start,end` — collapse to `parent + start` so we keep
        // the start-node path steps and character offset instead of stopping at the common ancestor.
        val expression = if (unwrapped.contains(',')) {
            val segments = unwrapped.split(',')
            val parent = segments.getOrNull(0).orEmpty()
            val startSeg = segments.getOrNull(1).orEmpty()
            parent + startSeg
        } else {
            unwrapped
        }
        if (expression.isEmpty()) return null

        val parts = expression.split('!')
        val spinePart = parts.firstOrNull().orEmpty()
        val contentPart = parts.getOrNull(1).orEmpty()

        val spineIndex = parseSpineIndex(spinePart)
        val chapterIndex = (spineIndex ?: sectionHint)?.takeIf { it in content.chapters.indices } ?: return null
        val chapter = content.chapters[chapterIndex]
        if (chapter.blocks.isEmpty()) return Locator(chapterIndex, 0, 0)
        if (contentPart.isEmpty()) return Locator(chapterIndex, 0, 0)

        val targetPath = ArrayList<Int>()
        var textOffset = 0
        for (match in CFI_STEP.findAll(contentPart)) {
            val step = match.groupValues[1].toIntOrNull() ?: continue
            val offset = match.groupValues[2].toIntOrNull()
            if (step % 2 == 0 && step >= 2) {
                targetPath.add(step / 2 - 1)
            } else if (offset != null) {
                textOffset = offset
            }
        }
        if (targetPath.isEmpty()) return Locator(chapterIndex, 0, 0)

        val blockIndex = findBlockForPath(chapter.blocks, targetPath)
        val block = chapter.blocks.getOrNull(blockIndex)
        val offset = if (block is Block.Text) {
            textOffset.coerceIn(0, block.text.text.length)
        } else {
            0
        }
        return Locator(chapterIndex, blockIndex, offset)
    }

    fun locatorFromFraction(content: BookContent, fraction: Double, chapterHint: Int? = null): Locator =
        content.locatorForFraction(fraction, chapterHint)

    /**
     * Resolves a parsed position JSON using the same priority as Mythos Web:
     * non-empty CFI, then finite whole-book fraction, then section index.
     */
    fun resolvePosition(
        content: BookContent,
        cfi: String? = null,
        sectionIndex: Int? = null,
        fraction: Double? = null,
    ): Locator? {
        if (!cfi.isNullOrBlank()) {
            locatorFromCfi(content, cfi, sectionIndex)?.let { return it }
        }
        if (fraction != null && fraction.isFinite()) {
            return content.locatorForFraction(fraction, null)
        }
        val section = sectionIndex ?: return null
        if (section !in content.chapters.indices) return null
        return Locator(section.coerceAtLeast(0), 0, 0)
    }

    /** Serializes the reflowable position schema shared with Mythos Web (`cfi`, `sectionIndex`, `fraction`). */
    fun encodePosition(content: BookContent, locator: Locator): String {
        val cfi = cfiFor(content, locator)
        val cfiJson = if (cfi == null) "null" else "\"${escapeJson(cfi)}\""
        val fraction = content.fractionOf(locator).coerceIn(0.0, 1.0)
        return "{\"cfi\":$cfiJson,\"sectionIndex\":${locator.chapter},\"fraction\":$fraction}"
    }

    /**
     * Serializes a reflowable highlight range position compatible with both Mythos Web (foliate-js
     * reads `cfi`, `sectionIndex`, `fraction`) and Mythos Android (exact block/character offsets).
     */
    fun encodeHighlightPosition(
        content: BookContent,
        chapterIndex: Int,
        startBlock: Int,
        startOffset: Int,
        endBlock: Int,
        endOffset: Int,
    ): String {
        val startLocator = Locator(chapterIndex, startBlock, startOffset)
        val endLocator = Locator(chapterIndex, endBlock, endOffset)
        val cfi = rangeCfiFor(content, startLocator, endLocator)
        val cfiJson = if (cfi == null) "null" else "\"${escapeJson(cfi)}\""
        val fraction = content.fractionOf(startLocator).coerceIn(0.0, 1.0)
        return buildString {
            append("{\"cfi\":").append(cfiJson)
            append(",\"sectionIndex\":").append(chapterIndex)
            append(",\"fraction\":").append(fraction)
            append(",\"blockIndex\":").append(startBlock)
            append(",\"startOffset\":").append(startOffset)
            append(",\"endOffset\":").append(if (startBlock == endBlock) endOffset else startOffset)
            if (endBlock != startBlock) {
                append(",\"endBlockIndex\":").append(endBlock)
                append(",\"endCharOffset\":").append(endOffset)
            }
            append('}')
        }
    }

    /** Human-readable chapter label shared by the progress overlay and bookmarks. */
    fun labelFor(content: BookContent, locator: Locator): String {
        val chapter = content.chapters.getOrNull(locator.chapter)
        val candidates = content.toc.filter { it.chapter == locator.chapter && it.label.isNotBlank() }
        val containing = candidates.mapNotNull { entry ->
            val anchorBlock = content.blockForAnchor(locator.chapter, entry.anchor) ?: return@mapNotNull null
            if (anchorBlock <= locator.block) entry to anchorBlock else null
        }.maxByOrNull { it.second }?.first
        val toc = containing
            ?: candidates.firstOrNull { entry ->
                val anchorBlock = content.blockForAnchor(locator.chapter, entry.anchor)
                anchorBlock == null || anchorBlock <= locator.block
            }
            ?: candidates.firstOrNull()
        if (toc != null) return toc.label.trim()
        val title = chapter?.title?.replace(WHITESPACE, " ")?.trim().orEmpty()
        if (title.isNotEmpty()) return title
        return "Section ${locator.chapter + 1} / ${content.chapters.size.coerceAtLeast(1)}"
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(String.format("\\u%04x", ch.code)) else append(ch)
            }
        }
    }

    private fun parseSpineIndex(spinePart: String): Int? {
        val steps = CFI_STEP.findAll(spinePart).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        val spineStep = steps.lastOrNull { it % 2 == 0 } ?: return null
        val index = spineStep / 2 - 1
        return index.takeIf { it >= 0 }
    }

    private fun findBlockForPath(blocks: List<Block>, target: List<Int>): Int {
        // A CFI can point at an inline element nested inside a block (e.g. a <span> inside <p>).
        // Prefer the deepest block whose element path is a prefix of the target CFI path.
        var bestIndex = -1
        var bestLength = -1
        for (index in blocks.indices) {
            val path = blocks[index].path ?: continue
            if (path.size > target.size) continue
            var matches = true
            for (i in path.indices) {
                if (path[i] != target[i]) {
                    matches = false
                    break
                }
            }
            if (matches && path.size > bestLength) {
                bestIndex = index
                bestLength = path.size
            }
        }
        if (bestIndex >= 0) return bestIndex

        // Otherwise choose the first block at or after the target in document order.
        for (index in blocks.indices) {
            val path = blocks[index].path?.toList() ?: continue
            if (comparePaths(path, target) >= 0) return index
        }
        return blocks.indexOfLast { it.path != null }.takeIf { it >= 0 } ?: 0
    }

    /** Lexicographic element-path comparison where an ancestor sorts before its descendants. */
    private fun comparePaths(a: List<Int>, b: List<Int>): Int {
        val limit = minOf(a.size, b.size)
        for (i in 0 until limit) {
            val cmp = a[i].compareTo(b[i])
            if (cmp != 0) return cmp
        }
        return a.size.compareTo(b.size)
    }
}
