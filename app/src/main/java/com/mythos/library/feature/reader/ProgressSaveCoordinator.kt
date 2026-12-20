package com.mythos.library.feature.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ProgressPositionKey(
    val bookId: Long,
    val fileId: Long,
    val positionJson: String,
)

data class ProgressSnapshot(
    val bookId: Long,
    val fileId: Long,
    val format: String,
    val positionJson: String,
    val percent: Double,
    val label: String,
    val force: Boolean = false,
) {
    val positionKey: ProgressPositionKey
        get() = ProgressPositionKey(bookId = bookId, fileId = fileId, positionJson = positionJson)
}

/**
 * Serializes reading-progress persistence so debounced updates never cancel an in-flight
 * `POST /api/v1/books/{id}/progress` request (which otherwise commits on the server while
 * leaving the client with a stale `base_updated_at`, causing self-inflicted HTTP 409 conflicts).
 *
 * - [schedule] cancels only the debounce timer, never an active network save.
 * - [flushNow] cancels any pending timer and ensures the latest snapshot is persisted
 *   sequentially after any in-flight save completes.
 * - [onWorkStarted] is invoked synchronously before launching persistence work so external
 *   coordinators (such as `SyncManager.syncNow`) can wait for flushed saves to land first.
 */
class ProgressSaveCoordinator(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onWorkStarted: () -> AutoCloseable = { AutoCloseable { } },
    private val persist: suspend (ProgressSnapshot) -> Boolean,
) {
    private val lock = Any()
    private var debounceJob: Job? = null
    private var debounceGeneration: Long = 0L
    private var workerJob: Job? = null
    private var queuedSnapshot: ProgressSnapshot? = null
    private var lastSyncedKey: ProgressPositionKey? = null

    fun schedule(snapshot: ProgressSnapshot) {
        synchronized(lock) {
            debounceJob?.cancel()
            val generation = ++debounceGeneration
            debounceJob = scope.launch {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                enqueueIfCurrentDebounce(generation, snapshot)
            }
        }
    }

    fun flushNow(snapshot: ProgressSnapshot) {
        synchronized(lock) {
            debounceGeneration++
            debounceJob?.cancel()
            debounceJob = null
            enqueueLocked(snapshot)
        }
    }

    fun cancelPendingDebounce() {
        synchronized(lock) {
            debounceGeneration++
            debounceJob?.cancel()
            debounceJob = null
        }
    }

    fun markSynced(bookId: Long, fileId: Long, positionJson: String) {
        synchronized(lock) {
            lastSyncedKey = ProgressPositionKey(
                bookId = bookId,
                fileId = fileId,
                positionJson = positionJson,
            )
        }
    }

    private fun enqueueIfCurrentDebounce(generation: Long, snapshot: ProgressSnapshot) {
        synchronized(lock) {
            if (generation != debounceGeneration) return
            debounceJob = null
            enqueueLocked(snapshot)
        }
    }

    private fun enqueueLocked(snapshot: ProgressSnapshot) {
        val existing = queuedSnapshot
        val mergedForce = snapshot.force || (
            existing != null &&
                existing.force &&
                existing.bookId == snapshot.bookId &&
                existing.fileId == snapshot.fileId
            )
        val nextSnapshot = if (mergedForce != snapshot.force) {
            snapshot.copy(force = true)
        } else {
            snapshot
        }

        if (!nextSnapshot.force &&
            workerJob?.isActive != true &&
            existing == null &&
            lastSyncedKey == nextSnapshot.positionKey
        ) {
            return
        }

        queuedSnapshot = nextSnapshot

        if (workerJob?.isActive != true) {
            val token = onWorkStarted()
            val job = scope.launch {
                drainLoop()
            }
            workerJob = job
            job.invokeOnCompletion {
                token.close()
            }
        }
    }

    private suspend fun drainLoop() {
        while (true) {
            val snapshot = synchronized(lock) {
                val next = queuedSnapshot
                if (next == null) {
                    workerJob = null
                    return
                }
                queuedSnapshot = null
                next
            }

            val shouldSkip = synchronized(lock) {
                !snapshot.force && lastSyncedKey == snapshot.positionKey
            }
            if (shouldSkip) continue

            val synced = try {
                persist(snapshot)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }

            if (synced) {
                synchronized(lock) {
                    lastSyncedKey = snapshot.positionKey
                }
            }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 2_000L
    }
}
