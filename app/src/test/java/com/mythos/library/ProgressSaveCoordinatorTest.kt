package com.mythos.library

import com.mythos.library.feature.reader.ProgressSaveCoordinator
import com.mythos.library.feature.reader.ProgressSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressSaveCoordinatorTest {

    private fun snap(
        pos: String,
        bookId: Long = 240001L,
        fileId: Long = 240001L,
        force: Boolean = false,
    ) = ProgressSnapshot(
        bookId = bookId,
        fileId = fileId,
        format = "epub",
        positionJson = """{"cfi":"$pos"}""",
        percent = 1.0,
        label = "Chapter 2",
        force = force,
    )

    @Test
    fun debouncesRapidScheduleCallsToLatestSnapshot() = runTest {
        val persisted = mutableListOf<String>()
        val coordinator = ProgressSaveCoordinator(
            scope = this,
            debounceMs = 2_000L,
            persist = { snapshot ->
                persisted.add(snapshot.positionJson)
                true
            },
        )

        coordinator.schedule(snap("p1"))
        advanceTimeBy(1_000L)
        coordinator.schedule(snap("p2"))
        advanceTimeBy(1_000L)
        coordinator.schedule(snap("p3"))
        advanceTimeBy(2_001L)
        advanceUntilIdle()

        assertEquals(listOf("""{"cfi":"p3"}"""), persisted)
    }

    @Test
    fun neverCancelsInFlightSaveWhenNewPositionArrives() = runTest {
        val firstSaveGate = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val completed = mutableListOf<String>()
        var cancelledCount = 0

        val coordinator = ProgressSaveCoordinator(
            scope = this,
            debounceMs = 2_000L,
            persist = { snapshot ->
                started.add(snapshot.positionJson)
                try {
                    if (snapshot.positionJson.contains("p1")) {
                        firstSaveGate.await()
                    }
                    completed.add(snapshot.positionJson)
                    true
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    cancelledCount++
                    throw ce
                }
            },
        )

        coordinator.schedule(snap("p1"))
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf("""{"cfi":"p1"}"""), started)
        assertTrue(completed.isEmpty())

        // User scrolls while p1's HTTP POST is still in flight
        coordinator.schedule(snap("p2"))
        runCurrent()
        assertEquals(0, cancelledCount)

        // Even if p2's debounce elapses before p1 completes, p2 queues sequentially without cancelling p1
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0, cancelledCount)
        assertEquals(listOf("""{"cfi":"p1"}"""), started)

        // Complete p1 -> p2 immediately runs next
        firstSaveGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(0, cancelledCount)
        assertEquals(listOf("""{"cfi":"p1"}""", """{"cfi":"p2"}"""), started)
        assertEquals(listOf("""{"cfi":"p1"}""", """{"cfi":"p2"}"""), completed)
    }

    @Test
    fun flushNowAcquiresTrackingTokenSynchronouslyAndCoalescesAfterInFlightSave() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        val activeTokens = AtomicInteger(0)
        val saved = mutableListOf<ProgressSnapshot>()

        val coordinator = ProgressSaveCoordinator(
            scope = this,
            debounceMs = 2_000L,
            onWorkStarted = {
                activeTokens.incrementAndGet()
                AutoCloseable { activeTokens.decrementAndGet() }
            },
            persist = { snapshot ->
                if (snapshot.positionJson.contains("p1")) {
                    firstGate.await()
                }
                saved.add(snapshot)
                true
            },
        )

        coordinator.flushNow(snap("p1"))
        // Token must be active synchronously before the coroutine even executes
        assertEquals(1, activeTokens.get())
        runCurrent()

        // Coalesce a forced save and a subsequent non-forced flush while p1 is in flight
        coordinator.flushNow(snap("p2", force = true))
        coordinator.flushNow(snap("p3", force = false))
        assertEquals(1, activeTokens.get())

        firstGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(0, activeTokens.get())
        assertEquals(2, saved.size)
        assertEquals("""{"cfi":"p1"}""", saved[0].positionJson)
        assertEquals("""{"cfi":"p3"}""", saved[1].positionJson)
        assertTrue("force=true should be preserved when coalescing for the same book/file", saved[1].force)
    }

    @Test
    fun skipsRedundantFlushForAlreadySyncedPositionUnlessForced() = runTest {
        val saved = mutableListOf<ProgressSnapshot>()
        val activeTokens = AtomicInteger(0)
        val coordinator = ProgressSaveCoordinator(
            scope = this,
            debounceMs = 2_000L,
            onWorkStarted = {
                activeTokens.incrementAndGet()
                AutoCloseable { activeTokens.decrementAndGet() }
            },
            persist = { snapshot ->
                saved.add(snapshot)
                true
            },
        )

        coordinator.markSynced(240001L, 240001L, """{"cfi":"p1"}""")

        coordinator.flushNow(snap("p1", force = false))
        assertEquals(0, activeTokens.get())
        advanceUntilIdle()
        assertTrue(saved.isEmpty())

        coordinator.flushNow(snap("p1", force = true))
        assertEquals(1, activeTokens.get())
        advanceUntilIdle()
        assertEquals(0, activeTokens.get())
        assertEquals(1, saved.size)
        assertTrue(saved.single().force)

        // Subsequent non-forced flush for the same synced position is skipped again
        coordinator.flushNow(snap("p1", force = false))
        advanceUntilIdle()
        assertEquals(1, saved.size)
        assertFalse(saved.size > 1)
    }
}
