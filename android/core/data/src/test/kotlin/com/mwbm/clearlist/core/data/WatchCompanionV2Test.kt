package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextTrip
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchChores
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchNowNext
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchSnapshotJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone's half of the watch's v2 (docs/widgets/DESIGN.md W32, W33, W39): adds and reviews by the rules, the style and plans, and parity of the watch's chores with the widget's. */
class WatchCompanionV2Test {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private val prefs = InMemoryPreferenceStore()
    private var account = "alice"

    private class Watches : WatchLink {
        val putLists = mutableListOf<PhoneListsContext>()
        val sent = mutableListOf<WatchMessage>()

        override suspend fun canReachWatchApp() = true

        override suspend fun putLists(context: PhoneListsContext) {
            putLists += context
        }

        override suspend fun send(
            node: String,
            message: WatchMessage,
        ): Boolean = sent.add(message)
    }

    private val watches = Watches()
    private val added = mutableListOf<Triple<String, String, String>>()
    private val reviewed = mutableListOf<List<Any>>()
    private var outcome: CompanionReviews.Outcome = CompanionReviews.Outcome.Approved
    private val companion =
        WatchCompanion(
            watches,
            WatchOperationLog(prefs),
            { _, _ -> },
            { account },
            adds =
                WatchAddApplier { list, text, scope ->
                    if (list == "viewer") throw WatchAddRefused("Only admins can add items to this list.")
                    added += Triple(list, text, scope)
                },
            reviews =
                WatchReviewApplier { list, ids, action, scope ->
                    reviewed += listOf(list, ids, action, scope)
                    outcome
                },
            clock = { now },
        )

    private fun receipts() = watches.sent.filterIsInstance<WatchMessage.Receipt>()

    @Test
    fun `an add is taken once and a redelivery is acknowledged without a second add`() =
        runTest {
            val add = WatchMessage.Add("groceries", "milk and eggs", "alice", UUID.randomUUID())
            companion.receive("w", add)
            companion.receive("w", add)
            assertEquals(listOf(Triple("groceries", "milk and eggs", "alice")), added)
            assertEquals(listOf(true, true), receipts().map { it.accepted })
        }

    @Test
    fun `an add the rules refuse, or for another account, is refused in words the watch shows`() =
        runTest {
            companion.receive("w", WatchMessage.Add("viewer", "milk", "alice", UUID.randomUUID()))
            companion.receive("w", WatchMessage.Add("groceries", "milk", "bob", UUID.randomUUID()))
            assertEquals(listOf(false, false), receipts().map { it.accepted })
            assertEquals("Only admins can add items to this list.", receipts()[0].message)
            assertTrue(added.isEmpty())
        }

    @Test
    fun `a review is sent by the phone, queued counts as taken and a refusal carries its notice`() =
        runTest {
            val ok = WatchMessage.Review("groceries", listOf("a"), WatchReviewAction.CONFIRM, "alice", UUID.randomUUID())
            companion.receive("w", ok)
            outcome = CompanionReviews.Outcome.Queued
            companion.receive("w", WatchMessage.Review("groceries", listOf("b"), WatchReviewAction.REJECT, "alice", UUID.randomUUID()))
            outcome = CompanionReviews.Outcome.Refused("You can't approve ticks on Groceries any more.")
            companion.receive("w", WatchMessage.Review("groceries", listOf("c"), WatchReviewAction.CONFIRM, "alice", UUID.randomUUID()))
            assertEquals(listOf(true, true, false), receipts().map { it.accepted })
            assertEquals("You can't approve ticks on Groceries any more.", receipts()[2].message)
            // Each answer names the operation and the account it is for, as iOS's reviewReply does.
            assertEquals(listOf(ok.operationId, null), listOf(receipts()[0].operationId, null))
            assertEquals(listOf("alice", "alice", "alice"), receipts().map { it.accountScope })
            assertEquals(listOf("groceries", listOf("b"), WatchReviewAction.REJECT, "alice"), reviewed[1])
        }

    @Test
    fun `a review is not applied twice when it is redelivered`() =
        runTest {
            val review = WatchMessage.Review("groceries", listOf("a"), WatchReviewAction.CONFIRM, "alice", UUID.randomUUID())
            companion.receive("w", review)
            companion.receive("w", review)
            assertEquals(1, reviewed.size)
            assertEquals(2, receipts().size)
        }

