package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Ports of iOS `ListAlertsTests`' batching, schedule and forgetting the device (ListAlertsTests.swift:116-242, TB9):
 * [ListAlerts] over a host that, as iOS's `StubBackend` does, takes a moment to answer a report, so a timer a tick should
 * have cancelled would send the batch a second time while the first report is still out. The waits are the test
 * scheduler's virtual time (iOS records what its `sleep` stand-in is asked for).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListAlertsPortTest {
    private class Report(
        val listId: UUID,
        val kind: ListAlertKind,
        val itemIds: Set<UUID>,
        /** The test clock when it went, in milliseconds. */
        val at: Long,
    )

    /** `list-notify` and the push RPCs, answering 200 after a moment (the network: others run while a report is out). */
    private class SlowHost(
        private val clock: () -> Long,
    ) : ListAlertsHost {
        override var isAuthenticated = true
        override var accountScope = "account-1"
        val notified = mutableListOf<Report>()
        val registered = mutableListOf<String>()
        val unregistered = mutableListOf<String>()

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ): NotifyReply {
            notified += Report(listId, kind, itemIds.toSet(), clock())
            delay(5)
            return NotifyReply(200, """{"sent":1}""")
        }

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
            key: String?,
        ) {
            registered += token
        }

        override suspend fun unregisterPushDevice(token: String) {
            unregistered += token
        }

        override fun hasUnsentItems(listId: UUID): Boolean = false
    }

    private fun TestScope.host() = SlowHost { testScheduler.currentTime }

    private fun TestScope.alerts(
        host: SlowHost,
        store: PreferenceStore = InMemoryPreferenceStore(),
    ) = ListAlerts(store, host, backgroundScope)

    @Test
    fun `ticking several items in the window sends one report`() =
        runTest {
            val host = host()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            repeat(3) { alerts.itemCollected(list, listIsDone = false) }
            assertEquals(setOf(list), alerts.waiting.collected)

            advanceTimeBy(ListAlerts.COLLECTED_PAUSE.inWholeMilliseconds - 1)
            assertTrue(host.notified.isEmpty(), "nothing is sent while the window is open")
            advanceTimeBy(1_000)
            // Let any stray timer run: still one report.
            advanceTimeBy(10 * 60_000)

            assertEquals(1, host.notified.size)
            assertEquals(list, host.notified[0].listId)
            assertEquals(ListAlertKind.COLLECTED, host.notified[0].kind)
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `handed-off items go in one report per list`() =
        runTest {
            val host = host()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            alerts.itemGiven(a, list)
            alerts.itemGiven(b, list)

            advanceTimeBy(ListAlerts.GIVEN_PAUSE.inWholeMilliseconds - 1)
            assertTrue(host.notified.isEmpty())
            advanceTimeBy(1_000)
            advanceTimeBy(10 * 60_000)

            assertEquals(1, host.notified.size)
            assertEquals(ListAlertKind.GIVEN, host.notified[0].kind)
            assertEquals(setOf(a, b), host.notified[0].itemIds)
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `each kind waits its own window`() =
        runTest {
            assertEquals(90.seconds, ListAlerts.COLLECTED_PAUSE)
            assertEquals(5.seconds, ListAlerts.FINISHED_PAUSE)
            assertEquals(20.seconds, ListAlerts.GIVEN_PAUSE)
            assertEquals(10.seconds, ListAlerts.UPLOAD_WAIT)
            val host = host()
            val alerts = alerts(host)
            val ticked = UUID.randomUUID()
            val finished = UUID.randomUUID()
            val given = UUID.randomUUID()
            val noted = UUID.randomUUID()
            alerts.itemCollected(ticked, listIsDone = false)
            alerts.itemCollected(finished, listIsDone = true)
            alerts.itemGiven(UUID.randomUUID(), given)
            alerts.itemNoted(UUID.randomUUID(), noted)

            advanceTimeBy(10 * 60_000)

            assertEquals(
                mapOf(ticked to 90_000L, finished to 5_000L, given to 20_000L, noted to 20_000L),
                host.notified.associate { it.listId to it.at },
            )
            assertEquals(setOf(ListAlertKind.COLLECTED, ListAlertKind.GIVEN, ListAlertKind.NOTED), host.notified.map { it.kind }.toSet())
            assertEquals(4, host.notified.size)
        }

    @Test
    fun `another account's waiting batch is left behind`() =
        runTest {
            val store = InMemoryPreferenceStore()
            val theirs = UUID.randomUUID()
            val before = host().apply { accountScope = "someone-else" }
            val earlierProcess = Job()
            ListAlerts(store, before, CoroutineScope(backgroundScope.coroutineContext + earlierProcess))
                .itemCollected(theirs, listIsDone = false)
            earlierProcess.cancel()
            assertEquals(ListAlerts.Pending("someone-else", collected = setOf(theirs)), alerts(before, store).waiting)

            // The app opens again, signed in as another account, and the batch saved for the first is waiting.
            val host = host()
            val alerts = alerts(host, store)
            val list = UUID.randomUUID()
            alerts.itemCollected(list, listIsDone = false)

            assertEquals("account-1", alerts.waiting.scope)
            assertEquals(setOf(list), alerts.waiting.collected)
            advanceTimeBy(10 * 60_000)
            assertEquals(listOf(list), host.notified.map { it.listId })
        }

    @Test
    fun `forgetting the device signed out does nothing`() =
        runTest {
            val host = host()
            val alerts = alerts(host)
            alerts.didRegister("token-token-token-token-token-token")
            host.isAuthenticated = false

            alerts.forgetDevice()
            runCurrent()

            assertTrue(host.unregistered.isEmpty())
            assertTrue(host.registered.isEmpty())
            assertEquals("token-token-token-token-token-token", alerts.deviceToken)
        }
}
