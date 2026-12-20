package com.mythos.library.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["title"]),
        Index(value = ["readingStatus"]),
        Index(value = ["lastOpenedAt"]),
    ],
)
data class BookEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val subtitle: String? = null,
    val authorsDisplay: String = "",
    val seriesId: Long? = null,
    val seriesName: String? = null,
    val seriesVolume: Double? = null,
    val description: String? = null,
    val publisher: String? = null,
    val publicationDate: String? = null,
    val language: String? = null,
    val isbn: String? = null,
    val hasCover: Boolean = false,
    val coverUrl: String? = null,
    val personalRating: Int? = null,
    val readingStatus: String = "not_started",
    val isFavorite: Boolean = false,
    val progressPercent: Double? = null,
    val lastOpenedAt: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Entity(
    tableName = "book_files",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["bookId"])],
)
data class BookFileEntity(
    @PrimaryKey val id: Long,
    val bookId: Long,
    val format: String,
    val originalFilename: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256Checksum: String,
    val isPrimary: Boolean = false,
)

@Entity(
    tableName = "reading_progress",
    primaryKeys = ["bookId", "format"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ReadingProgressEntity(
    val bookId: Long,
    val bookFileId: Long? = null,
    val format: String,
    val positionJson: String,
    val locationLabel: String? = null,
    val progressPercent: Double? = null,
    val updatedAt: String,
)

@Entity(
    tableName = "annotations",
    primaryKeys = ["type", "id"],
    indices = [Index(value = ["bookId"]), Index(value = ["type"])],
)
data class AnnotationEntity(
    val id: Long,
    val bookId: Long,
    val bookFileId: Long? = null,
    val type: String, // bookmark | highlight | note
    val format: String? = null,
    val label: String? = null,
    val title: String? = null,
    val body: String? = null,
    val selectedText: String? = null,
    val color: String? = null,
    val note: String? = null,
    val positionJson: String? = null,
    val locationLabel: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val description: String? = null,
    val bookCount: Int = 0,
)

@Entity(tableName = "series")
data class SeriesEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val description: String? = null,
    val bookCount: Int = 0,
)

@Entity(tableName = "smart_shelves")
data class SmartShelfEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val description: String? = null,
    val bookCount: Int = 0,
)

@Entity(
    tableName = "downloads",
    indices = [Index(value = ["bookId"]), Index(value = ["status"])],
)
data class DownloadEntity(
    @PrimaryKey val fileId: Long,
    val bookId: Long,
    val format: String,
    val localPath: String,
    val sha256: String,
    val totalBytes: Long,
    val downloadedBytes: Long = 0L,
    val status: String, // QUEUED | DOWNLOADING | COMPLETED | FAILED
    val errorMessage: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "sync_outbox",
    indices = [Index(value = ["createdAtEpochMs"])],
)
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mutationType: String,
    val entityId: Long,
    val payloadJson: String,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val retryCount: Int = 0,
    val lastError: String? = null,
)
