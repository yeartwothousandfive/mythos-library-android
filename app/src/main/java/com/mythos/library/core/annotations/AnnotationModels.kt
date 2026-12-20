package com.mythos.library.core.annotations

import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

object AnnotationType {
    const val BOOKMARK = "bookmark"
    const val HIGHLIGHT = "highlight"
    const val NOTE = "note"

    const val MAX_LABEL_CHARS = 255
    const val MAX_TITLE_CHARS = 255
    const val MAX_SELECTED_TEXT_CHARS = 4000
    const val MAX_NOTE_CHARS = 12000
}

/**
 * Canonical Mythos Library highlight palette — identical keys, labels, and hex values to Mythos Web.
 */
enum class HighlightColor(
    val key: String,
    val label: String,
    val swatchArgb: Long,
) {
    AMBER("amber", "Amber", 0xFFE0A938L),
    SAGE("sage", "Sage", 0xFF5EA878L),
    SKY("sky", "Sky", 0xFF5698DCL),
    ROSE("rose", "Rose", 0xFFD96C85L),
    VIOLET("violet", "Violet", 0xFF9C7AE0L),
    ;

    companion object {
        fun fromKey(raw: String?): HighlightColor {
            val normalized = raw?.trim()?.lowercase() ?: return AMBER
            return entries.firstOrNull { it.key == normalized } ?: AMBER
        }
    }
}

enum class NotebookTypeFilter(val key: String, val label: String) {
    ALL("all", "All"),
    HIGHLIGHT(AnnotationType.HIGHLIGHT, "Highlights"),
    NOTE(AnnotationType.NOTE, "Notes"),
    BOOKMARK(AnnotationType.BOOKMARK, "Bookmarks"),
}

/**
 * Pure-JVM helpers for annotation filtering, bookmark proximity, position jump checks,
 * date formatting, and Markdown export (matching Mythos Web).
 */
