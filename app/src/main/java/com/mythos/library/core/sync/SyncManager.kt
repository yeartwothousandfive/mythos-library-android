package com.mythos.library.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.database.MythosDatabase
import com.mythos.library.core.database.SyncOutboxEntity
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.SaveProgressRequestDto
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StatusMutationPayload(val status: String)

@Serializable
data class RatingMutationPayload(val rating: Int?)

data class SyncState(
    val isSyncing: Boolean = false,
    val lastError: String? = null,
    val storageUsedBytes: Long = 0L,
    val storageQuotaBytes: Long = 0L,
)

@Singleton
class SyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: MythosApiService,
    private val db: MythosDatabase,
    private val dao: MythosDao,
    private val authStore: SecureAuthStore,
    private val json: Json,
    private val logger: AppLogger,
) {
    private val _syncState = MutableStateFlow(SyncState())
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    suspend fun syncNow(forceFull: Boolean = false): Result<Unit> {
        if (!authStore.currentSession().isAuthenticated) {
            return Result.failure(IllegalStateException("Not authenticated"))
        }

        _syncState.value = _syncState.value.copy(isSyncing = true, lastError = null)
        logger.i("Sync", "Starting sync (forceFull=$forceFull)")
        return runCatching {
            drainOutbox()

            val since = if (forceFull) null else authStore.currentSession().lastSyncUtc
            val response = api.sync(since)
            if (!response.isSuccessful) {
                error("Sync failed (HTTP ${response.code()})")
            }
            val payload = response.body() ?: error("Empty sync response")

            val bookEntities = payload.books.map(SyncMappers::toBookEntity)
            val fileEntities = payload.books.flatMap(SyncMappers::toBookFileEntities)
            val progressEntities = payload.books.flatMap(SyncMappers::toProgressEntities)
            val annotations = buildList {
                payload.annotations.bookmarks.forEach { add(SyncMappers.toAnnotationEntity(it, "bookmark")) }
                payload.annotations.highlights.forEach { add(SyncMappers.toAnnotationEntity(it, "highlight")) }
                payload.annotations.notes.forEach { add(SyncMappers.toAnnotationEntity(it, "note")) }
            }

            db.withTransaction {
                if (payload.existingBookIds.isEmpty()) {
                    dao.clearAllBooks()
                } else {
                    dao.deleteBooksNotIn(payload.existingBookIds)
                }

                if (bookEntities.isNotEmpty()) dao.upsertBooks(bookEntities)
                if (fileEntities.isNotEmpty()) dao.upsertBookFiles(fileEntities)
                if (progressEntities.isNotEmpty()) dao.upsertReadingProgress(progressEntities)

                if (payload.fullSync) {
                    dao.clearAnnotations()
                }
                if (annotations.isNotEmpty()) dao.upsertAnnotations(annotations)

                dao.clearCollections()
                dao.upsertCollections(payload.collections.map(SyncMappers::toCollectionEntity))

                dao.clearSeries()
                dao.upsertSeries(payload.series.map(SyncMappers::toSeriesEntity))

                dao.clearSmartShelves()
                dao.upsertSmartShelves(payload.smartShelves.map(SyncMappers::toSmartShelfEntity))
            }

            if (payload.serverTimeUtc.isNotBlank()) {
                authStore.updateLastSyncUtc(payload.serverTimeUtc)
            }

            _syncState.value = _syncState.value.copy(
                isSyncing = false,
                lastError = null,
                storageUsedBytes = payload.storage.usedBytes,
                storageQuotaBytes = payload.storage.quotaBytes,
            )
            logger.i(
                "Sync",
                "Sync complete (fullSync=${payload.fullSync}, books=${bookEntities.size}, totalIds=${payload.existingBookIds.size}, annotations=${annotations.size})",
            )
        }.onFailure { err ->
            logger.e("Sync", "Sync failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
            _syncState.value = _syncState.value.copy(
                isSyncing = false,
                lastError = err.localizedMessage ?: "Sync failed",
            )
        }
    }

    suspend fun enqueueMutation(mutationType: String, entityId: Long, payloadJson: String = "{}") {
        dao.enqueueMutation(
            SyncOutboxEntity(
                mutationType = mutationType,
                entityId = entityId,
                payloadJson = payloadJson,
            ),
        )
        scheduleBackgroundOutboxFlush()
    }

    suspend fun enqueueStatusChange(bookId: Long, status: String) {
        enqueueMutation(MUTATION_STATUS, bookId, json.encodeToString(StatusMutationPayload(status)))
    }

    suspend fun enqueueRatingChange(bookId: Long, rating: Int?) {
        enqueueMutation(MUTATION_RATING, bookId, json.encodeToString(RatingMutationPayload(rating)))
    }

    suspend fun enqueueProgressSave(bookId: Long, request: SaveProgressRequestDto) {
        enqueueMutation(MUTATION_PROGRESS, bookId, json.encodeToString(request))
    }

    suspend fun drainOutbox(): Boolean {
        val pending = dao.listPendingMutations()
        var allSucceeded = true

        for (item in pending) {
            val handled = runCatching {
                when (item.mutationType) {
                    MUTATION_FAVORITE -> api.toggleFavorite(item.entityId).isSuccessful
                    MUTATION_STATUS -> {
                        val p = json.decodeFromString<StatusMutationPayload>(item.payloadJson)
                        api.updateStatus(item.entityId, mapOf("reading_status" to p.status)).isSuccessful
                    }
                    MUTATION_RATING -> {
                        val p = json.decodeFromString<RatingMutationPayload>(item.payloadJson)
                        api.updateRating(item.entityId, mapOf("rating" to p.rating)).isSuccessful
                    }
                    MUTATION_BOOK_DELETE -> {
                        val res = api.deleteBook(item.entityId)
                        res.isSuccessful || res.code() == 404
                    }
                    MUTATION_PROGRESS -> {
                        val req = json.decodeFromString<SaveProgressRequestDto>(item.payloadJson)
                        val res = api.saveProgress(item.entityId, req)
                        // Drop on success or 409 (conflict handled interactively in reader)
                        res.isSuccessful || res.code() == 409
                    }
                    else -> true
                }
            }.getOrDefault(false)

            if (handled) {
                dao.deleteMutation(item.id)
            } else {
                logger.w("Sync", "Outbox mutation failed (type=${item.mutationType}, entityId=${item.entityId})")
                allSucceeded = false
            }
        }
        return allSucceeded
    }

    fun scheduleBackgroundOutboxFlush() {
        val request = OneTimeWorkRequestBuilder<SyncOutboxWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            OUTBOX_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    companion object {
        const val MUTATION_FAVORITE = "FAVORITE"
        const val MUTATION_STATUS = "STATUS"
        const val MUTATION_RATING = "RATING"
        const val MUTATION_PROGRESS = "PROGRESS"
        const val MUTATION_BOOK_DELETE = "BOOK_DELETE"
        private const val OUTBOX_WORK_NAME = "mythos_sync_outbox"
    }
}

@HiltWorker
class SyncOutboxWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncManager: SyncManager,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ok = syncManager.drainOutbox()
        return if (ok) Result.success() else Result.retry()
    }
}
