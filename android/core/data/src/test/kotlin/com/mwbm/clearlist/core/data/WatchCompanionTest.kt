package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.CompanionToggle
import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import com.mwbm.clearlist.core.wear.PhoneLink
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchInboxError
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchOutbox
import com.mwbm.clearlist.core.wear.WatchPayload
import com.mwbm.clearlist.core.wear.WatchSession
import com.mwbm.clearlist.core.wear.WatchSnapshotCache
import com.mwbm.clearlist.core.wear.WatchToggle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The phone's side of the watch link (iOS `WatchConnectivityService`): the lists it sends, and ticks applied once each,
 * through the real companion rule ([CompanionToggle.apply], iOS `ExtensionItemMutation`) over a store of items, as the
 * app applies them through `CompanionToggles`. Ports of Cycle2PipelineTests `redeliveredWatchToggleIsReportedAndNeverQueuedTwice`
 * and `completedIDsOnlyRecordRedeliverableOperationsAndStayBounded`, AppGroupInboxTests
 * `redeliveryAfterAcknowledgementDoesNotRepeatAnOperation`, and the phone's half of ExtensionItemMutationTests
 * `reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload`; then the watch and the phone together, losing answers
 * and the connection, never ticking twice.
 */
class WatchCompanionTest {
    /** Past the lists' settling pause (background work isn't run by `advanceUntilIdle`). */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
    }

    private val groceries = ClearList(id = UUID.fromString("00000000-0000-4000-8000-0000000000a1"), name = "Groceries")
    private val milk = ListItem(id = UUID.fromString("00000000-0000-4000-8000-0000000000b1"), name = "Milk")
    private val now = Instant.parse("2026-10-30T12:00:00Z")

    /** The phone's items, changed by the companion rule as `CompanionToggles` changes Room's. */
    private inner class Items : WatchToggleApplier {
        var list = groceries
        val items = mutableMapOf(milk.id to milk)
        val applied = mutableListOf<ToggleRequest>()

        override suspend fun apply(
            request: ToggleRequest,
            accountScope: String,
        ) {
            val item = items.values.firstOrNull { it.id.toString() == request.itemId } ?: return
            val (updated, _) = CompanionToggle.apply(request, item, list, "Sam", now) ?: return
            items[updated.id] = updated
            applied += request
        }

        fun milk() = items.getValue(milk.id)

        /** A tick or untick made on the phone itself. */
        fun phoneEdit(checked: Boolean) {
            items[milk.id] = milk().copy(isChecked = checked)
        }
    }

    private class Watches : WatchLink {
        var paired = true
        val putLists = mutableListOf<PhoneListsContext>()
        val sent = mutableListOf<Pair<String, WatchMessage>>()
        var delivers = true

        override suspend fun canReachWatchApp() = paired

        override suspend fun putLists(context: PhoneListsContext) {
            putLists += context
        }

        override suspend fun send(
            node: String,
            message: WatchMessage,
        ): Boolean {
            if (!delivers) return false
            sent += node to message
            return true
        }

        fun receipts() = sent.map { it.second }.filterIsInstance<WatchMessage.Receipt>()
    }

    private val prefs = InMemoryPreferenceStore()
    private val items = Items()
    private val watches = Watches()
    private var account = "alice"
    private val companion = WatchCompanion(watches, WatchOperationLog(prefs), items, { account }) { now }

    private fun tick(
        checked: Boolean,
        sequence: Long?,
        id: UUID = UUID.randomUUID(),
        scope: String = "alice",
        source: String? = "watch-a",
    ) = WatchMessage.Toggle(
        WatchToggle(groceries.id.toString(), milk.id.toString(), checked, now, source, sequence),
        scope,
        id,
    )

    /** Cycle2PipelineTests `redeliveredWatchToggleIsReportedAndNeverQueuedTwice`. */
    @Test
    fun `redelivered watch toggle is reported and never queued twice`() =
        runTest {
            val tap = tick(true, 1)
            companion.receive("watch", tap)
            companion.receive("watch", tap)
            assertEquals(1, items.applied.size)
            assertTrue(items.milk().isChecked)
            // Both deliveries are acknowledged: the watch keeps a tick until it hears back.
            assertEquals(listOf(true, true), watches.receipts().map { it.accepted })
            assertEquals(listOf(tap.operationId, tap.operationId), watches.receipts().map { it.operationId })
            assertEquals(listOf("watch", "watch"), watches.sent.map { it.first })
        }

    /** AppGroupInboxTests `redeliveryAfterAcknowledgementDoesNotRepeatAnOperation`: a tick, undone on the phone, then redelivered. */
    @Test
    fun `redelivery after acknowledgement does not repeat an operation`() =
        runTest {
            val tap = tick(true, 1)
            companion.receive("watch", tap)
            items.phoneEdit(checked = false)
            companion.receive("watch", tap)
            assertFalse(items.milk().isChecked)
            assertEquals(1, items.applied.size)
        }

    /** The same, should the operation's record be lost: the watch's sequence still refuses it (the item keeps it). */
    @Test
    fun `a replay the record no longer knows is still refused by its sequence`() =
        runTest {
            val tap = tick(true, 1)
            companion.receive("watch", tap)
            items.phoneEdit(checked = false)
            prefs.remove(WatchOperationLog.key("alice"))
            companion.receive("watch", tap)
            assertFalse(items.milk().isChecked)
            assertEquals(listOf(true, true), watches.receipts().map { it.accepted })
        }

    /** ExtensionItemMutationTests `reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload` (the phone's half). */
    @Test
    fun `reversed watch delivery cannot undo a newer intent`() =
        runTest {
            // Message 2 (untick) arrives before the delayed message 1 (tick).
            companion.receive("watch", tick(false, 2))
            companion.receive("watch", tick(true, 1))
            assertFalse(items.milk().isChecked)
            assertNull(items.milk().checkedAt)
            assertEquals(mapOf("watch-a" to 2L), items.milk().extensionToggleSequences)
            // Each was acknowledged: neither can ever apply again.
            assertEquals(listOf(true, true), watches.receipts().map { it.accepted })
        }

    /** Cycle2PipelineTests `completedIDsOnlyRecordRedeliverableOperationsAndStayBounded` (and the record stays small). */
    @Test
    fun `completed ids only record redeliverable operations and stay bounded`() =
        runTest {
            val log = WatchOperationLog(prefs)
            val ids = (1..1_050).map { UUID(0, it.toLong()) }
            for (id in ids) assertTrue(log.record("alice", id))
            assertEquals(ids.takeLast(WatchOperationLog.LIMIT), log.ids("alice"))
            assertFalse(log.record("alice", ids.last()))
            assertFalse(log.contains("alice", ids.first()))
            assertTrue(log.ids("bob").isEmpty())
            assertEquals(1000, WatchOperationLog.LIMIT)
            // 37 characters an id: the record a tick reads tops out near 37 KB.
            assertTrue(prefs.getString(WatchOperationLog.key("alice"))!!.length <= 37 * WatchOperationLog.LIMIT)
            // Swept with the account's queues.
            assertTrue(WatchOperationLog.key("alice").startsWith("clearlist.coopQueue.alice."))
        }

    @Test
    fun `a tick for another account is refused in iOS's words, and nothing is applied`() =
        runTest {
            account = "bob"
            val tap = tick(true, 1)
            companion.receive("watch", tap)
            val receipt = watches.receipts().single()
            assertFalse(receipt.accepted)
            assertEquals(tap.operationId, receipt.operationId)
            assertEquals("alice", receipt.accountScope)
            assertEquals(WatchInboxError.ACCOUNT_CHANGED.message, receipt.message)
            assertTrue(items.applied.isEmpty())
        }

    @Test
    fun `a view-only copy's tick changes nothing, and is acknowledged so it isn't sent again`() =
        runTest {
            items.list = groceries.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER, sharedAccountScope = "alice")
            companion.receive("watch", tick(true, 1))
            assertFalse(items.milk().isChecked)
            assertTrue(watches.receipts().single().accepted)
        }

    @Test
    fun `a tick that can't be applied is refused, kept by the watch and taken when it comes again`() =
        runTest {
            val failing =
                WatchCompanion(watches, WatchOperationLog(prefs), { _, _ -> throw IllegalStateException("Database is full") }, { account })
            val tap = tick(true, 1)
            failing.receive("watch", tap)
            assertEquals(WatchMessage.Receipt(false, tap.operationId, "alice", "Database is full"), watches.receipts().single())
            companion.receive("watch", tap)
            assertTrue(items.milk().isChecked)
        }

    private fun widget(
        vararg items: Pair<String, Boolean>,
        grocery: String = "g",
    ) = ScopedWidgetData(
        "alice",
        WidgetData(
            listOf(
                WidgetListSnapshot(
                    id = "g",
                    name = "Groceries",
                    emoji = "🛒",
                    accentColorHex = "#34C759",
                    isPinned = true,
                    eventDate = Instant.EPOCH,
                    items = items.map { (name, checked) -> WidgetItemSnapshot(name, name, "", 1.0, "each", checked) },
                    accountScope = "alice",
                    isReadOnly = false,
                ),
            ),
            grocery,
        ),
    )

    @Test
    fun `the lists go when they change, not again unchanged, again when asked for or a watch connects`() =
        runTest {
            companion.publish(widget("Milk" to false))
            val sent = watches.putLists.single()
            assertEquals("alice", sent.accountScope)
            assertEquals("g", sent.groceryListId)
            assertEquals(WatchMessage.seconds(now), sent.timestamp)
            val lists = assertNotNull(sent.decodedLists())
            assertEquals(listOf("Milk"), lists.single().items.map { it.name })
            assertEquals(false, lists.single().isReadOnly)

            companion.publish(widget("Milk" to false))
            assertEquals(1, watches.putLists.size)
            companion.publish(widget("Milk" to true))
            assertEquals(2, watches.putLists.size)

            // The watch asks (iOS `requestSync`): sent again though unchanged.
            companion.follow(flowOf(widget("Milk" to true)), backgroundScope)
            settle()
            companion.receive("watch", WatchMessage.RequestSync)
            assertEquals(3, watches.putLists.size)
            // A watch connecting gets them too.
            companion.watchConnected()
            assertEquals(4, watches.putLists.size)
        }

    @Test
    fun `nothing goes without a watch, and too many lists go trimmed`() =
        runTest {
            watches.paired = false
            companion.publish(widget("Milk" to false))
            assertTrue(watches.putLists.isEmpty())
            watches.paired = true
            val many = (1..600).map { "Item $it ${"x".repeat(150)}" to (it % 3 == 0) }.toTypedArray()
            companion.publish(widget(*many))
            val sent = watches.putLists.single()
            assertTrue(sent.lists!!.size <= WatchPayload.BYTE_LIMIT)
            assertTrue(
                sent
                    .decodedLists()!!
                    .single()
                    .items
                    .none { it.isChecked },
            )
        }

    /**
     * The watch's session and the phone's companion over a link that, like the Data Layer, delivers later: messages
     * wait in [toPhone] and the phone's answers and lists in the phone's sent items until [deliver]; answers can be lost.
     */
    private inner class Link : PhoneLink {
        var connected = true
        lateinit var watch: WatchSession
        val toPhone = mutableListOf<WatchMessage>()

        override suspend fun isReachable() = connected

        override suspend fun send(message: WatchMessage): Boolean {
            if (!connected) return false
            toPhone += message
            return true
        }

        /** The phone handles what reached it; its answers reach the watch unless [answersLost], with its newest lists. */
        suspend fun deliver(answersLost: Boolean = false) {
            toPhone.toList().also { toPhone.clear() }.forEach { companion.receive("watch", it) }
            val answers = watches.sent.map { it.second }.also { watches.sent.clear() }
            if (answersLost) return
            answers.filterIsInstance<WatchMessage.Receipt>().forEach { watch.receive(it) }
            watches.putLists.lastOrNull()?.let { watch.receive(it) }
        }
    }

    private fun phoneLists() =
        ScopedWidgetData(
            "alice",
            WidgetData(
                listOf(
                    WidgetListSnapshot(
                        groceries.id.toString(),
                        "Groceries",
                        "🛒",
                        "#34C759",
                        true,
                        items = listOf(WidgetItemSnapshot(milk.id.toString(), "Milk", "", 1.0, "each", items.milk().isChecked)),
                        accountScope = "alice",
                        isReadOnly = false,
                    ),
                ),
                groceries.id.toString(),
            ),
        )

    @Test
    fun `a replay after reconnecting never double-toggles, and the phone's own edit stands`() =
        runTest {
            val link = Link()
            val outbox = WatchOutbox(InMemoryBlobStore())
            val watch = WatchSession(outbox, WatchSnapshotCache(InMemoryBlobStore(), outbox), link) { now }
            link.watch = watch
            // The phone's lists follow its items, as WidgetLists follows Room.
            val lists = MutableStateFlow(phoneLists())
            companion.follow(lists, backgroundScope)

            fun phoneChanged() {
                lists.value = phoneLists()
                settle()
            }
            settle()
            watch.activate(true, watches.putLists.last())
            link.deliver()
            val milkId = milk.id.toString()
            val listId = groceries.id.toString()

            // The watch ticks Milk; the phone applies it, but its answer is lost with the connection.
            watch.toggleItem(listId, milkId, currentlyChecked = false)
            link.deliver(answersLost = true)
            phoneChanged()
            assertTrue(items.milk().isChecked)
            link.connected = false
            // Meanwhile Milk is unticked on the phone.
            items.phoneEdit(checked = false)
            phoneChanged()

            // Back in reach: the watch replays the tick it never heard back about; the phone acknowledges it again
            // without applying it, so the phone's untick stands, on the watch too, and the watch's queue empties.
            link.connected = true
            watch.reachabilityChanged(true)
            link.deliver()
            assertFalse(items.milk().isChecked)
            assertEquals(1, items.applied.size)
            assertTrue(outbox.toggles("alice").isEmpty())
            assertFalse(
                watch.state.value.lists
                    .single()
                    .items
                    .single()
                    .isChecked,
            )

            // Two quick ticks while out of reach go in order, each once, though they're replayed twice.
            link.connected = false
            watch.toggleItem(listId, milkId, currentlyChecked = false)
            watch.toggleItem(listId, milkId, currentlyChecked = true)
            link.connected = true
            watch.reachabilityChanged(true)
            watch.reachabilityChanged(true)
            link.deliver()
            phoneChanged()
            link.deliver()
            assertFalse(items.milk().isChecked)
            assertEquals(listOf(1L, 2L, 3L), items.applied.map { it.sourceSequence })
            assertTrue(outbox.toggles("alice").isEmpty())
            assertFalse(
                watch.state.value.lists
                    .single()
                    .items
                    .single()
                    .isChecked,
            )
        }
}
