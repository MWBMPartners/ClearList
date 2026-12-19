package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Ports of iOS ListAlertsTests and CollaborationExtrasTests.noteBatchesRemoveOnlyWhatWasSent, plus the batching timers (SYNC_SPEC §8.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class ListAlertsTest {
    private class Call(
        val listId: UUID,
        val kind: ListAlertKind,
        val itemIds: List<UUID>,
    )

    private class FakeHost : ListAlertsHost {
        override var isAuthenticated = true
        override var accountScope = "account-1"
        val calls = mutableListOf<Call>()
        val registered = mutableListOf<Triple<String, String, PushPlatform>>()
        val keys = mutableListOf<String?>()
        var fail = false
        val unregistered = mutableListOf<String>()
        var reply: suspend () -> NotifyReply = { NotifyReply(200, """{"sent":1}""") }
        val unsent = mutableSetOf<UUID>()

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ): NotifyReply {
            calls += Call(listId, kind, itemIds)
            return reply()
        }

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
            key: String?,
        ) {
            registered += Triple(token, environment, platform)
            keys += key
            if (fail) throw IOException("offline")
        }

        override suspend fun unregisterPushDevice(token: String) {
            unregistered += token
        }

        override fun hasUnsentItems(listId: UUID): Boolean = listId in unsent

        val live = mutableListOf<Pair<String, List<UUID>>>()
        val liveEnded = mutableListOf<String>()

        override suspend fun registerLiveActivity(
            token: String,
            listIds: List<UUID>,
        ) {
            live += token to listIds
            if (fail) throw IOException("offline")
        }

        override suspend fun endLiveActivity(token: String) {
            liveEnded += token
            if (fail) throw IOException("offline")
        }
    }

    private fun TestScope.alerts(
        host: FakeHost = FakeHost(),
        store: PreferenceStore = InMemoryPreferenceStore(),
    ) = ListAlerts(store, host, backgroundScope, nowMillis = { testScheduler.currentTime })

    @Test
    fun `replies decide whether a batch is done, retried, dropped or kept`() {
        assertEquals(ListAlerts.Outcome.Done, ListAlerts.outcome(200, """{"sent":2}"""))
        assertEquals(ListAlerts.Outcome.Retry(43), ListAlerts.outcome(429, """{"retryAfter":42}"""))
        assertEquals(ListAlerts.Outcome.Retry(61), ListAlerts.outcome(429, ""))
        assertEquals(ListAlerts.Outcome.Retry(2), ListAlerts.outcome(429, """{"retryAfter":-5}"""))
        assertEquals(ListAlerts.Outcome.Retry(601), ListAlerts.outcome(429, """{"retryAfter":99999}"""))
        listOf(400, 401, 403, 404, 503).forEach { assertEquals(ListAlerts.Outcome.Drop, ListAlerts.outcome(it, ""), "$it") }
        listOf(500, 502, 504).forEach { assertEquals(ListAlerts.Outcome.Keep, ListAlerts.outcome(it, ""), "$it") }
    }

    @Test
    fun `retry-after that Swift wouldn't decode as an integer counts as absent`() {
        listOf(""""retryAfter":"42"""", """"retryAfter":4.5""", """"retryAfter":null""", """"error":"Too soon"""").forEach {
            assertEquals(ListAlerts.Outcome.Retry(61), ListAlerts.outcome(429, "{$it}"), it)
        }
        assertEquals(ListAlerts.Outcome.Retry(61), ListAlerts.outcome(429, "[42]"))
        assertEquals(ListAlerts.Outcome.Retry(601), ListAlerts.outcome(429, """{"retryAfter":99999999999}"""))
    }

    @Test
    fun `device tokens are kept verbatim and sent as FCM (Android counterpart of deviceTokensAreLowercaseHex)`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val token = "dQw4w9WgXcQ:APA91bH-Mixed_Case-Token"
            alerts.didRegister(token)
            runCurrent()
            assertEquals(token, alerts.deviceToken)
            assertEquals(listOf(Triple(token, "production", PushPlatform.FCM)), host.registered)
        }

    @Test
    fun `every registration carries the key and a new token makes a new one`() =
        runTest {
            val host = FakeHost()
            val ring = PushKeyRing(InMemoryPushKeyVault())
            val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope, keys = ring)
            alerts.didRegister("token-token-token-token-token-token")
            runCurrent()
            alerts.uploadToken() // the next launch: the same token, the same key
            runCurrent()
            assertEquals(2, host.keys.size)
            assertNotNull(host.keys[0])
            assertEquals(host.keys[0], host.keys[1])
            assertEquals(
                32,
                java.util.Base64
                    .getDecoder()
                    .decode(host.keys[0])
                    .size,
            )
            alerts.didRegister("token-two-token-two-token-two-token")
            runCurrent()
            assertEquals(3, host.keys.size)
            assertNotEquals(host.keys[1], host.keys[2])
            // A registration that fails keeps its key as the current one, and sends it again.
            host.fail = true
            alerts.uploadToken()
            host.fail = false
            alerts.uploadToken()
            assertEquals(host.keys[2], host.keys[3])
            assertEquals(host.keys[2], host.keys[4])
            alerts.forgetDevice()
            assertTrue(ring.kids().isEmpty())
        }

    @Test
    fun `a build without keys registers without one`() =
        runTest {
            val host = FakeHost()
            alerts(host).didRegister("token-token-token-token-token-token")
            runCurrent()
            assertEquals(listOf<String?>(null), host.keys)
        }

    @Test
    fun `a signed-out device keeps its token but registers nothing`() =
        runTest {
            val host = FakeHost().apply { isAuthenticated = false }
            val alerts = alerts(host)
            alerts.didRegister("token-token-token-token-token-token")
            runCurrent()
            assertEquals("token-token-token-token-token-token", alerts.deviceToken)
            assertTrue(host.registered.isEmpty())
        }

    @Test
    fun `waiting batches survive a relaunch`() =
        runTest {
            val store = InMemoryPreferenceStore()
            val list = UUID.randomUUID()
            val other = UUID.randomUUID()
            val item = UUID.randomUUID()
            val host = FakeHost()
            val first = alerts(host, store)
            first.itemCollected(list, listIsDone = false)
            first.itemGiven(item, other)
            val waiting = ListAlerts.Pending("account-1", collected = setOf(list), given = mapOf(other to setOf(item)))
            assertEquals(waiting, first.waiting)

            val relaunched = alerts(host, store)
            assertEquals(waiting, relaunched.waiting)
            val reports =
                relaunched.waiting.reports
                    .map { "${it.kind.raw}:${it.listId}" }
                    .sorted()
            assertEquals(listOf("collected:$list", "given:$other").sorted(), reports)
            // Nothing saved, or something unreadable: nothing waiting.
            assertTrue(alerts().waiting.isEmpty)
            listOf("not json", """{"scope":"a","collected":["not-a-uuid"]}""", "{}").forEach { saved ->
                val corrupt = InMemoryPreferenceStore().apply { putString(ListAlerts.PENDING_KEY, saved) }
                assertTrue(alerts(store = corrupt).waiting.isEmpty, saved)
            }
        }

    @Test
    fun `signed-out devices collect nothing`() =
        runTest {
            val alerts = alerts(FakeHost().apply { isAuthenticated = false })
            alerts.itemCollected(UUID.randomUUID(), listIsDone = false)
            alerts.itemGiven(UUID.randomUUID(), UUID.randomUUID())
            alerts.itemNoted(UUID.randomUUID(), UUID.randomUUID())
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `prefs decode the server's shape`() {
        val prefs = Json.decodeFromString<ListAlertPrefs>("""{"itemsGiven":false,"itemsCollected":true}""")
        assertEquals(ListAlertPrefs(itemsGiven = false, itemsCollected = true), prefs)
        assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = true), ListAlertPrefs.DEFAULT)
    }

    @Test
    fun `note batches remove only what was sent`() {
        val list = UUID.randomUUID()
        val cake = UUID.randomUUID()
        val dip = UUID.randomUUID()
        var waiting = ListAlerts.Pending("a", noted = mapOf(list to setOf(cake, dip)))
        assertEquals(setOf(cake, dip), waiting.items(ListAlertKind.NOTED, list))
        assertEquals(listOf(ListAlertKind.NOTED), waiting.reports.map { it.kind })
        waiting = waiting.remove(ListAlertKind.NOTED, setOf(cake), list)
        assertEquals(mapOf(list to setOf(dip)), waiting.noted)
        waiting = waiting.remove(ListAlertKind.NOTED, setOf(dip), list)
        assertTrue(waiting.noted.isEmpty() && waiting.isEmpty)
        assertTrue(waiting.items(ListAlertKind.SHOPPING, list).isEmpty())
    }

    @Test
    fun `ticks report once the user pauses, and every tick restarts the wait`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            alerts.itemCollected(list, listIsDone = false)
            advanceTimeBy(60_000)
            alerts.itemCollected(list, listIsDone = false)
            advanceTimeBy(89_000)
            runCurrent()
            assertTrue(host.calls.isEmpty())
            advanceTimeBy(1_001)
            assertEquals(1, host.calls.size)
            assertEquals(ListAlertKind.COLLECTED, host.calls[0].kind)
            assertTrue(host.calls[0].itemIds.isEmpty())
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `a finished list reports after five seconds`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            alerts.itemCollected(UUID.randomUUID(), listIsDone = true)
            advanceTimeBy(5_001)
            assertEquals(1, host.calls.size)
        }

    @Test
    fun `hand-offs gather their items per list and send them after twenty seconds`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            val milk = UUID.randomUUID()
            val eggs = UUID.randomUUID()
            alerts.itemGiven(milk, list)
            alerts.itemGiven(eggs, list)
            advanceTimeBy(20_001)
            assertEquals(1, host.calls.size)
            assertEquals(ListAlertKind.GIVEN, host.calls[0].kind)
            assertEquals(setOf(milk, eggs), host.calls[0].itemIds.toSet())
            assertTrue(host.calls[0].itemIds.all { it.toString() == it.toString().lowercase() })
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `an item given while its batch is sending stays for the next report`() =
        runTest {
            val host = FakeHost()
            val gate = CompletableDeferred<Unit>()
            host.reply = {
                gate.await()
                NotifyReply(200, "{}")
            }
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            val milk = UUID.randomUUID()
            val eggs = UUID.randomUUID()
            alerts.itemGiven(milk, list)
            advanceTimeBy(20_001)
            alerts.itemGiven(eggs, list)
            gate.complete(Unit)
            runCurrent()
            assertEquals(mapOf(list to setOf(eggs)), alerts.waiting.given)
            advanceTimeBy(20_001)
            assertEquals(listOf(eggs), host.calls.last().itemIds)
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `a report waits while the list's own edits are still uploading`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            host.unsent += list
            alerts.itemNoted(UUID.randomUUID(), list)
            advanceTimeBy(20_001)
            assertTrue(host.calls.isEmpty())
            host.unsent.clear()
            advanceTimeBy(10_001)
            assertEquals(ListAlertKind.NOTED, host.calls.single().kind)
        }

    @Test
    fun `too soon retries after the server's wait, faults keep the batch, refusals drop it`() =
        runTest {
            val host = FakeHost()
            host.reply = { NotifyReply(429, """{"error":"Too soon","retryAfter":30}""") }
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            alerts.itemCollected(list, listIsDone = true)
            advanceTimeBy(5_001)
            assertEquals(1, host.calls.size)
            host.reply = { throw IOException("offline") }
            advanceTimeBy(31_001)
            assertEquals(2, host.calls.size)
            assertEquals(setOf(list), alerts.waiting.collected)
            advanceTimeBy(600_000)
            assertEquals(2, host.calls.size) // kept for the next launch, not retried in a loop
            host.reply = { NotifyReply(403, """{"error":"Not allowed"}""") }
            alerts.reportNow()?.join()
            assertEquals(3, host.calls.size)
            assertTrue(alerts.waiting.isEmpty)
            assertNull(alerts.reportNow())
        }

    @Test
    fun `another account's batches are dropped and never sent`() =
        runTest {
            val host = FakeHost()
            val store = InMemoryPreferenceStore()
            val alerts = alerts(host, store)
            val theirs = UUID.randomUUID()
            alerts.itemGiven(UUID.randomUUID(), theirs)
            host.accountScope = "account-2"
            alerts.reportNow()?.join()
            assertTrue(host.calls.isEmpty())
            advanceTimeBy(20_001)
            assertTrue(host.calls.isEmpty())
            val mine = UUID.randomUUID()
            alerts.itemCollected(mine, listIsDone = false)
            assertEquals(ListAlerts.Pending("account-2", collected = setOf(mine)), alerts.waiting)
            assertEquals(alerts.waiting, alerts(host, store).waiting)
        }

    @Test
    fun `forgetting the device reports what's waiting, then unregisters the token`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            alerts.didRegister("fcm-token-fcm-token-fcm-token-fcm-token")
            alerts.itemGiven(UUID.randomUUID(), UUID.randomUUID())
            alerts.forgetDevice()
            assertEquals(ListAlertKind.GIVEN, host.calls.single().kind)
            assertEquals(listOf("fcm-token-fcm-token-fcm-token-fcm-token"), host.unregistered)
            assertEquals(ListAlerts.Pending("guest"), alerts.waiting)
            advanceTimeBy(60_000)
            assertEquals(1, host.calls.size)
        }

    @Test
    fun `forgetting the device gives up after five seconds offline`() =
        runTest {
            val host = FakeHost()
            host.reply = { awaitCancellation() }
            val alerts = alerts(host)
            alerts.didRegister("fcm-token-fcm-token-fcm-token-fcm-token")
            alerts.itemCollected(UUID.randomUUID(), listIsDone = false)
            val started = testScheduler.currentTime
            alerts.forgetDevice()
            assertEquals(5_000, testScheduler.currentTime - started)
            assertTrue(host.unregistered.isEmpty())
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `telling everyone you're shopping goes at once`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            assertEquals(ListAlerts.Outcome.Done, alerts.tellShopping(list))
            assertEquals(ListAlertKind.SHOPPING, host.calls.single().kind)
            assertTrue(
                host.calls
                    .single()
                    .itemIds
                    .isEmpty(),
            )
            host.reply = { throw IOException("offline") }
            assertEquals(ListAlerts.Outcome.Keep, alerts.tellShopping(list))
            host.isAuthenticated = false
            assertEquals(ListAlerts.Outcome.Drop, alerts.tellShopping(list))
            assertEquals(2, host.calls.size)
            assertTrue(alerts.waiting.isEmpty)
        }

    // The progress reporter and the live registration (docs/widgets/DESIGN.md W28, W30)

    @Test
    fun `a burst of edits reports counts once, three seconds after the last, with no item ids`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            alerts.listChanged(list)
            advanceTimeBy(2_000)
            alerts.listChanged(list)
            advanceTimeBy(2_999)
            runCurrent()
            assertTrue(host.calls.isEmpty())
            advanceTimeBy(1)
            runCurrent()
            val call = host.calls.single()
            assertEquals(ListAlertKind.PROGRESS, call.kind)
            assertEquals(list, call.listId)
            // Counts only: no item ids cross the network for progress.
            assertTrue(call.itemIds.isEmpty())
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `each list has its own progress wait`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            alerts.listChanged(first)
            alerts.listChanged(second)
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals(setOf(first, second), host.calls.map { it.listId }.toSet())
        }

    @Test
    fun `too soon retries once after the server's wait at most ten seconds, and nothing else is retried`() =
        runTest {
            val host = FakeHost().apply { reply = { NotifyReply(429, """{"retryAfter":4}""") } }
            val alerts = alerts(host)
            alerts.listChanged(UUID.randomUUID())
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals(1, host.calls.size)
            advanceTimeBy(4_001)
            runCurrent()
            // The retry also hears 429: it is not retried again.
            assertEquals(2, host.calls.size)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(2, host.calls.size)

            val long = FakeHost().apply { reply = { NotifyReply(429, """{"retryAfter":99}""") } }
            val other = alerts(long)
            other.listChanged(UUID.randomUUID())
            advanceTimeBy(3_000 + 9_999)
            runCurrent()
            assertEquals(1, long.calls.size)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(2, long.calls.size)
        }

    @Test
    fun `any other reply or a network error is dropped`() =
        runTest {
            for (status in listOf(400, 403, 500, 503)) {
                val host = FakeHost().apply { reply = { NotifyReply(status, "") } }
                alerts(host).listChanged(UUID.randomUUID())
                advanceTimeBy(100_000)
                runCurrent()
                assertEquals(1, host.calls.size, "$status")
            }
            val offline = FakeHost().apply { reply = { throw IOException("offline") } }
            alerts(offline).listChanged(UUID.randomUUID())
            advanceTimeBy(100_000)
            runCurrent()
            assertEquals(1, offline.calls.size)
        }

    @Test
    fun `the limits are the designs`() {
        assertEquals(3.seconds, ListAlerts.PROGRESS_PAUSE)
        assertEquals(5.seconds, ListAlerts.PROGRESS_MIN_GAP)
        assertEquals(10L, ListAlerts.PROGRESS_RETRY_CAP)
    }

    @Test
    fun `the lists own edits are allowed to upload first but not forever`() =
        runTest {
            val list = UUID.randomUUID()
            val host = FakeHost().apply { unsent += list }
            val alerts = alerts(host)
            alerts.listChanged(list)
            advanceTimeBy(3_001)
            runCurrent()
            assertTrue(host.calls.isEmpty())
            host.unsent.clear()
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals(1, host.calls.size)

            // Still uploading: the first wait, then four more, and it reports anyway (iOS ListProgressTiming.uploadWaits).
            val stuck = FakeHost().apply { unsent += list }
            alerts(stuck).listChanged(list)
            advanceTimeBy(3_000 * 4 + 1)
            runCurrent()
            assertTrue(stuck.calls.isEmpty())
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(1, stuck.calls.size)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(1, stuck.calls.size)
        }

    @Test
    fun `a short retry after is kept`() =
        runTest {
            val host = FakeHost().apply { reply = { NotifyReply(429, """{"retryAfter":4}""") } }
            alerts(host).listChanged(UUID.randomUUID())
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(1, host.calls.size)
            advanceTimeBy(3_999)
            runCurrent()
            assertEquals(1, host.calls.size)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, host.calls.size)
        }

    @Test
    fun `a second report waits out the five second gap`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            alerts.listChanged(list)
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(1, host.calls.size)
            // Sent a moment ago, so the next wait is the rest of the 5 s gap, not the 3 s debounce.
            alerts.listChanged(list)
            advanceTimeBy(4_999)
            runCurrent()
            assertEquals(1, host.calls.size)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, host.calls.size)
        }

    @Test
    fun `a signed-out device reports nothing and nothing is saved`() =
        runTest {
            val store = InMemoryPreferenceStore()
            val host = FakeHost().apply { isAuthenticated = false }
            alerts(host, store).listChanged(UUID.randomUUID())
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue(host.calls.isEmpty())
            assertNull(store.getString(ListAlerts.PENDING_KEY))
        }

    @Test
    fun `a signed-out device reports no progress`() =
        runTest {
            val host = FakeHost().apply { isAuthenticated = false }
            alerts(host).listChanged(UUID.randomUUID())
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue(host.calls.isEmpty())
        }

    @Test
    fun `progress is not saved for a relaunch`() =
        runTest {
            val store = InMemoryPreferenceStore()
            alerts(FakeHost(), store).listChanged(UUID.randomUUID())
            assertTrue(alerts(FakeHost(), store).waiting.isEmpty)
            assertTrue(store.getString(ListAlerts.PENDING_KEY) == null)
        }

    @Test
    fun `the live registration sends the FCM token and the shared lists, once the device has a token`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            val list = UUID.randomUUID()
            alerts.liveStarted(listOf(list))
            runCurrent()
            assertTrue(host.live.isEmpty(), "no token yet")
            // The token arrives while the notice runs: it registers then (iOS: each token update registers).
            alerts.didRegister("token-token-token-token-token-token")
            runCurrent()
            assertEquals(listOf("token-token-token-token-token-token" to listOf(list)), host.live)
            // Duplicates fold.
            alerts.liveStarted(listOf(list, list))
            runCurrent()
            assertEquals(2, host.live.size)
            assertEquals(listOf(list), host.live.last().second)
            // A changed token registers again.
            alerts.didRegister("other-token-other-token-other-token")
            runCurrent()
            assertEquals("other-token-other-token-other-token", host.live.last().first)
            alerts.liveStarted(emptyList())
            runCurrent()
            assertEquals(3, host.live.size)
            alerts.liveEnded()
            runCurrent()
            assertEquals(listOf("other-token-other-token-other-token"), host.liveEnded)
        }

    @Test
    fun `a token that arrives after the end registers nothing`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            alerts.liveStarted(listOf(UUID.randomUUID()))
            alerts.liveEnded()
            alerts.didRegister("late-token-late-token-late-token")
            runCurrent()
            assertTrue(host.live.isEmpty())
        }

    @Test
    fun `a registration holds at most twenty lists and its failures are ignored`() =
        runTest {
            val host = FakeHost()
            val alerts = alerts(host)
            alerts.didRegister("token-token-token-token-token-token")
            runCurrent()
            host.fail = true
            alerts.liveStarted(List(25) { UUID.randomUUID() })
            runCurrent()
            assertEquals(
                20,
                host.live
                    .single()
                    .second.size,
            )
            alerts.liveEnded()
            runCurrent()
            assertEquals(1, host.liveEnded.size)
        }
}
