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
import com.mythos.library.core.network.SaveProgressResponseDto
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StatusMutationPayload(
    val status: String,
)

@Serializable
data class RatingMutationPayload(
    val rating: Int?,
)

data class SyncState(
    val isSyncing: Boolean = false,
    val lastError: String? = null,
    val storageUsedBytes: Long = 0L,
    val storageQuotaBytes: Long = 0L,
)

private sealed interface CoalescedAction {
    data object Favorite : CoalescedAction

    data class Status(
        val payload: StatusMutationPayload,
    ) : CoalescedAction

    data class Rating(
        val payload: RatingMutationPayload,
    ) : CoalescedAction

    data object BookDelete : CoalescedAction

    data class Progress(
        val request: SaveProgressRequestDto,
    ) : CoalescedAction
}

private data class CoalescedMutation(
    val orderIndex: Int,
    val representative: SyncOutboxEntity,
    val allIds: List<Long>,
    val action: CoalescedAction,
)

private sealed interface MutationOutcome {
    data object Success : MutationOutcome

    data class Dropped(
        val reason: String,
    ) : MutationOutcome

    data class TransientFailure(
        val reason: String,
        val cause: Throwable? = null,
    ) : MutationOutcome
}

@Singleton
class SyncManager
    @Inject
    constructor(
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
                val toComplete =
                    synchronized(progressSaveLock) {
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
                val signal =
                    synchronized(progressSaveLock) {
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
                    if (!payload.ok) {
                        error(payload.error?.takeIf { it.isNotBlank() } ?: "Sync rejected by server (ok=false)")
                    }

                    val bookEntities = payload.books.map(SyncMappers::toBookEntity)
                    val fileEntities = payload.books.flatMap(SyncMappers::toBookFileEntities)
                    val progressEntities = payload.books.flatMap(SyncMappers::toProgressEntities)
                    val annotations = SyncMappers.toAnnotationEntities(payload.annotations)

                    db.withTransaction {
                        val existingIds = payload.existingBookIds
                        if (existingIds != null) {
                            if (existingIds.isEmpty()) {
                                dao.clearAllBooks()
                            } else {
                                val keepIds = existingIds.toHashSet()
                                val staleIds = dao.listAllBookIds().filter { it !in keepIds }
                                for (chunk in staleIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
                                    dao.deleteBooksByIds(chunk)
                                }
                            }
                        } else {
                            logger.w("Sync", "Sync payload omitted existing_book_ids; skipping book deletion")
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

                        if (payload.fullSync == true) {
                            dao.clearAnnotations()
                        }
                        if (annotations.isNotEmpty()) dao.upsertAnnotations(annotations)

                        payload.collections?.let { list ->
                            dao.clearCollections()
                            if (list.isNotEmpty()) dao.upsertCollections(list.map(SyncMappers::toCollectionEntity))
                        }

                        payload.series?.let { list ->
                            dao.clearSeries()
                            if (list.isNotEmpty()) dao.upsertSeries(list.map(SyncMappers::toSeriesEntity))
                        }

                        payload.smartShelves?.let { list ->
                            dao.clearSmartShelves()
                            if (list.isNotEmpty()) dao.upsertSmartShelves(list.map(SyncMappers::toSmartShelfEntity))
                        }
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
                            "totalIds=${payload.existingBookIds?.size ?: -1}, annotations=${annotations.size}, " +
                            "collections=${payload.collections?.size ?: -1}, series=${payload.series?.size ?: -1}, " +
                            "shelves=${payload.smartShelves?.size ?: -1})",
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

        suspend fun enqueueMutation(
            mutationType: String,
            entityId: Long,
            payloadJson: String = "{}",
        ) {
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

        suspend fun enqueueStatusChange(
            bookId: Long,
            status: String,
        ) {
            enqueueMutation(MUTATION_STATUS, bookId, json.encodeToString(StatusMutationPayload(status)))
        }

        suspend fun enqueueRatingChange(
            bookId: Long,
            rating: Int?,
        ) {
            enqueueMutation(MUTATION_RATING, bookId, json.encodeToString(RatingMutationPayload(rating)))
        }

        suspend fun enqueueProgressSave(
            bookId: Long,
            request: SaveProgressRequestDto,
        ) {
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

                val (batches, immediateDropIds) = coalescePendingMutations(pending)
                if (immediateDropIds.isNotEmpty()) {
                    deleteMutationIds(immediateDropIds)
                }
                if (batches.isEmpty()) {
                    logger.i("Sync", "Outbox drain cleared ${immediateDropIds.size} dropped/cancelled row(s)")
                    return@withLock true
                }

                logger.i(
                    "Sync",
                    "Draining ${batches.size} coalesced outbox batch(es) from ${pending.size} row(s)",
                )
                var allSucceeded = true
                var completedCount = 0

                for (batch in batches) {
                    val item = batch.representative
                    val outcome =
                        try {
                            executeCoalescedMutation(item.entityId, batch.action)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            MutationOutcome.TransientFailure(err.shortMessage(), err)
                        }

                    when (outcome) {
                        MutationOutcome.Success -> {
                            deleteMutationIds(batch.allIds)
                            completedCount++
                        }
                        is MutationOutcome.Dropped -> {
                            logger.w(
                                "Sync",
                                "Dropping outbox mutation (type=${item.mutationType}, entityId=${item.entityId}, " +
                                    "rows=${batch.allIds.size}, reason=${outcome.reason})",
                            )
                            deleteMutationIds(batch.allIds)
                            completedCount++
                        }
                        is MutationOutcome.TransientFailure -> {
                            val nextRetryCount = item.retryCount + 1
                            if (nextRetryCount >= MAX_OUTBOX_RETRIES) {
                                logger.e(
                                    "Sync",
                                    "Dropping outbox mutation after $nextRetryCount failed attempts " +
                                        "(type=${item.mutationType}, entityId=${item.entityId}, reason=${outcome.reason})",
                                    outcome.cause,
                                )
                                deleteMutationIds(batch.allIds)
                                completedCount++
                            } else {
                                dao.recordMutationFailure(
                                    id = item.id,
                                    retryCount = nextRetryCount,
                                    lastError = outcome.reason.take(MAX_ERROR_LENGTH),
                                )
                                logger.w(
                                    "Sync",
                                    "Outbox mutation failed (type=${item.mutationType}, entityId=${item.entityId}, " +
                                        "attempt=$nextRetryCount/$MAX_OUTBOX_RETRIES, reason=${outcome.reason})",
                                    outcome.cause,
                                )
                                allSucceeded = false
                            }
                        }
                    }
                }
                logger.i("Sync", "Outbox drain finished ($completedCount/${batches.size} resolved)")
                allSucceeded
            }

        private fun coalescePendingMutations(
            pending: List<SyncOutboxEntity>,
        ): Pair<List<CoalescedMutation>, List<Long>> {
            val immediateDropIds = mutableListOf<Long>()
            val grouped = linkedMapOf<String, MutableList<Pair<Int, Pair<SyncOutboxEntity, CoalescedAction>>>>()

            for ((index, item) in pending.withIndex()) {
                when (item.mutationType) {
                    MUTATION_FAVORITE -> {
                        grouped
                            .getOrPut("FAV:${item.entityId}") { mutableListOf() }
                            .add(index to (item to CoalescedAction.Favorite))
                    }
                    MUTATION_BOOK_DELETE -> {
                        grouped
                            .getOrPut("DEL:${item.entityId}") { mutableListOf() }
                            .add(index to (item to CoalescedAction.BookDelete))
                    }
                    MUTATION_STATUS -> {
                        val payload = decodePayloadOrNull<StatusMutationPayload>(item)
                        if (payload == null) {
                            immediateDropIds += item.id
                        } else {
                            grouped
                                .getOrPut("STATUS:${item.entityId}") { mutableListOf() }
                                .add(index to (item to CoalescedAction.Status(payload)))
                        }
                    }
                    MUTATION_RATING -> {
                        val payload = decodePayloadOrNull<RatingMutationPayload>(item)
                        if (payload == null) {
                            immediateDropIds += item.id
                        } else {
                            grouped
                                .getOrPut("RATING:${item.entityId}") { mutableListOf() }
                                .add(index to (item to CoalescedAction.Rating(payload)))
                        }
                    }
                    MUTATION_PROGRESS -> {
                        val req = decodePayloadOrNull<SaveProgressRequestDto>(item)
                        if (req == null) {
                            immediateDropIds += item.id
                        } else {
                            grouped
                                .getOrPut("PROGRESS:${item.entityId}:${req.format}") { mutableListOf() }
                                .add(index to (item to CoalescedAction.Progress(req)))
                        }
                    }
                    else -> {
                        logger.w(
                            "Sync",
                            "Dropping unknown outbox mutation type '${item.mutationType}' (id=${item.id})",
                        )
                        immediateDropIds += item.id
                    }
                }
            }

            val batches = mutableListOf<CoalescedMutation>()
            for (entries in grouped.values) {
                val allIds = entries.map { it.second.first.id }
                val (orderIndex, winner) = entries.last()
                // Even number of favorite toggles on the same book cancel out with no server call.
                if (winner.second is CoalescedAction.Favorite && entries.size % 2 == 0) {
                    immediateDropIds += allIds
                    continue
                }
                batches +=
                    CoalescedMutation(
                        orderIndex = orderIndex,
                        representative = winner.first,
                        allIds = allIds,
                        action = winner.second,
                    )
            }
            batches.sortBy { it.orderIndex }
            return batches to immediateDropIds
        }

        private inline fun <reified T> decodePayloadOrNull(item: SyncOutboxEntity): T? =
            try {
                json.decodeFromString<T>(item.payloadJson)
            } catch (err: SerializationException) {
                logger.w(
                    "Sync",
                    "Dropping malformed outbox payload (id=${item.id}, type=${item.mutationType}): ${err.shortMessage()}",
                )
                null
            } catch (err: IllegalArgumentException) {
                logger.w(
                    "Sync",
                    "Dropping invalid outbox payload (id=${item.id}, type=${item.mutationType}): ${err.shortMessage()}",
                )
                null
            }

        private suspend fun executeCoalescedMutation(
            entityId: Long,
            action: CoalescedAction,
        ): MutationOutcome =
            when (action) {
                CoalescedAction.Favorite -> classifyHttpResponse(api.toggleFavorite(entityId).code())
                is CoalescedAction.Status ->
                    classifyHttpResponse(
                        api.updateStatus(entityId, mapOf("reading_status" to action.payload.status)).code(),
                    )
                is CoalescedAction.Rating ->
                    classifyHttpResponse(
                        api.updateRating(entityId, mapOf("rating" to action.payload.rating)).code(),
                    )
                CoalescedAction.BookDelete -> {
                    val code = api.deleteBook(entityId).code()
                    if (code in 200..299 || code == 404) {
                        MutationOutcome.Success
                    } else {
                        classifyHttpResponse(code)
                    }
                }
                is CoalescedAction.Progress -> executeProgressMutation(entityId, action.request)
            }

        private suspend fun executeProgressMutation(
            bookId: Long,
            initialReq: SaveProgressRequestDto,
        ): MutationOutcome {
            val existingUpdatedAt = dao.getProgressForBookFormat(bookId, initialReq.format)?.updatedAt
            val effectiveBase = SyncMappers.latestTimestamp(initialReq.baseUpdatedAt, existingUpdatedAt)
            val req =
                if (effectiveBase != initialReq.baseUpdatedAt) {
                    initialReq.copy(baseUpdatedAt = effectiveBase)
                } else {
                    initialReq
                }

            val firstRes = api.saveProgress(bookId, req)
            if (firstRes.isSuccessful) {
                persistServerUpdatedAt(bookId, req.format, firstRes.body()?.updatedAt)
                return MutationOutcome.Success
            }
            if (firstRes.code() == 409) {
                val serverUpdatedAt =
                    parseConflictServerUpdatedAt(firstRes)
                        ?: return MutationOutcome.Dropped("HTTP 409 without server_progress.updated_at")
                val rebasedReq = req.copy(baseUpdatedAt = serverUpdatedAt)
                val retryRes = api.saveProgress(bookId, rebasedReq)
                return when {
                    retryRes.isSuccessful -> {
                        persistServerUpdatedAt(bookId, req.format, retryRes.body()?.updatedAt)
                        MutationOutcome.Success
                    }
                    retryRes.code() == 409 -> MutationOutcome.Dropped("HTTP 409 persisted after rebase")
                    isTerminalClientError(retryRes.code()) ->
                        MutationOutcome.Dropped("HTTP ${retryRes.code()} after rebase")
                    else -> MutationOutcome.TransientFailure("HTTP ${retryRes.code()} after rebase")
                }
            }
            return classifyHttpResponse(firstRes.code())
        }

        private suspend fun persistServerUpdatedAt(
            bookId: Long,
            format: String,
            serverUpdatedAt: String?,
        ) {
            serverUpdatedAt?.takeIf { it.isNotBlank() }?.let { updatedAt ->
                dao.updateProgressUpdatedAt(bookId, format, updatedAt)
            }
        }

        private fun parseConflictServerUpdatedAt(response: Response<SaveProgressResponseDto>): String? {
            val raw = runCatching { response.errorBody()?.string() }.getOrNull() ?: return null
            val parsed = runCatching { json.decodeFromString<SaveProgressResponseDto>(raw) }.getOrNull() ?: return null
            return parsed.serverProgress?.updatedAt?.takeIf { it.isNotBlank() }
        }

        private fun classifyHttpResponse(httpCode: Int): MutationOutcome =
            when {
                httpCode in 200..299 -> MutationOutcome.Success
                isTerminalClientError(httpCode) -> MutationOutcome.Dropped("HTTP $httpCode")
                else -> MutationOutcome.TransientFailure("HTTP $httpCode")
            }

        private suspend fun deleteMutationIds(ids: List<Long>) {
            if (ids.isEmpty()) return
            for (chunk in ids.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
                dao.deleteMutationsByIds(chunk)
            }
        }

        /**
         * Wipes all server-scoped local state when switching from one Mythos server to another so
         * the prior server's outbox mutations, sync cursor, cached library rows, offline files,
         * staged uploads, and queued background jobs never leak across servers.
         */
        suspend fun wipeLocalDataForServerSwitch() {
            syncMutex.withLock {
                outboxMutex.withLock {
                    logger.i("Auth", "Switching Mythos server — wiping local cache, outbox, and queued work")
                    runCatching { WorkManager.getInstance(context).cancelAllWork() }
                    db.withTransaction {
                        dao.clearSyncOutbox()
                        dao.clearDownloads()
                        dao.clearAnnotations()
                        dao.clearCollections()
                        dao.clearSeries()
                        dao.clearSmartShelves()
                        dao.clearReadingProgress()
                        dao.clearBookFiles()
                        dao.clearAllBooks()
                    }
                    authStore.clearLastSyncUtc()
                    withContext(Dispatchers.IO) {
                        File(context.filesDir, "books").deleteRecursively()
                        File(context.cacheDir, "upload_staging").deleteRecursively()
                    }
                    _syncState.value = SyncState()
                }
            }
        }

        fun scheduleBackgroundOutboxFlush() {
            val request =
                OneTimeWorkRequestBuilder<SyncOutboxWorker>()
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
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
            internal const val MAX_OUTBOX_RETRIES = 10
            private const val MAX_ERROR_LENGTH = 256
            private const val OUTBOX_WORK_NAME = "mythos_sync_outbox"

            internal fun isTerminalClientError(httpCode: Int): Boolean =
                httpCode == 400 || httpCode == 404 || httpCode == 410 || httpCode == 422
        }
    }

@HiltWorker
class SyncOutboxWorker
    @AssistedInject
    constructor(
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
