package com.mythos.library.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MythosDao {

    @Query("SELECT * FROM books ORDER BY COALESCE(lastOpenedAt, createdAt) DESC, id DESC")
    fun observeAllBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE readingStatus = 'reading' ORDER BY COALESCE(lastOpenedAt, updatedAt) DESC LIMIT 10")
    fun observeContinueReading(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    fun observeBook(bookId: Long): Flow<BookEntity?>

    @Query("SELECT * FROM book_files WHERE bookId = :bookId ORDER BY isPrimary DESC, id ASC")
    fun observeFilesForBook(bookId: Long): Flow<List<BookFileEntity>>

    @Query("SELECT * FROM annotations WHERE bookId = :bookId ORDER BY COALESCE(updatedAt, createdAt) DESC, id DESC")
    fun observeAnnotationsForBook(bookId: Long): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations ORDER BY COALESCE(updatedAt, createdAt) DESC, id DESC")
    fun observeAllAnnotations(): Flow<List<AnnotationEntity>>

    @Query("DELETE FROM annotations WHERE type = :type AND id = :id")
    suspend fun deleteAnnotation(type: String, id: Long)

    @Query("DELETE FROM annotations WHERE bookId = :bookId")
    suspend fun deleteAnnotationsForBook(bookId: Long)

    @Query("UPDATE books SET isFavorite = :isFavorite WHERE id = :bookId")
    suspend fun updateBookFavorite(bookId: Long, isFavorite: Boolean)

    @Query("UPDATE books SET readingStatus = :status WHERE id = :bookId")
    suspend fun updateBookStatus(bookId: Long, status: String)

    @Query("UPDATE books SET personalRating = :rating WHERE id = :bookId")
    suspend fun updateBookRating(bookId: Long, rating: Int?)

    @Query("UPDATE books SET progressPercent = :percent, readingStatus = CASE WHEN readingStatus = 'not_started' THEN 'reading' ELSE readingStatus END WHERE id = :bookId")
    suspend fun updateBookProgressPercent(bookId: Long, percent: Double)

    @Query("SELECT * FROM book_files WHERE id = :fileId LIMIT 1")
    suspend fun getFileById(fileId: Long): BookFileEntity?

    @Query("SELECT * FROM downloads WHERE fileId = :fileId LIMIT 1")
    suspend fun getDownloadByFileId(fileId: Long): DownloadEntity?

    @Query("SELECT * FROM reading_progress WHERE bookId = :bookId AND format = :format LIMIT 1")
    suspend fun getProgressForBookFormat(bookId: Long, format: String): ReadingProgressEntity?

    @Query("SELECT * FROM reading_progress")
    suspend fun getAllProgress(): List<ReadingProgressEntity>

    @Query("SELECT * FROM collections ORDER BY name ASC")
    fun observeCollections(): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM series ORDER BY name ASC")
    fun observeSeries(): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM smart_shelves ORDER BY name ASC")
    fun observeSmartShelves(): Flow<List<SmartShelfEntity>>

    @Query("SELECT * FROM downloads ORDER BY updatedAtEpochMs DESC")
    fun observeDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE bookId = :bookId ORDER BY updatedAtEpochMs DESC")
    fun observeDownloadsForBook(bookId: Long): Flow<List<DownloadEntity>>

    @Query("SELECT COUNT(*) FROM sync_outbox")
    fun observePendingMutationCount(): Flow<Int>

    @Upsert
    suspend fun upsertBooks(books: List<BookEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookFiles(files: List<BookFileEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReadingProgress(progress: List<ReadingProgressEntity>)

    @Query("UPDATE reading_progress SET updatedAt = :updatedAt WHERE bookId = :bookId AND format = :format")
    suspend fun updateProgressUpdatedAt(bookId: Long, format: String, updatedAt: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAnnotations(annotations: List<AnnotationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCollections(collections: List<CollectionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSeries(series: List<SeriesEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmartShelves(shelves: List<SmartShelfEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(download: DownloadEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueMutation(mutation: SyncOutboxEntity): Long

    @Query("SELECT * FROM sync_outbox ORDER BY createdAtEpochMs ASC, id ASC")
    suspend fun listPendingMutations(): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE id = :id")
    suspend fun deleteMutation(id: Long)

    @Query("DELETE FROM sync_outbox WHERE id IN (:ids)")
    suspend fun deleteMutationsByIds(ids: List<Long>)

    @Query("UPDATE sync_outbox SET retryCount = :retryCount, lastError = :lastError WHERE id = :id")
    suspend fun recordMutationFailure(
        id: Long,
        retryCount: Int,
        lastError: String?,
    )

    @Query("SELECT id FROM books")
    suspend fun listAllBookIds(): List<Long>

    @Query("DELETE FROM books WHERE id IN (:bookIds)")
    suspend fun deleteBooksByIds(bookIds: List<Long>)

    @Query("DELETE FROM books")
    suspend fun clearAllBooks()

    @Query("DELETE FROM book_files")
    suspend fun clearBookFiles()

    @Query("DELETE FROM reading_progress")
    suspend fun clearReadingProgress()

    @Query("DELETE FROM downloads")
    suspend fun clearDownloads()

    @Query("DELETE FROM sync_outbox")
    suspend fun clearSyncOutbox()

    @Query("DELETE FROM collections")
    suspend fun clearCollections()

    @Query("DELETE FROM series")
    suspend fun clearSeries()

    @Query("DELETE FROM smart_shelves")
    suspend fun clearSmartShelves()

    @Query("DELETE FROM annotations")
    suspend fun clearAnnotations()
}
