package com.mwbm.clearlist.core.wear

import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The watch's side of the link (iOS `WatchConnectivityManager`, whose Watch test target holds only Xcode's template, so
 * these pin what the Swift does): a tick queued with its order, shown at once and sent while the phone can be reached;
 * replayed when the phone is back, with the same operation id and sequence; dropped only when the phone answers.
 */
class WatchSessionTest {
    private class FakePhone : PhoneLink {
        var reachable = true
        var delivers = true
        val sent = mutableListOf<WatchMessage>()

        override suspend fun isReachable() = reachable

        override suspend fun send(message: WatchMessage): Boolean {
            if (!reachable || !delivers) return false
            sent += message
            return true
        }

        fun toggles() = sent.filterIsInstance<WatchMessage.Toggle>()

        fun syncs() = sent.count { it == WatchMessage.RequestSync }
    }

    private val outboxStorage = InMemoryBlobStore()
    private val cacheStorage = InMemoryBlobStore()
    private val phone = FakePhone()
    private val now = Instant.parse("2026-10-30T12:00:00Z")

    private fun session(): WatchSession {
        val outbox = WatchOutbox(outboxStorage)
        return WatchSession(outbox, WatchSnapshotCache(cacheStorage, outbox), phone) { now }
    }

    private fun item(
        id: String,
        checked: Boolean = false,
    ) = WatchItemSnapshot(id, "Item $id", "", 1.0, "each", checked)

    private fun list(
        id: String = "groceries",
        scope: String = "alice",
        readOnly: Boolean? = false,
        items: List<WatchItemSnapshot> = listOf(item("milk"), item("eggs", checked = true)),
    ) = WatchListSnapshot(id, "Groceries", "🛒", "#34C759", true, items = items, accountScope = scope, isReadOnly = readOnly)

    private fun context(
        vararg lists: WatchListSnapshot,
        scope: String = "alice",
        grocery: String = "groceries",
    ) = PhoneListsContext(scope, WatchSnapshotJson.encode(lists.toList()), grocery, 1.0)

    private fun WatchSession.checked(item: String) =
        state.value.lists
            .single()
            .items
            .single { it.id == item }
            .isChecked

    @Test
    fun `starting with the phone's last lists shows them, asks for a sync and is ready for ticks`() =
        runTest {
            val session = session()
            session.activate(available = true, received = context(list()))
            assertEquals(
                listOf("groceries"),
                session.state.value.lists
                    .map { it.id },
            )
            assertEquals(
                "groceries",
                session.state.value.groceryList
                    ?.id,
            )
            assertTrue(session.state.value.isReadyForChanges)
            assertEquals(1, phone.syncs())

            // A new watch the phone hasn't sent anything yet starts quietly (iOS shows "Open Clearlist before adding
            // changes from another app." until the phone's first lists).
            val fresh =
                WatchSession(
                    WatchOutbox(InMemoryBlobStore()),
                    WatchSnapshotCache(InMemoryBlobStore(), WatchOutbox(InMemoryBlobStore())),
                    phone,
                )
            fresh.activate(available = true, received = null)
            assertNull(fresh.state.value.syncError)
            assertTrue(
                fresh.state.value.lists
                    .isEmpty(),
            )

            // Without the Data Layer nothing can be ticked.
            val offline = session()
            offline.activate(available = false, received = null)
            assertFalse(offline.state.value.isReadyForChanges)
            offline.toggleItem("groceries", "milk", currentlyChecked = false)
            assertTrue(phone.toggles().isEmpty())
        }

    @Test
    fun `a tick is queued in order, shown at once, kept for the next launch and sent with its operation id`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            assertTrue(session.checked("milk"))
            val sent = phone.toggles().single()
            assertEquals(WatchToggle("groceries", "milk", true, now, sent.toggle.sourceId, 1), sent.toggle)
            assertEquals("alice", sent.accountScope)

