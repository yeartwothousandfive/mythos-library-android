package com.mythos.library.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class HealthResponseDto(
    val status: String = "",
)

@Serializable
data class MobileLoginRequestDto(
    val pin: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("device_platform") val devicePlatform: String = "android",
)

@Serializable
data class MobileLoginResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    val error: String? = null,
    val reason: String? = null,
    @SerialName("attempts_until_lock") val attemptsUntilLock: Int? = null,
    @SerialName("locked_seconds") val lockedSeconds: Int? = null,
    val token: String? = null,
    @SerialName("token_id") val tokenId: Long? = null,
    @SerialName("device_name") val deviceName: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("api_version") val apiVersion: String? = null,
    @SerialName("server_time_utc") val serverTimeUtc: String? = null,
    @SerialName("max_upload_bytes") val maxUploadBytes: Long? = null,
    @SerialName("storage_quota_bytes") val storageQuotaBytes: Long? = null,
)

@Serializable
data class AuthMeResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @SerialName("api_version") val apiVersion: String = "1.0",
    @SerialName("server_time_utc") val serverTimeUtc: String = "",
    @SerialName("book_count") val bookCount: Int = 0,
    @SerialName("storage_used_bytes") val storageUsedBytes: Long = 0L,
    @SerialName("storage_quota_bytes") val storageQuotaBytes: Long = 0L,
    @SerialName("max_upload_bytes") val maxUploadBytes: Long = 0L,
    @SerialName("storage_backend") val storageBackend: String = "",
)

@Serializable
data class SimpleOkResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    val error: String? = null,
)

@Serializable
data class SyncResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    val error: String? = null,
    @SerialName("full_sync")
    @Serializable(with = FlexibleNullableBooleanSerializer::class)
    val fullSync: Boolean? = null,
    @SerialName("server_time_utc") val serverTimeUtc: String = "",
    @SerialName("existing_book_ids") val existingBookIds: List<Long>? = null,
    val books: List<BookDetailDto> = emptyList(),
    @Serializable(with = PhpSyncAnnotationsSerializer::class) val annotations: SyncAnnotationsDto = SyncAnnotationsDto(),
    val collections: List<CollectionDto>? = null,
    val series: List<SeriesDto>? = null,
    @SerialName("smart_shelves") val smartShelves: List<SmartShelfDto>? = null,
    @SerialName("reader_preferences") @Serializable(with = PhpNullableJsonObjectSerializer::class) val readerPreferences: JsonObject? = null,
    @Serializable(with = PhpStorageSummarySerializer::class) val storage: StorageSummaryDto = StorageSummaryDto(),
)

@Serializable
data class StorageSummaryDto(
    @SerialName("used_bytes") val usedBytes: Long = 0L,
    @SerialName("quota_bytes") val quotaBytes: Long = 0L,
    @SerialName("max_upload_bytes") val maxUploadBytes: Long = 0L,
)

@Serializable
data class SyncAnnotationsDto(
    val bookmarks: List<AnnotationItemDto> = emptyList(),
    val highlights: List<AnnotationItemDto> = emptyList(),
    val notes: List<AnnotationItemDto> = emptyList(),
)

@Serializable
data class BookDetailDto(
    val id: Long,
    val title: String = "",
    val subtitle: String? = null,
    @SerialName("series_id") val seriesId: Long? = null,
    @SerialName("series_name") val seriesName: String? = null,
    @SerialName("series_volume") @Serializable(with = FlexibleNullableDoubleSerializer::class) val seriesVolume: Double? = null,
    val description: String? = null,
    val publisher: String? = null,
    @SerialName("publication_date") val publicationDate: String? = null,
    val language: String? = null,
    val isbn: String? = null,
    @SerialName("has_cover") @Serializable(with = FlexibleBooleanSerializer::class) val hasCover: Boolean = false,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("personal_rating") @Serializable(with = FlexibleNullableIntSerializer::class) val personalRating: Int? = null,
    @SerialName("reading_status") val readingStatus: String = "not_started",
    @SerialName("is_favorite") val isFavorite: JsonElement? = null,
    @SerialName("last_opened_at") val lastOpenedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @Serializable(with = FlexibleJsonElementListSerializer::class) val authors: List<JsonElement> = emptyList(),
    @Serializable(with = FlexibleJsonElementListSerializer::class) val genres: List<JsonElement> = emptyList(),
    @Serializable(with = FlexibleJsonElementListSerializer::class) val tags: List<JsonElement> = emptyList(),
    val files: List<BookFileDto> = emptyList(),
    @SerialName("progress_by_format") @Serializable(with = ProgressByFormatMapSerializer::class) val progressByFormat: Map<String, ReadingProgressDto> = emptyMap(),
)

@Serializable
data class BookFileDto(
    val id: Long,
    @SerialName("book_id") val bookId: Long? = null,
    val format: String = "",
    @SerialName("original_filename") val originalFilename: String = "",
    @SerialName("mime_type") val mimeType: String = "application/octet-stream",
    @SerialName("file_size_bytes") val fileSizeBytes: Long = 0L,
    @SerialName("sha256_checksum") val sha256Checksum: String = "",
    @SerialName("is_primary") val isPrimary: JsonElement? = null,
)

