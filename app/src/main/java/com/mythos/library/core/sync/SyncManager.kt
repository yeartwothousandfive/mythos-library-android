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
import com.mythos.library.core.common.shortMessage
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private val syncMutex = Mutex()
    private val outboxMutex = Mutex()

    private val progressSaveLock = Any()
    private var activeProgressSaves = 0
    private var progressIdleSignal: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    /**
     * Tracks an in-flight reader progress save so a subsequent [syncNow] (for example,
     * immediately after closing the reader) waits for the save to commit on the server
     * before fetching `/api/v1/sync`.
     */
    fun acquireProgressSaveToken(): AutoCloseable {
        synchronized(progressSaveLock) {
            activeProgressSaves++
            if (activeProgressSaves == 1) {
                progressIdleSignal = CompletableDeferred()
            }
        }
        var closed = false
        return AutoCloseable {
            val toComplete = synchronized(progressSaveLock) {
                if (closed) return@synchronized null
                closed = true
                activeProgressSaves = (activeProgressSaves - 1).coerceAtLeast(0)
                if (activeProgressSaves == 0) progressIdleSignal else null
            }
            toComplete?.complete(Unit)
        }
    }

    suspend fun awaitActiveProgressSaves() {
        while (true) {
            val signal = synchronized(progressSaveLock) {
                if (activeProgressSaves == 0) return
                progressIdleSignal
            }
            signal.await()
        }
    }

    suspend fun syncNow(forceFull: Boolean = false): Result<Unit> =
        syncMutex.withLock {
            val session = authStore.currentSession()
            if (!session.isAuthenticated) {
                logger.w("Sync", "Sync skipped: not authenticated")
                return@withLock Result.failure(IllegalStateException("Not authenticated"))
            }

            val since = if (forceFull) null else session.lastSyncUtc
            _syncState.value = _syncState.value.copy(isSyncing = true, lastError = null)
            logger.i("Sync", "Starting sync (forceFull=$forceFull, since=${since ?: "none"})")
            try {
                awaitActiveProgressSaves()
                drainOutbox()

                val response = api.sync(since)
                if (!response.isSuccessful) {
                    error("Sync failed (HTTP ${response.code()})")
                }
                val payload = response.body() ?: error("Empty sync response")

                val bookEntities = payload.books.map(SyncMappers::toBookEntity)
                val fileEntities = payload.books.flatMap(SyncMappers::toBookFileEntities)
                val progressEntities = payload.books.flatMap(SyncMappers::toProgressEntities)
                val annotations = SyncMappers.toAnnotationEntities(payload.annotations)

                db.withTransaction {
                    if (payload.existingBookIds.isEmpty()) {
                        dao.clearAllBooks()
                    } else {
                        val keepIds = payload.existingBookIds.toHashSet()
                        val staleIds = dao.listAllBookIds().filter { it !in keepIds }
                        for (chunk in staleIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
                            dao.deleteBooksByIds(chunk)
                        }
                    }

                    val existingByKey =
                        if (progressEntities.isNotEmpty()) {
                            dao.getAllProgress().associate { (it.bookId to it.format) to it.updatedAt }
                        } else {
                            emptyMap()
                        }

                    if (bookEntities.isNotEmpty()) dao.upsertBooks(bookEntities)
                    if (fileEntities.isNotEmpty()) dao.upsertBookFiles(fileEntities)
                    if (progressEntities.isNotEmpty()) {
                        val freshProgress =
                            progressEntities.filter { incoming ->
                                SyncMappers.shouldOverwriteProgress(
                                    existingUpdatedAt = existingByKey[incoming.bookId to incoming.format],
                                    incomingUpdatedAt = incoming.updatedAt,
                                )
                            }
                        if (freshProgress.isNotEmpty()) {
                            dao.upsertReadingProgress(freshProgress)
                        }
                    }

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

                _syncState.value =
                    _syncState.value.copy(
                        isSyncing = false,
                        lastError = null,
                        storageUsedBytes = payload.storage.usedBytes,
                        storageQuotaBytes = payload.storage.quotaBytes,
                    )
                logger.i(
                    "Sync",
                    "Sync complete (fullSync=${payload.fullSync}, books=${bookEntities.size}, " +
                        "files=${fileEntities.size}, progress=${progressEntities.size}, " +
                        "totalIds=${payload.existingBookIds.size}, annotations=${annotations.size}, " +
                        "collections=${payload.collections.size}, series=${payload.series.size}, " +
                        "shelves=${payload.smartShelves.size})",
                )
                Result.success(Unit)
            } catch (ce: CancellationException) {
                _syncState.value = _syncState.value.copy(isSyncing = false)
                throw ce
            } catch (err: Throwable) {
                logger.e("Sync", "Sync failed: ${err.shortMessage()}", err)
                _syncState.value =
                    _syncState.value.copy(
                        isSyncing = false,
                        lastError = err.localizedMessage ?: "Sync failed",
                    )
                Result.failure(err)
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
        logger.d("Sync", "Queued outbox mutation (type=$mutationType, entityId=$entityId)")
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

    suspend fun drainOutbox(): Boolean =
        outboxMutex.withLock {
            val pending = dao.listPendingMutations()
            if (pending.isEmpty()) return@withLock true

            val session = authStore.currentSession()
            if (!session.isAuthenticated) {
                logger.w("Sync", "Outbox drain skipped: not authenticated (${pending.size} pending)")
                return@withLock false
            }

            logger.i("Sync", "Draining ${pending.size} pending outbox mutation(s)")
            var allSucceeded = true
            var succeededCount = 0

            for (item in pending) {
                var failureReason: String? = null
                var failureThrowable: Throwable? = null

                val handled =
                    try {
                        when (item.mutationType) {
                            MUTATION_FAVORITE -> {
                                val res = api.toggleFavorite(item.entityId)
                                if (!res.isSuccessful) failureReason = "HTTP ${res.code()}"
                                res.isSuccessful
                            }
                            MUTATION_STATUS -> {
                                val p = json.decodeFromString<StatusMutationPayload>(item.payloadJson)
                                val res = api.updateStatus(item.entityId, mapOf("reading_status" to p.status))
                                if (!res.isSuccessful) failureReason = "HTTP ${res.code()}"
                                res.isSuccessful
                            }
                            MUTATION_RATING -> {
                                val p = json.decodeFromString<RatingMutationPayload>(item.payloadJson)
                                val res = api.updateRating(item.entityId, mapOf("rating" to p.rating))
                                if (!res.isSuccessful) failureReason = "HTTP ${res.code()}"
                                res.isSuccessful
                            }
                            MUTATION_BOOK_DELETE -> {
                                val res = api.deleteBook(item.entityId)
                                val ok = res.isSuccessful || res.code() == 404
                                if (!ok) failureReason = "HTTP ${res.code()}"
                                ok
                            }
                            MUTATION_PROGRESS -> {
                                val req = json.decodeFromString<SaveProgressRequestDto>(item.payloadJson)
                                val res = api.saveProgress(item.entityId, req)
                                if (res.isSuccessful) {
                                    res.body()?.updatedAt?.takeIf { it.isNotBlank() }?.let { serverUpdatedAt ->
                                        dao.updateProgressUpdatedAt(item.entityId, req.format, serverUpdatedAt)
                                    }
                                }
                                // Drop on success or 409 (conflict handled interactively in reader)
                                val ok = res.isSuccessful || res.code() == 409
                                if (!ok) failureReason = "HTTP ${res.code()}"
                                ok
                            }
                            else -> {
                                logger.w(
                                    "Sync",
                                    "Dropping unknown outbox mutation type '${item.mutationType}' (id=${item.id})",
                                )
                                true
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        failureThrowable = err
                        failureReason = err.shortMessage()
                        false
                    }

                if (handled) {
                    dao.deleteMutation(item.id)
                    succeededCount++
                } else {
                    logger.w(
                        "Sync",
                        "Outbox mutation failed (type=${item.mutationType}, entityId=${item.entityId}, " +
                            "reason=${failureReason ?: "unknown"})",
                        failureThrowable,
                    )
                    allSucceeded = false
                }
            }
            logger.i("Sync", "Outbox drain finished ($succeededCount/${pending.size} succeeded)")
            allSucceeded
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
        internal const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 900
        private const val OUTBOX_WORK_NAME = "mythos_sync_outbox"
    }
}

@HiltWorker
class SyncOutboxWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncManager: SyncManager,
    private val logger: AppLogger,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        logger.d("Sync", "SyncOutboxWorker started (attempt=${runAttemptCount + 1})")
        val ok = syncManager.drainOutbox()
        if (!ok) {
            logger.w("Sync", "SyncOutboxWorker scheduling retry")
        }
        return if (ok) Result.success() else Result.retry()
    }
}