            // The next launch shows the tick before the phone answers.
            val relaunched = session()
            relaunched.load()
            assertTrue(relaunched.checked("milk"))
        }

    @Test
    fun `out of reach, ticks stay queued and all go, in order, once the phone is back`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            phone.reachable = false
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            session.toggleItem("groceries", "milk", currentlyChecked = true)
            session.toggleItem("groceries", "eggs", currentlyChecked = true)
            assertTrue(phone.toggles().isEmpty())
            assertFalse(session.checked("milk"))
            assertFalse(session.checked("eggs"))

            phone.reachable = true
            session.reachabilityChanged(true)
            assertEquals(listOf(1L, 2L, 3L), phone.toggles().map { it.toggle.sourceSequence })
            assertEquals(listOf(true, false, false), phone.toggles().map { it.toggle.targetChecked })
            assertEquals(2, phone.syncs())
        }

    @Test
    fun `a sent tick isn't sent again until the phone is back, and a replay keeps its id and sequence`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            val first = phone.toggles().single()

            // In flight: another flush, or fresh lists, leave it alone.
            session.flushPendingToggles()
            session.receive(context(list()))
            assertEquals(1, phone.toggles().size)

            // The phone went and came back without answering: it may have missed it, so it goes again, unchanged.
            session.reachabilityChanged(false)
            session.reachabilityChanged(true)
            assertEquals(listOf(first, first), phone.toggles())

            // A relaunch replays it too.
            session().activate(true, null)
            assertEquals(listOf(first, first, first), phone.toggles())
        }

    @Test
    fun `a send that fails is tried again at the next flush`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            phone.delivers = false
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            assertTrue(phone.toggles().isEmpty())
            phone.delivers = true
            session.flushPendingToggles()
            assertEquals(1, phone.toggles().size)
        }

    @Test
    fun `the phone's acceptance clears the tick, and the next lists show the phone's state`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            val sent = phone.toggles().single()
            session.receive(WatchMessage.Receipt(true, sent.operationId, "alice"))
            assertTrue(WatchOutbox(outboxStorage).toggles("alice").isEmpty())

            // Nothing is pending, so the phone's lists stand as they are.
            session.receive(context(list()))
            assertFalse(session.checked("milk"))
            session.reachabilityChanged(true)
            assertEquals(1, phone.toggles().size)
        }

    @Test
    fun `lists from the phone show the queued ticks over them until the phone accepts them`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            phone.reachable = false
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            session.receive(context(list()))
            assertTrue(session.checked("milk"))
            assertEquals("groceries", session.state.value.groceryListId)
        }

    @Test
    fun `a refusal for another account drops it, for this account keeps it and shows why`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            val sent = phone.toggles().single()

            session.receive(WatchMessage.Receipt(false, sent.operationId, "alice", "Busy"))
            assertEquals("Busy", session.state.value.syncError)
            assertEquals(1, WatchOutbox(outboxStorage).toggles("alice").size)
            // No longer in flight: the next flush sends it again.
            session.flushPendingToggles()
            assertEquals(2, phone.toggles().size)
            session.dismissSyncError()
            assertNull(session.state.value.syncError)

            // The watch's queue has moved to bob meanwhile: alice's tick can never be accepted.
            WatchOutbox(outboxStorage).activate("bob")
            session.receive(WatchMessage.Receipt(false, sent.operationId, "alice", WatchInboxError.ACCOUNT_CHANGED.message))
            assertEquals("Your ClearList account changed. Reopen this action and try again.", session.state.value.syncError)
            val outbox = WatchOutbox(outboxStorage)
            outbox.activate("alice")
            assertTrue(outbox.toggles("alice").isEmpty())
        }

    @Test
    fun `a refusal naming no tick lets every one in flight go again`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            session.receive(WatchMessage.Receipt(false, null, null, null))
            session.flushPendingToggles()
            assertEquals(2, phone.toggles().size)
        }

    @Test
    fun `the phone moving to another account drops the old account's ticks and shows the new lists`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            phone.reachable = false
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            session.receive(context(list(id = "bobs", scope = "bob"), scope = "bob", grocery = "bobs"))
            assertEquals(
                listOf("bobs"),
                session.state.value.lists
                    .map { it.id },
            )
            phone.reachable = true
            session.reachabilityChanged(true)
            assertTrue(phone.toggles().isEmpty())
            assertEquals("bob", WatchOutbox(outboxStorage).activeScope())
        }

    @Test
    fun `a signed-out phone clears the watch, and lists naming another account are ignored`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.receive(context(list(scope = "eve"), scope = "alice"))
            assertEquals(
                "alice",
                session.state.value.lists
                    .single()
                    .accountScope,
            )

            session.receive(PhoneListsContext("", null, "", 2.0))
            assertTrue(
                session.state.value.lists
                    .isEmpty(),
            )
            assertFalse(session.state.value.isReadyForChanges)
            assertEquals("", session.state.value.groceryListId)
            val relaunched = session()
            relaunched.load()
            assertTrue(
                relaunched.state.value.lists
                    .isEmpty(),
            )
        }

    @Test
    fun `a view-only list, or a list or item gone, can't be ticked, in iOS's words`() =
        runTest {
            val session = session()
            session.activate(true, context(list(readOnly = true)))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            assertEquals("This list is read-only. Open ClearList to refresh your access.", session.state.value.syncError)
            assertFalse(session.checked("milk"))
            session.dismissSyncError()

            // A snapshot that doesn't say is view-only too.
            session.receive(context(list(readOnly = null)))
            session.toggleItem("groceries", "milk", currentlyChecked = false)
            assertEquals(WatchInboxError.READ_ONLY.message, session.state.value.syncError)

            session.toggleItem("gone", "milk", currentlyChecked = false)
            assertEquals(WatchInboxError.ACCOUNT_CHANGED.message, session.state.value.syncError)
            assertTrue(phone.toggles().isEmpty())
        }

    @Test
    fun `starting again keeps the watch's own lists over the phone's last ones`() =
        runTest {
            val first = session()
            first.activate(true, context(list()))
            phone.reachable = false
            first.toggleItem("groceries", "milk", currentlyChecked = false)

            // The phone's last snapshot predates the tick: the kept lists, with it, stay.
            val second = session()
            second.activate(true, context(list()))
            assertTrue(second.checked("milk"))
        }

    // --- v2: reviews, adds, held ticks (docs/widgets/DESIGN.md W16, W32, W33, §8.5) ---

    private fun waiting(id: String) =
        WatchItemSnapshot(id, "Item $id", "", 1.0, "each", false, isPending = true, tick = "allowed", pendingBy = "Sam", pendingAt = now)

    private fun adminList() =
        list(
            items = listOf(waiting("a"), waiting("b"), item("c")),
        ).copy(isAdmin = true, isShared = true, needsApproval = true, canAdd = true)

    @Test
    fun `a review leaves the approvals at once, is sent, and a refusal brings the rows back with the phone's words`() =
        runTest {
            val session = session()
            session.activate(true, context(adminList()))
            assertEquals(2, session.state.value.chores.approvals.size)
            session.review("groceries", listOf("a"), WatchReviewAction.CONFIRM)
            assertEquals(1, session.state.value.chores.approvals.size)
            assertTrue(session.checked("c").not())
            val sent = phone.sent.filterIsInstance<WatchMessage.Review>().single()
            assertEquals(listOf("a"), sent.itemIds)
            assertEquals(1, session.state.value.queued)

            session.receive(WatchMessage.Receipt(false, sent.operationId, "alice", "You can't approve ticks on Groceries any more."))
            assertEquals(2, session.state.value.chores.approvals.size)
            assertEquals("You can't approve ticks on Groceries any more.", session.state.value.syncError)
            assertEquals(0, session.state.value.queued)
        }

    @Test
    fun `an accepted review stays shown approved over the phone's old lists until the new ones arrive`() =
        runTest {
            val session = session()
            session.activate(true, context(adminList()))
            session.review("groceries", listOf("a", "b"), WatchReviewAction.CONFIRM)
            session.receive(context(adminList()))
            assertTrue(
                session.state.value.chores.approvals
                    .isEmpty(),
            )
            val sent = phone.sent.filterIsInstance<WatchMessage.Review>().single()
            session.receive(WatchMessage.Receipt(true, sent.operationId, "alice"))
            assertEquals(0, session.state.value.queued)
        }

    @Test
    fun `only an admin can review, and a review waits out of reach`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.review("groceries", listOf("milk"), WatchReviewAction.CONFIRM)
            assertTrue(phone.sent.filterIsInstance<WatchMessage.Review>().isEmpty())
            assertEquals("This list is read-only. Open ClearList to refresh your access.", session.state.value.syncError)

            val admin = session()
            admin.activate(true, null)
            admin.receive(context(adminList()))
            phone.reachable = false
            admin.review("groceries", listOf("a"), WatchReviewAction.REJECT)
            assertTrue(phone.sent.filterIsInstance<WatchMessage.Review>().isEmpty())
            phone.reachable = true
            admin.reachabilityChanged(true)
            assertEquals(1, phone.sent.filterIsInstance<WatchMessage.Review>().size)
        }

    @Test
    fun `an add is queued, sent, and kept while the phone is away`() =
        runTest {
            val session = session()
            session.activate(true, context(adminList()))
            phone.reachable = false
            session.addItem("groceries", "  milk and eggs ")
            assertEquals(1, session.state.value.queued)
            phone.reachable = true
            session.reachabilityChanged(true)
            val add = phone.sent.filterIsInstance<WatchMessage.Add>().single()
            assertEquals("milk and eggs", add.text)
            session.receive(WatchMessage.Receipt(true, add.operationId, "alice"))
            assertEquals(0, session.state.value.queued)
        }

    @Test
    fun `an add the phone refuses is dropped with its reason`() =
        runTest {
            val session = session()
            session.activate(true, context(adminList()))
            session.addItem("groceries", "milk")
            val add = phone.sent.filterIsInstance<WatchMessage.Add>().single()
            session.receive(WatchMessage.Receipt(false, add.operationId, "alice", "Only admins can add items to this list."))
            assertEquals(0, session.state.value.queued)
            assertEquals("Only admins can add items to this list.", session.state.value.syncError)
        }

    @Test
    fun `no add where the rules do not offer one`() =
        runTest {
            val session = session()
            session.activate(true, context(list()))
            session.addItem("groceries", "milk")
            assertTrue(phone.sent.filterIsInstance<WatchMessage.Add>().isEmpty())
        }

    @Test
    fun `a tick that needs approval shows the clock at once, and a refused one does nothing`() =
        runTest {
            val held = list(items = listOf(item("a").copy(tick = "pending"), item("b").copy(tick = "refused")))
            val session = session()
            session.activate(true, context(held))
            session.toggleItem("groceries", "a", currentlyChecked = false)
            val a =
                session.state.value.lists
                    .single()
                    .items
                    .first { it.id == "a" }
            assertTrue(a.isPending && !a.isChecked && a.pendingMine == true)
            session.toggleItem("groceries", "b", currentlyChecked = false)
            assertEquals(1, phone.toggles().size)
            // A second tap on the waiting one asks for nothing more.
            session.toggleItem("groceries", "a", currentlyChecked = false)
            assertEquals(1, phone.toggles().size)
        }

    @Test
    fun `the style and plans follow the phone's context and are kept for the next launch`() =
        runTest {
            val session = session()
            val v2 = context(list()).copy(version = 2, style = "soft", nowNext = WatchNowNext.encode(emptyList()))
            session.activate(true, v2)
            assertEquals(com.mwbm.clearlist.core.model.AppStyle.SOFT, session.state.value.style)
            val relaunched = session()
            relaunched.load()
            assertEquals(com.mwbm.clearlist.core.model.AppStyle.SOFT, relaunched.state.value.style)
        }

    @Test
    fun `the cooking step comes with the lists, is kept, and goes with the account`() =
        runTest {
            val step =
                CookingGlance("s1", "Boil.", 1, 2, CookingGlance.Status.RUNNING, 60, now.plusSeconds(60), now.plusSeconds(3600), true)
            val sent = context(list()).copy(cooking = step.encode())
            assertEquals(sent.cooking?.size, PhoneListsContext.of(sent.toMap())?.cooking?.size)
            session().activate(available = true, received = sent)
            val again = session()
            phone.reachable = false
            again.activate(available = true, received = null)
            assertEquals(step, again.state.value.cooking)

            again.receive(context(scope = "", grocery = ""))
            assertNull(again.state.value.cooking)
        }
}