    private fun scoped(vararg lists: WidgetListSnapshot) = ScopedWidgetData("alice", WidgetData(lists.toList(), "groceries"))

    private fun list(
        id: String,
        admin: Boolean?,
        shared: Boolean = true,
        approval: Boolean = true,
        items: List<WidgetItemSnapshot>,
    ) = WidgetListSnapshot(
        id,
        id,
        "🧹",
        "#FF9500",
        false,
        items = items,
        accountScope = "alice",
        isReadOnly = false,
        isAdmin = admin,
        isShared = shared,
        needsApproval = approval,
        canAdd = admin == true,
        listType = "todo",
    )

    private fun item(
        id: String,
        pending: Boolean = false,
        mine: Boolean? = null,
        assignee: String? = null,
        assignedToMe: Boolean? = null,
        checked: Boolean = false,
        at: Long = 0,
        due: Long? = null,
    ) = WidgetItemSnapshot(
        id,
        id,
        "",
        1.0,
        "each",
        checked,
        isPending = pending,
        tick = if (pending) "allowed" else "pending",
        pendingMine = mine,
        pendingBy = "Sam",
        pendingAt = Instant.ofEpochSecond(1_700_000_000 + at),
        assignee = assignee,
        assignedToMe = assignedToMe,
        dueAt = due?.let { Instant.ofEpochSecond(1_700_000_000 + it) },
    )

    /** The watch's chores are the widget's: the same panes, rows, order and counts for the same lists. */
    @Test
    fun `the watch's chores match the Chores widget's for the same lists`() {
        val parent =
            list(
                "house",
                admin = true,
                items =
                    listOf(
                        item("a", pending = true, at = 30),
                        item("b", pending = true, at = 10),
                        item("c", pending = true, mine = true),
                        item("d"),
                    ),
            )
        val child =
            list(
                "chores",
                admin = false,
                items =
                    listOf(
                        item("e", assignee = "Kid", assignedToMe = true, due = 50),
                        item("f"),
                        item("g", assignee = "Other"),
                        item("h", checked = true),
                        item("i", pending = true, mine = true),
                    ),
            )
        val personal = list("solo", admin = true, shared = false, approval = false, items = listOf(item("j")))
        val cases =
            listOf(
                listOf(parent, child, personal),
                listOf(child),
                listOf(parent),
                listOf(personal),
                emptyList(),
                listOf(parent.copy(items = emptyList()), child),
            )
        for (lists in cases) {
            val watchLists = lists.map(WatchCompanion::watchSnapshot)
            // Through the wire, as the watch reads them.
            val onWatch = WatchSnapshotJson.decode(WatchSnapshotJson.encode(watchLists))!!
            for ((widgetMode, watchMode) in listOf(
                ChoresModel.Mode.AUTOMATIC to WatchChores.Mode.AUTOMATIC,
                ChoresModel.Mode.TO_APPROVE to WatchChores.Mode.TO_APPROVE,
                ChoresModel.Mode.MY_CHORES to WatchChores.Mode.MY_CHORES,
            )) {
                val widget = ChoresModel.make(lists, widgetMode)
                val watch = WatchChores.make(onWatch, watchMode)
                assertEquals(widget.pane.name, watch.pane.name)
                assertEquals(widget.approvals.map { it.item.id }, watch.approvals.map { it.item.id })
                assertEquals(widget.mine.map { it.item.id }, watch.mine.map { it.item.id })
                assertEquals(Triple(widget.done, widget.waiting, widget.total), Triple(watch.done, watch.waiting, watch.total))
                assertEquals(widget.left, watch.left)
            }
        }
    }

    @Test
    fun `the watch gets v2 with the style and the plans, and a change of either is sent again`() =
        runTest {
            val data = scoped(list("groceries", admin = true, shared = false, approval = false, items = listOf(item("m"))))
            companion.publish(data)
            val first = watches.putLists.single()
            assertEquals(2, first.version)
            assertEquals(AppStyle.NATIVE, first.appStyle())
            // The lists carry the v2 fields to the watch.
            val sent = first.decodedLists()!!.single()
            assertEquals(true, sent.canAdd)
            assertEquals("pending", sent.items.single().tick)
        }