@Serializable
data class ReadingProgressDto(
    @SerialName("book_file_id") val bookFileId: Long? = null,
    val format: String = "",
    @Serializable(with = PhpNullableJsonObjectSerializer::class) val position: JsonObject? = null,
    @SerialName("location_label") val locationLabel: String? = null,
    @SerialName("progress_percent") @Serializable(with = FlexibleNullableDoubleSerializer::class) val progressPercent: Double? = null,
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class SaveProgressRequestDto(
    @SerialName("file_id") val fileId: Long? = null,
    val format: String,
    val position: JsonObject,
    val label: String? = null,
    val percent: Double? = null,
    @SerialName("base_updated_at") val baseUpdatedAt: String? = null,
    val force: Boolean = false,
)

@Serializable
data class SaveProgressResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @Serializable(with = FlexibleBooleanSerializer::class) val conflict: Boolean = false,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("server_progress") @Serializable(with = PhpNullableReadingProgressSerializer::class) val serverProgress: ReadingProgressDto? = null,
    val error: String? = null,
)

@Serializable
data class FileSourceResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    val url: String = "",
    @SerialName("requires_auth") @Serializable(with = FlexibleBooleanSerializer::class) val requiresAuth: Boolean = false,
    val size: Long = 0L,
    val format: String = "",
    val filename: String = "",
    val mime: String = "",
    val sha256: String = "",
)

@Serializable
data class AnnotationItemDto(
    val id: Long,
    @SerialName("book_id") val bookId: Long,
    @SerialName("book_file_id") val bookFileId: Long? = null,
    val type: String = "",
    val format: String? = null,
    val label: String? = null,
    val title: String? = null,
    val body: String? = null,
    @SerialName("selected_text") val selectedText: String? = null,
    val color: String? = null,
    val note: String? = null,
    @Serializable(with = PhpNullableJsonObjectSerializer::class) val position: JsonObject? = null,
    @SerialName("location_label") val locationLabel: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CollectionDto(
    val id: Long,
    val name: String = "",
    val description: String? = null,
    @SerialName("book_count") val bookCount: Int = 0,
)

@Serializable
data class SeriesDto(
    val id: Long,
    val name: String = "",
    val description: String? = null,
    @SerialName("book_count") val bookCount: Int = 0,
)

@Serializable
data class SmartShelfDto(
    val id: Long,
    val name: String = "",
    val description: String? = null,
    @SerialName("book_count") val bookCount: Int = 0,
)

@Serializable
data class UploadInitRequestDto(
    val filename: String,
    val size: Long,
    val sha256: String? = null,
    @SerialName("book_id") val bookId: Long? = null,
)

@Serializable
data class UploadInitResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @SerialName("upload_id") val uploadId: String = "",
    @SerialName("upload_url") val uploadUrl: String = "",
    @SerialName("requires_auth") @Serializable(with = FlexibleBooleanSerializer::class) val requiresAuth: Boolean = false,
    val method: String = "PUT",
    @Serializable(with = PhpStringMapSerializer::class) val headers: Map<String, String> = emptyMap(),
    val format: String = "",
    val error: String? = null,
)

@Serializable
data class UploadCompleteRequestDto(
    @SerialName("upload_id") val uploadId: String,
    val sha256: String? = null,
    val title: String? = null,
    @SerialName("reading_status") val readingStatus: String? = null,
)

@Serializable
data class UploadCompleteResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @SerialName("book_id") val bookId: Long? = null,
    val title: String? = null,
    val format: String? = null,
    @SerialName("has_cover") @Serializable(with = FlexibleBooleanSerializer::class) val hasCover: Boolean = false,
    val error: String? = null,
)

@Serializable
data class UploadAbortRequestDto(
    @SerialName("upload_id") val uploadId: String,
)

@Serializable
data class CreateBookmarkRequestDto(
    @SerialName("file_id") val fileId: Long? = null,
    val format: String? = null,
    val label: String,
    val position: JsonObject,
    @SerialName("location_label") val locationLabel: String? = null,
)

@Serializable
data class UpdateBookmarkRequestDto(
    val label: String,
)

@Serializable
data class CreateBookmarkResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @Serializable(with = PhpNullableAnnotationItemSerializer::class) val bookmark: AnnotationItemDto? = null,
    val error: String? = null,
)

@Serializable
data class CreateHighlightRequestDto(
    @SerialName("file_id") val fileId: Long? = null,
    val format: String? = null,
    @SerialName("selected_text") val selectedText: String,
    val color: String = "amber",
    val note: String? = null,
    val position: JsonObject,
    @SerialName("location_label") val locationLabel: String? = null,
)

/**
 * Uses non-null [note] (empty string clears the note on PHP) because [Json.explicitNulls] is false.
 */
@Serializable
data class UpdateHighlightRequestDto(
    val color: String,
    val note: String,
)

@Serializable
data class HighlightResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @Serializable(with = PhpNullableAnnotationItemSerializer::class) val highlight: AnnotationItemDto? = null,
    val error: String? = null,
)

@Serializable
data class CreateNoteRequestDto(
    @SerialName("file_id") val fileId: Long? = null,
    val format: String? = null,
    val title: String? = null,
    val body: String,
    val position: JsonObject? = null,
    @SerialName("location_label") val locationLabel: String? = null,
)

/**
 * Uses non-null [title] (empty string clears the title on PHP) because [Json.explicitNulls] is false.
 */
@Serializable
data class UpdateNoteRequestDto(
    val title: String,
    val body: String,
)

@Serializable
data class NoteResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @Serializable(with = PhpNullableAnnotationItemSerializer::class) val note: AnnotationItemDto? = null,
    val error: String? = null,
)

@Serializable
data class BookAnnotationsResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @SerialName("book_id") val bookId: Long? = null,
    @Serializable(with = PhpSyncAnnotationsSerializer::class) val annotations: SyncAnnotationsDto = SyncAnnotationsDto(),
    val error: String? = null,
)

@Serializable
data class DeleteAnnotationResponseDto(
    @Serializable(with = FlexibleBooleanSerializer::class) val ok: Boolean = false,
    @SerialName("deleted_id") val deletedId: Long? = null,
    val error: String? = null,
)
