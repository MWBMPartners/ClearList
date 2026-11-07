package com.mwbm.clearlist.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS ListSubscriberCountsTests, CoalescingRunnerTests, SharedPullCursorTests and CoalescedWriteTests. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncHelpersTest {
    @Test
    fun `channel closes only when the last presenter leaves`() {
        val counts = ListSubscriberCounts()
        val listId = UUID.randomUUID()
        val closes = mutableListOf<Boolean>()
        counts.add(listId) // list screen
        counts.add(listId) // shopping mode over it
        closes += counts.remove(listId)
        closes += counts.remove(listId) // last presenter
        counts.add(listId)
        closes += counts.remove(listId)
        assertEquals(listOf(false, true, true), closes)
    }

    @Test
    fun `releasing a channel no presenter counted closes it`() {
        assertTrue(ListSubscriberCounts().remove(UUID.randomUUID()))
    }

    @Test
    fun `forgetting a list drops only that list's presenters`() {
        val counts = ListSubscriberCounts()
        val forgotten = UUID.randomUUID()
        val other = UUID.randomUUID()
        repeat(2) {
            counts.add(forgotten)
            counts.add(other)
        }
        counts.forget(forgotten)
        assertEquals(listOf(true, false, true), listOf(counts.remove(forgotten), counts.remove(other), counts.remove(other)))
    }

    private fun TestScope.startRun(
        runner: CoalescingRunner,
        pass: suspend () -> Unit,
    ): Job = launch { runner.run(pass) }.also { runCurrent() }

    @Test
    fun `overlapping triggers share one pass plus one trailing pass`() =
        runTest {
            val runner = CoalescingRunner(this)
            val gate = CompletableDeferred<Unit>()
            var passes = 0
            val pass: suspend () -> Unit = {
                passes++
                if (passes == 1) gate.await()
            }
            val first = startRun(runner, pass)
            val second = startRun(runner, pass)
            val third = startRun(runner, pass)
            assertEquals(1, passes)
            gate.complete(Unit)
            first.join()
            second.join()
            third.join()
            assertEquals(2, passes)
            runner.run(pass)
            assertEquals(3, passes)
        }

    @Test
    fun `cancel detaches the in-flight pass without blocking the next one`() =
        runTest {
            val runner = CoalescingRunner(this)
            val gate = CompletableDeferred<Unit>()
            var passes = 0
            val stale =
                startRun(runner) {
                    passes++
                    gate.await()
                }
            val joined = startRun(runner) { passes++ }
            runner.cancel()
            runner.run { passes++ }
            assertEquals(2, passes)
            gate.complete(Unit)
            stale.join()
            joined.join()
            assertEquals(2, passes)
        }

    @Test
    fun `on an immediate dispatcher a pass that never suspends doesn't hold up the next run`() =
        runTest {
            // The engine's scope is Main.immediate, where a launch from the main thread runs at once.
            val runner = CoalescingRunner(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
            var passes = 0
            runner.run { passes++ }
            runner.run { passes++ }
            assertEquals(2, passes)
        }

    @Test
    fun `a forced list pulls in full until the window ends without losing its cursor`() {
        val store = InMemoryPreferenceStore()
        val cursor = SharedPullCursor(store, "account-a")
        val forced = UUID.randomUUID()
        val other = UUID.randomUUID()
        val stamp = Instant.parse("2026-10-14T09:30:15.654321Z")
        val now = Instant.ofEpochSecond(5_000)
        cursor.advance(forced, stamp)
        cursor.advance(other, stamp)
        assertEquals(stamp.toString(), store.getString("clearlist.sharedSync.account-a.$forced"))
        cursor.forceFullPull(forced, now.plusSeconds(3600))
        assertNull(cursor.pullStart(forced, now))
        assertNull(cursor.pullStart(forced, now.plusSeconds(3599)))
        assertEquals(stamp, cursor.pullStart(other, now))
        assertEquals(stamp, cursor.lastSync(forced), "the window keeps the cursor")
        assertEquals(stamp, cursor.pullStart(forced, now.plusSeconds(3601)))
        assertEquals(stamp, cursor.pullStart(forced, now), "an expired window was cleared")
        cursor.forceFullPull(forced, now.plusSeconds(3600))
        cursor.forget(forced)
        assertNull(cursor.pullStart(forced, now))
        assertNull(cursor.lastSync(forced))
        cursor.advance(forced, stamp)
        assertEquals(stamp, cursor.pullStart(forced, now), "forget also ended the window")
        cursor.restart(other)
        assertNull(cursor.pullStart(other, now))
        assertEquals(setOf("clearlist.sharedSync.account-a.$forced"), store.keys("clearlist.sharedSync.account-a."))
    }

    @Test
    fun `a pull's worth of requests is one write`() =
        runTest {
            var writes = 0
            val writer = CoalescedWrite(this) { writes++ }
            repeat(200) { writer.request() }
            assertEquals(0, writes)
            runCurrent()
            assertEquals(1, writes)
        }

    @Test
    fun `an immediate write absorbs the pending request`() =
        runTest {
            var writes = 0
            val writer = CoalescedWrite(this) { writes++ }
            writer.request()
            writer.now()
            assertEquals(1, writes)
            runCurrent()
            assertEquals(1, writes)
            writer.request()
            runCurrent()
            assertEquals(2, writes)
        }
}