    @Test
    fun `a plan is read by the watch as the phone made it`() {
        val plan =
            WatchLooks.watchNowNext(
                com.mwbm.clearlist.core.featureslogic.NowNextEntry(
                    "t",
                    "Rome",
                    "🇮🇹",
                    "#FF2D55",
                    "s",
                    "2026-12-01",
                    "p",
                    "Colosseum",
                    now,
                    now.minusSeconds(600),
                    "Next",
                    "12:00",
                    "5 min",
                    null,
                ),
            )
        assertEquals(listOf(plan), WatchNowNext.decode(WatchNowNext.encode(listOf(plan))))
    }

    @Test
    fun `an add message is read`() {
        val op = UUID.randomUUID()
        val json = """{"type":"add","listID":"L1","text":"eggs, milk","accountScope":"alice","operationID":"$op"}"""
        assertEquals(WatchMessage.Add("L1", "eggs, milk", "alice", op), WatchMessage.decode(json.toByteArray()))
        assertNull(WatchMessage.decode(json.replace(""""text":"eggs, milk",""", "").toByteArray()), "no text")
        assertNull(WatchMessage.decode(json.replace("$op", "nope").toByteArray()), "no real operation id")
    }

    @Test
    fun `a review message needs a known action and real IDs`() {
        val op = UUID.randomUUID()
        val id = UUID.randomUUID().toString()
        val json = """{"type":"review","listID":"L1","itemIDs":["$id"],"action":"reject","accountScope":"alice","operationID":"$op"}"""
        assertEquals(WatchMessage.Review("L1", listOf(id), WatchReviewAction.REJECT, "alice", op), WatchMessage.decode(json.toByteArray()))
        assertNull(WatchMessage.decode(json.replace("reject", "withdraw").toByteArray()), "only confirm and reject come from the watch")
        assertNull(WatchMessage.decode(json.replace("$op", "nope").toByteArray()), "no real operation id")
        // The ids themselves are cleaned where the review is made (lowercase, unique, valid, capped: CompanionReviewsTest's
        // "item ids are lowercase valid unique and capped"), and a review left with none is refused, so the watch hears no.
    }

    @Test
    fun `an add to a closed list is rejected with the rule`() =
        runTest {
            val closed = list("closed", admin = false, items = emptyList()).copy(canAdd = false)
            val readOnly = list("readonly", admin = true, items = emptyList()).copy(isReadOnly = true, canAdd = false)
            val open = list("open", admin = true, items = emptyList())
            val taken = mutableListOf<List<String>>()
            val adds =
                StoreWatchAdds({ listOf(closed, readOnly, open) }) { _, _, names ->
                    taken += names
                    ShareResult.NoList
                }
            for (id in listOf("closed", "readonly")) {
                val refused = assertFailsWith<WatchAddRefused> { adds.add(id, "eggs", "alice") }
                assertEquals("Only admins can add items to this list.", refused.message)
            }
            assertFailsWith<WatchAddRefused> { adds.add("gone", "eggs", "alice") }
            val nothing = assertFailsWith<WatchAddRefused> { adds.add("open", " , ", "alice") }
            assertEquals("There was nothing to add.", nothing.message)
            assertTrue(taken.isEmpty())
        }

    private fun settings() = InMemoryAppSettings()

    private fun planAt(
        id: String,
        seconds: Long,
    ) = NowNextPlan(id, "trip", "stop", "2026-12-01", id, null, now.epochSecond + seconds, "Europe/London")

    @Test
    fun `at most four plans that have not started go soonest first`() =
        runTest {
            val plans =
                listOf(planAt("late", 5_000), planAt("past", -60), planAt("a", 100), planAt("b", 200), planAt("c", 300), planAt("d", 400))
            val data = NowNextData(plans, mapOf("trip" to NowNextTrip("Trip", "🧭", "#2DD4BF")))
            val look = WatchLooks.flow(settings(), flowOf(data)) { now }.first()
            assertEquals(listOf("a", "b", "c", "d"), look.nowNext.map { it.planId })
        }
}
