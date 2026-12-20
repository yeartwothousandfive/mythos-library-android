package com.mythos.library.core.sync

import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.CollectionEntity
import com.mythos.library.core.database.ReadingProgressEntity
import com.mythos.library.core.database.SeriesEntity
import com.mythos.library.core.database.SmartShelfEntity
import com.mythos.library.core.network.AnnotationItemDto
import com.mythos.library.core.network.BookDetailDto
import com.mythos.library.core.network.CollectionDto
import com.mythos.library.core.network.FlexibleBooleanSerializer
import com.mythos.library.core.network.SeriesDto
import com.mythos.library.core.network.SmartShelfDto
import com.mythos.library.core.network.SyncAnnotationsDto
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

object SyncMappers {

    fun parseFlexibleBoolean(element: JsonElement?): Boolean =
        FlexibleBooleanSerializer.parse(element)

    fun extractNames(elements: List<JsonElement>): List<String> = elements.mapNotNull { el ->
        when (el) {
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonObject -> (el["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    fun toBookEntity(dto: BookDetailDto): BookEntity {
        val latestProgress = dto.progressByFormat.values
            .maxByOrNull { it.updatedAt }
            ?.progressPercent
        return BookEntity(
            id = dto.id,
            title = dto.title,
            subtitle = dto.subtitle,
            authorsDisplay = extractNames(dto.authors).joinToString(", "),
            seriesId = dto.seriesId,
            seriesName = dto.seriesName,
            seriesVolume = dto.seriesVolume,
            description = dto.description,
            publisher = dto.publisher,
            publicationDate = dto.publicationDate,
            language = dto.language,
            isbn = dto.isbn,
            hasCover = dto.hasCover,
            coverUrl = dto.coverUrl,
            personalRating = dto.personalRating,
            readingStatus = dto.readingStatus,
            isFavorite = parseFlexibleBoolean(dto.isFavorite),
            progressPercent = latestProgress,
            lastOpenedAt = dto.lastOpenedAt,
            createdAt = dto.createdAt,
            updatedAt = dto.updatedAt,
        )
    }

    fun toBookFileEntities(dto: BookDetailDto): List<BookFileEntity> = dto.files.map { file ->
        BookFileEntity(
            id = file.id,
            bookId = dto.id,
            format = file.format,
            originalFilename = file.originalFilename,
            mimeType = file.mimeType,
            fileSizeBytes = file.fileSizeBytes,
            sha256Checksum = file.sha256Checksum,
            isPrimary = parseFlexibleBoolean(file.isPrimary),
        )
    }

    fun toProgressEntities(dto: BookDetailDto): List<ReadingProgressEntity> =
        dto.progressByFormat.entries.mapNotNull { (format, p) ->
            val posJson = p.position?.takeIf { it.isNotEmpty() }?.toString() ?: return@mapNotNull null
            ReadingProgressEntity(
                bookId = dto.id,
                bookFileId = p.bookFileId,
                format = format,
                positionJson = posJson,
                locationLabel = p.locationLabel,
                progressPercent = p.progressPercent,
                updatedAt = p.updatedAt,
            )
        }

    fun toAnnotationEntity(dto: AnnotationItemDto, fallbackType: String): AnnotationEntity =
        AnnotationEntity(
            id = dto.id,
            bookId = dto.bookId,
            bookFileId = dto.bookFileId,
            type = dto.type.ifBlank { fallbackType },
            format = dto.format,
            label = dto.label,
            title = dto.title,
            body = dto.body,
            selectedText = dto.selectedText,
            color = dto.color,
            note = dto.note,
            positionJson = dto.position?.takeIf { it.isNotEmpty() }?.toString(),
            locationLabel = dto.locationLabel,
            createdAt = dto.createdAt,
            updatedAt = dto.updatedAt,
        )

    fun toAnnotationEntities(dto: SyncAnnotationsDto): List<AnnotationEntity> =
        buildList(dto.bookmarks.size + dto.highlights.size + dto.notes.size) {
            dto.bookmarks.forEach { add(toAnnotationEntity(it, AnnotationType.BOOKMARK)) }
            dto.highlights.forEach { add(toAnnotationEntity(it, AnnotationType.HIGHLIGHT)) }
            dto.notes.forEach { add(toAnnotationEntity(it, AnnotationType.NOTE)) }
        }

    fun toCollectionEntity(dto: CollectionDto) = CollectionEntity(
        id = dto.id,
        name = dto.name,
        description = dto.description,
        bookCount = dto.bookCount,
    )

    fun toSeriesEntity(dto: SeriesDto) = SeriesEntity(
        id = dto.id,
        name = dto.name,
        description = dto.description,
        bookCount = dto.bookCount,
    )

    fun toSmartShelfEntity(dto: SmartShelfDto) = SmartShelfEntity(
        id = dto.id,
        name = dto.name,
        description = dto.description,
        bookCount = dto.bookCount,
    )

    fun normalizeUtcTimestamp(raw: String?): String =
        raw?.trim().orEmpty().replace('T', ' ').removeSuffix("Z").trim()

    /**
     * Returns true when an incoming server progress snapshot should replace the local Room row.
     * Prevents a concurrent `/api/v1/sync` snapshot taken before an in-flight `POST /progress`
     * commit from downgrading the newer server-confirmed `updated_at`.
     */
    fun shouldOverwriteProgress(existingUpdatedAt: String?, incomingUpdatedAt: String?): Boolean {
        val existing = normalizeUtcTimestamp(existingUpdatedAt)
        val incoming = normalizeUtcTimestamp(incomingUpdatedAt)
        if (existing.isEmpty()) return true
        if (incoming.isEmpty()) return false
        return incoming >= existing
    }

    /**
     * Returns the newer of two server-issued UTC timestamps, or null if both are blank.
     */
    fun latestTimestamp(first: String?, second: String?): String? {
        val firstTrimmed = first?.trim()?.takeIf { it.isNotEmpty() }
        val secondTrimmed = second?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            firstTrimmed == null -> secondTrimmed
            secondTrimmed == null -> firstTrimmed
            normalizeUtcTimestamp(secondTrimmed) > normalizeUtcTimestamp(firstTrimmed) -> secondTrimmed
            else -> firstTrimmed
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}