object AnnotationHelpers {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val LINE_BREAK_REGEX = Regex("\\R")
    private val EXPORT_UTC_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneOffset.UTC)

    fun parsePositionObject(positionJson: String?): JsonObject? {
        if (positionJson.isNullOrBlank()) return null
        return runCatching { Json.parseToJsonElement(positionJson) as? JsonObject }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns true when an annotation carries a real reader anchor (not a manual quote-only highlight).
     */
    fun isJumpablePosition(positionJson: String?): Boolean {
        val obj = parsePositionObject(positionJson) ?: return false
        val manual = (obj["manual"] as? JsonPrimitive)?.booleanOrNull == true
        return !manual
    }

    /**
     * Formats server UTC timestamps (`YYYY-MM-DD HH:MM:SS` or ISO-8601) into concise `YYYY-MM-DD`.
     */
    fun formatShortDate(rawUtc: String?): String {
        val trimmed = rawUtc?.trim().orEmpty()
        return if (trimmed.length >= 10) trimmed.substring(0, 10) else trimmed
    }

    /**
     * Matches Mythos Web `isNearBookmark`: compares page, comic index, TXT paragraph (±1),
     * exact CFI, or fractional progress (< 0.5%).
     */
    fun isNearBookmark(
        bookmarkPositionJson: String?,
        currentPositionJson: String?,
        currentFraction: Double,
    ): Boolean {
        val bm = parsePositionObject(bookmarkPositionJson) ?: return false
        val cur = parsePositionObject(currentPositionJson) ?: return false

        val bmPage = (bm["page"] as? JsonPrimitive)?.intOrNull
        val curPage = (cur["page"] as? JsonPrimitive)?.intOrNull
        if (bmPage != null && curPage != null) return bmPage == curPage

        val bmIdx = (bm["index"] as? JsonPrimitive)?.intOrNull
        val curIdx = (cur["index"] as? JsonPrimitive)?.intOrNull
        if (bmIdx != null && curIdx != null) return bmIdx == curIdx

        val bmPara = (bm["paraIndex"] as? JsonPrimitive)?.intOrNull
        val curPara = (cur["paraIndex"] as? JsonPrimitive)?.intOrNull
        if (bmPara != null && curPara != null) return abs(bmPara - curPara) <= 1

        val bmCfi = (bm["cfi"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        val curCfi = (cur["cfi"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        if (bmCfi != null && curCfi != null && bmCfi == curCfi) return true

        val bmFraction = (bm["fraction"] as? JsonPrimitive)?.doubleOrNull
        if (bmFraction != null && bmFraction.isFinite() && currentFraction.isFinite()) {
            return abs(bmFraction - currentFraction) < 0.005
        }
        return false
    }

    /**
     * Filters cross-library annotations using the same rules as Mythos Web's Personal Notebook:
     * type filter, highlight color filter, book filter, and multi-word case-insensitive search.
     */
    fun filterAnnotations(
        items: List<AnnotationEntity>,
        booksById: Map<Long, BookEntity>,
        typeFilter: NotebookTypeFilter = NotebookTypeFilter.ALL,
        colorFilter: HighlightColor? = null,
        bookIdFilter: Long? = null,
        query: String = "",
    ): List<AnnotationEntity> {
        val terms = query.trim()
            .lowercase()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }

        return items.filter { item ->
            if (bookIdFilter != null && item.bookId != bookIdFilter) return@filter false

            when (typeFilter) {
                NotebookTypeFilter.ALL -> {
                    if (colorFilter != null && item.type != AnnotationType.HIGHLIGHT) return@filter false
                }
                NotebookTypeFilter.HIGHLIGHT -> if (item.type != AnnotationType.HIGHLIGHT) return@filter false
                NotebookTypeFilter.NOTE -> if (item.type != AnnotationType.NOTE) return@filter false
                NotebookTypeFilter.BOOKMARK -> if (item.type != AnnotationType.BOOKMARK) return@filter false
            }

            if (colorFilter != null && item.type == AnnotationType.HIGHLIGHT) {
                if (HighlightColor.fromKey(item.color) != colorFilter) return@filter false
            }

            if (terms.isNotEmpty()) {
                val bookTitle = booksById[item.bookId]?.title.orEmpty()
                val haystack = buildString {
                    append(bookTitle).append(' ')
                    append(item.selectedText.orEmpty()).append(' ')
                    append(item.note.orEmpty()).append(' ')
                    append(item.title.orEmpty()).append(' ')
                    append(item.body.orEmpty()).append(' ')
                    append(item.label.orEmpty()).append(' ')
                    append(item.locationLabel.orEmpty())
                }.lowercase()
                if (!terms.all { haystack.contains(it) }) return@filter false
            }

            true
        }
    }

    /**
     * Generates a clean Markdown export for a book's highlights, notes, and bookmarks,
     * mirroring Mythos Web's `AnnotationRepository::exportBookMarkdown`.
     */
    fun exportBookMarkdown(
        bookTitle: String,
        authorsDisplay: String,
        annotations: List<AnnotationEntity>,
        exportedAtUtc: String = EXPORT_UTC_FMT.format(Instant.now()),
    ): String {
        val highlights = annotations.filter { it.type == AnnotationType.HIGHLIGHT }
        val notes = annotations.filter { it.type == AnnotationType.NOTE }
        val bookmarks = annotations.filter { it.type == AnnotationType.BOOKMARK }

        val lines = mutableListOf<String>()
        lines += "# $bookTitle"
        if (authorsDisplay.isNotBlank()) {
            lines += "_By ${authorsDisplay.trim()}_"
        }
        lines += ""
        lines += "Exported from Mythos Library on $exportedAtUtc UTC."
        lines += ""

        if (highlights.isNotEmpty()) {
            lines += "## Highlights (${highlights.size})"
            lines += ""
            for (hl in highlights) {
                val quote = hl.selectedText.orEmpty()
                for (qLine in quote.split(LINE_BREAK_REGEX)) {
                    lines += "> $qLine"
                }
                lines += ""
                val commentary = hl.note?.trim().orEmpty()
                if (commentary.isNotEmpty()) {
                    lines += commentary
                    lines += ""
                }
                val meta = listOfNotNull(
                    HighlightColor.fromKey(hl.color).label,
                    hl.locationLabel?.takeIf { it.isNotBlank() },
                    formatShortDate(hl.createdAt).takeIf { it.isNotBlank() },
                )
                if (meta.isNotEmpty()) {
                    lines += "— _${meta.joinToString(" · ")}_"
                    lines += ""
                }
            }
        }

        if (notes.isNotEmpty()) {
            lines += "## Notes (${notes.size})"
            lines += ""
            for (note in notes) {
                val heading = note.title?.takeIf { it.isNotBlank() } ?: "Note"
                lines += "### $heading"
                val meta = listOfNotNull(
                    note.locationLabel?.takeIf { it.isNotBlank() },
                    formatShortDate(note.updatedAt ?: note.createdAt).takeIf { it.isNotBlank() },
                )
                if (meta.isNotEmpty()) {
                    lines += "_${meta.joinToString(" · ")}_"
                }
                lines += ""
                lines += note.body.orEmpty()
                lines += ""
            }
        }

        if (bookmarks.isNotEmpty()) {
            lines += "## Bookmarks (${bookmarks.size})"
            lines += ""
            for (bm in bookmarks) {
                val label = bm.label?.takeIf { it.isNotBlank() } ?: bm.locationLabel ?: "Bookmark"
                val loc = bm.locationLabel?.takeIf { it.isNotBlank() && it != label }?.let { " ($it)" }.orEmpty()
                val date = formatShortDate(bm.createdAt)
                lines += "- **$label**$loc — $date"
            }
            lines += ""
        }

        if (highlights.isEmpty() && notes.isEmpty() && bookmarks.isEmpty()) {
            lines += "_No bookmarks, highlights, or notes saved for this book yet._"
            lines += ""
        }

        return lines.joinToString("\n")
    }
}
