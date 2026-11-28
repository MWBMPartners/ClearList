package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The grocery split's wiring (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.2, §1.7): the receipt, the
 * list's items and its members as values, which lines matched, the prefilled draft the editor starts from, and the offer's routing
 * (none, offer, already split) over the shared store's stub server. Each test is named after its iOS twin in
 * GrocerySplitFlowTests.swift.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GrocerySplitFlowTest {
    private val london = ZoneId.of("Europe/London")
    private val sam = "00000000-0000-4000-8000-00000000005a"
    private val jo = "00000000-0000-4000-8000-00000000005b"
    private val me = "00000000-0000-4000-8000-0000000000a1"

    private fun line(
        name: String,
        total: Double,
    ) = GrocerySplit.Receipt.Item(UUID.randomUUID(), name, name.lowercase(), 1, total, total)

    private fun shop(
        items: List<GrocerySplit.Receipt.Item>,
        total: Double,
    ) = GrocerySplit.Receipt(UUID.randomUUID(), "Tesco", Instant.parse("2026-11-12T10:30:00Z"), "GBP", total, null, items)

    private fun candidate(
        name: String,
        order: Int,
        assignedTo: String? = null,
        userId: String? = null,
        addedBy: String? = null,
        checkedAt: Instant? = null,
    ) = GrocerySplit.Candidate(UUID.randomUUID(), name, order, checkedAt != null, checkedAt, assignedTo, userId, addedBy)

    private val members =
        listOf(
            GrocerySplit.Member(me, "Alex"),
            GrocerySplit.Member(sam, "Sam"),
            GrocerySplit.Member(jo, "Jo"),
        )

    private fun prepare(
        receipt: GrocerySplit.Receipt,
        candidates: List<GrocerySplit.Candidate>,
        adders: Map<UUID, String>?,
    ) = GrocerySplitFlow.prepare(receipt, candidates, members, me, adders, "GBP", london)

    private fun groceryList(
        shared: Boolean = true,
        template: Boolean = false,
    ) = ClearList(name = "Groceries", isSharedRemotely = shared, isTemplate = template, sharedAccountScope = "scope")

    // Matched lines and the prefilled draft

    @Test
    fun `the matched count is lines with a matched item`() {
        val receipt = shop(listOf(line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80)), total = 7.80)
        val draft = GrocerySplitFlow.draft(receipt, "GBP", london)
        val candidates = listOf(candidate("Milk", 0), candidate("Rice", 1), candidate("Milk", 2))
        // Two items match Milk, none match Eggs or Bread: one line of three matched (not two matches).
        assertEquals(1, GrocerySplitFlow.matchedLineCount(draft, candidates, receipt.receiptDate, london))
        val more = candidates + candidate("Eggs", 3)
        assertEquals(2, GrocerySplitFlow.matchedLineCount(draft, more, receipt.receiptDate, london))
        assertEquals(0, GrocerySplitFlow.matchedLineCount(draft, emptyList(), receipt.receiptDate, london))
        // An item ticked long before the receipt doesn't match.
        val old = candidate("Bread", 4, checkedAt = receipt.receiptDate.minusSeconds(10 * 86_400))
        assertEquals(2, GrocerySplitFlow.matchedLineCount(draft, more + old, receipt.receiptDate, london))
    }

    @Test
    fun `the draft starts from who each matched item is for`() {
        val receipt = shop(listOf(line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80), line("Rice", 0.99)), total = 8.79)
        val candidates =
            listOf(
                candidate("Milk", 0, assignedTo = "Sam", userId = sam),
                candidate("Eggs", 1, assignedTo = "Pat"),
                candidate("Bread", 2, addedBy = "Jo"),
            )
        val prepared = prepare(receipt, candidates, null)
        val draft = prepared.draft
        assertEquals(receipt.id, draft.receiptId)
        assertEquals(com.mwbm.clearlist.core.featureslogic.BillSource.SCAN, draft.source)
        assertEquals(listOf("Milk", "Eggs", "Bread", "Rice"), draft.lines.map { it.name })
        assertEquals(
            listOf(listOf(BillPerson.Member(sam)), listOf(BillPerson.Guest("Pat")), listOf(BillPerson.Member(jo)), emptyList()),
            draft.lines.map { it.claimants },
        )
        // The people: You, the other members, then the guest the lines name.
        assertEquals(listOf(BillPerson.Me, BillPerson.Member(sam), BillPerson.Member(jo), BillPerson.Guest("Pat")), prepared.people)
        assertEquals(listOf("You", "Sam", "Jo", "Pat"), prepared.people.map { prepared.names[it] })
        assertEquals(3, prepared.matchedLines)
        assertEquals(GrocerySplitPrepared.GroceryNote(matchedLines = 3, totalLines = 4, offline = true), prepared.note)
        // With the server's answer, the adder is who it says; an item it has no row of is mine.
        val online = prepare(receipt, candidates, mapOf(candidates[2].id to jo))
        assertFalse(online.offline)
        assertEquals(listOf(BillPerson.Member(jo)), online.draft.lines[2].claimants)
    }

    @Test
    fun `the adders are asked only for items nobody is assigned and any failure goes offline`() =
        runTest {
            val receipt = shop(listOf(line("Milk", 1.75), line("Eggs", 3.25)), total = 5.00)
            val assigned = candidate("Milk", 0, assignedTo = "Sam", userId = sam)
            val open = candidate("Eggs", 1)
            val asked = mutableListOf<List<UUID>>()
            // Nothing open: the server isn't asked, and the split isn't "offline".
            val quiet =
                GrocerySplitFlow.prepare(receipt, listOf(assigned), members, me, "GBP", london) { ids ->
                    asked += ids
                    emptyMap()
                }
            assertTrue(asked.isEmpty() && !quiet.offline)
            // One open item: asked for that one alone; its adder gets the line.
            val adders =
                GrocerySplitFlow.prepare(receipt, listOf(assigned, open), members, me, "GBP", london) { ids ->
                    asked += ids
                    mapOf(open.id to jo)
                }
            assertEquals(listOf(listOf(open.id)), asked)
            assertFalse(adders.offline)
            assertEquals(listOf(listOf(BillPerson.Member(sam)), listOf(BillPerson.Member(jo))), adders.draft.lines.map { it.claimants })
            // A failure: no adders for the whole split, so the names are used (nobody added Eggs by name here).
            val failed =
                GrocerySplitFlow.prepare(receipt, listOf(assigned, open), members, me, "GBP", london) { _ -> error("down") }
            assertTrue(failed.offline)
            assertEquals(listOf(listOf(BillPerson.Member(sam)), emptyList()), failed.draft.lines.map { it.claimants })
        }

    @Test
    fun `the members are the lists plus the device user under their real name`() {
        fun member(
            id: String,
            name: String?,
        ) = ListShareMember(id, UUID.randomUUID().toString(), id, "editor", name)
        // The engine doesn't hold me: I come in first under my own name, then the others as named ("Member" when unnamed).
        val others = GrocerySplitFlow.members(listOf(member(sam.uppercase(), "Sam"), member(jo, " ")), me.uppercase(), "Alex")
        assertEquals(listOf(GrocerySplit.Member(me, "Alex"), GrocerySplit.Member(sam, "Sam"), GrocerySplit.Member(jo, "Member")), others)
        // It does hold me (once): its name wins and I'm not twice.
        val held = GrocerySplitFlow.members(listOf(member(sam, "Sam"), member(me, "Alexandra")), me, "Someone")
        assertEquals(listOf(GrocerySplit.Member(me, "Alexandra"), GrocerySplit.Member(sam, "Sam")), held)
    }

    @Test
    fun `the list's live items are the candidates`() {
        val milk = ListItem(name = "Milk", sortOrder = 3, assignedTo = "Sam", assignedToUserId = sam, addedBy = "Jo")
        val rice = ListItem(name = "Rice", sortOrder = 1)
        val candidates = GrocerySplitFlow.candidates(listOf(milk, rice)).sortedBy { it.sortOrder }
        assertEquals(listOf("Rice", "Milk"), candidates.map { it.name })
        assertTrue(candidates[1].assignedTo == "Sam" && candidates[1].assignedToUserId == sam && candidates[1].addedBy == "Jo")
        assertTrue(candidates[1].id == milk.id && !candidates[1].isChecked)
    }

    @Test
    fun `the receipt keeps its saved order after a scan and is sorted from details`() {
        fun item(name: String) = ReceiptItem(name = name, normalizedName = name.lowercase(), unitPrice = 1.0)
        val saved = listOf(item("Milk"), item("Bread"), item("Apples"))
        val receipt = Receipt(storeName = "Tesco", total = 7.80, items = saved)
        assertEquals(listOf("Milk", "Bread", "Apples"), GrocerySplitFlow.snapshot(receipt, saved).items.map { it.name })
        assertEquals(listOf("Apples", "Bread", "Milk"), GrocerySplitFlow.sorted(receipt).items.map { it.name })
        assertEquals(receipt.id, GrocerySplitFlow.sorted(receipt).id)
        // A line with no canonical name gets one from its name.
        val bare = Receipt(storeName = "Tesco", total = 1.0, items = listOf(item("Semi Skimmed Milk").copy(normalizedName = "")))
        assertTrue(
            GrocerySplitFlow
                .snapshot(bare)
                .items
                .single()
                .normalizedName
                .isNotEmpty(),
        )
    }

    // The offer's routing

    @Test
    fun `the offer routes to none, offer or already split`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasExtras = true
                device.start()
                val list = groceryList()
                val receipt = shop(listOf(line("Milk", 1.75)), total = 1.75)
                // A shared list you can bill, on an extras server: the offer.
                assertIs<GrocerySplitFlow.Offer.Ask>(GrocerySplitFlow.offer(receipt, list, device.bills, "GBP", london))
                // A personal list, no list, a receipt with nothing to owe: nothing.
                for (
                (target, items) in
                listOf(
                    groceryList(shared = false) to listOf(line("Milk", 1.75)),
                    null to listOf(line("Milk", 1.75)),
                    list to listOf(line("Saving", -0.50)),
                )
                ) {
                    assertIs<GrocerySplitFlow.Offer.None>(GrocerySplitFlow.offer(shop(items, 1.0), target, device.bills, "GBP", london))
                }
                // Once the receipt has a bill on the list, the offer is "already split", with that bill; another receipt isn't.
                val prepared = prepare(receipt, emptyList(), emptyMap())
                val bill = device.bills.create(prepared.draft, list.id, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                val existing =
                    assertIs<GrocerySplitFlow.Offer.AlreadySplit>(GrocerySplitFlow.offer(receipt, list, device.bills, "GBP", london))
                assertEquals(bill.id, existing.bill.id)
                assertIs<GrocerySplitFlow.Offer.Ask>(
                    GrocerySplitFlow.offer(shop(listOf(line("Milk", 1.75)), total = 1.75), list, device.bills, "GBP", london),
                )
                // A split that's there doesn't make an offer where the device's user can't bill (a viewer), nor a "not shared" list one.
                device.role = ShareRole.VIEWER
                assertIs<GrocerySplitFlow.Offer.None>(GrocerySplitFlow.offer(receipt, list, device.bills, "GBP", london))
                device.role = ShareRole.OWNER
                assertIs<GrocerySplitFlow.Offer.None>(
                    GrocerySplitFlow.offer(receipt, list.copy(isSharedRemotely = false), device.bills, "GBP", london),
                )
            } finally {
                device.remove()
            }
        }

    /**
     * iOS GrocerySplitFlowTests.aSplitTheServerRefusedGivesWayToTheOneThere (the iOS review's finding 2): after Save Bill the server can
     * still refuse the split (another phone split the receipt first, `23505`); the split sheet then offers the bill the server kept
     * instead of a claim screen that only says the bill isn't there.
     */
    @Test
    fun `a split the server refused gives way to the one there`() =
        runTest {
            val device = BillDevice(this)
            val phone = BillDevice(this, server = device.server)
            try {
                device.server.hasExtras = true
                device.start()
                val list = groceryList()
                val receipt = shop(listOf(line("Milk", 1.75), line("Bread", 1.40)), total = 3.15)
                val first = GrocerySplitFlow.prepare(receipt, emptyList(), members, device.me, emptyMap(), "GBP", london)
                val kept = device.bills.create(first.draft, list.id, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                assertNull(GrocerySplitFlow.replacement(kept.id, receipt.id, list, device.bills), "Saved, and there")

                // Another phone that hadn't pulled the list splits it too, offline: shown at once.
                phone.start()
                device.server.offline = true
                val again = GrocerySplitFlow.prepare(receipt, emptyList(), members, phone.me, emptyMap(), "GBP", london)
                val refused = phone.bills.create(again.draft, list.id, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
                phone.bills.settle()
                assertNull(GrocerySplitFlow.replacement(refused.id, receipt.id, list, phone.bills), "Still there until the server answers")
                // Online, a pull brings the first split in before this one goes up: both show, and nothing gives way yet.
                device.server.offline = false
                phone.bills.refresh(listOf(list.id))
                assertTrue(phone.bills.billNow(refused.id) != null && phone.bills.billNow(kept.id) != null)
                assertNull(GrocerySplitFlow.replacement(refused.id, receipt.id, list, phone.bills), "Still there until the server answers")
                // Its insert goes up and is refused (23505); its pull shows the split that's there.
                phone.bills.flush()
                phone.bills.settle()
                assertEquals(
                    "This receipt is already split.",
                    phone.bills.lastError.value
                        ?.message,
                )
                assertNull(phone.bills.billNow(refused.id))
                assertEquals(kept.id, GrocerySplitFlow.replacement(refused.id, receipt.id, list, phone.bills)?.id)
                assertNull(GrocerySplitFlow.replacement(kept.id, receipt.id, list, phone.bills), "The kept one is there")
                // Another receipt or another list has nothing to give way to; nor does the list once the kept split is deleted.
                assertNull(GrocerySplitFlow.replacement(refused.id, UUID.randomUUID(), list, phone.bills))
                assertNull(GrocerySplitFlow.replacement(refused.id, receipt.id, groceryList(), phone.bills))
                device.bills.delete(kept.id)
                device.bills.settle()
                phone.bills.refresh(listOf(list.id))
                assertNull(GrocerySplitFlow.replacement(refused.id, receipt.id, list, phone.bills))
            } finally {
                phone.remove()
                device.remove()
            }
        }

    /** A list store with only the account's active lists, all Receipt details reads of it. */
    private fun listStore(active: Flow<List<ClearList>>): ListStore =
        Proxy.newProxyInstance(ListStore::class.java.classLoader, arrayOf(ListStore::class.java)) { _, method, _ ->
            when (method.name) {
                "activeLists" -> active
                "toString" -> "ListStore(active)"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as ListStore

    /**
     * Receipt details asks again which lists can take the split when the account's lists change (one shared or left while the screen is
     * open), not only when the extras answer does: iOS reads them on every body (the M9d Android review).
     */
    @Test
    fun `receipt details asks again when the lists change`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasExtras = true
                device.start()
                val personal = groceryList(shared = false)
                val shared = groceryList()
                val active = MutableStateFlow(listOf(personal))
                val splitting = SharedBillsGrocerySplitting(device.bills, listStore(active), { "scope" }, { "GBP" }, { london })
                val receipt = shop(listOf(line("Milk", 1.75)), total = 1.75)
                val answers = mutableListOf<List<UUID>>()
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    splitting.availability.collect { answers += splitting.eligibleLists(receipt).map { it.id } }
                }
                runCurrent()
                assertEquals(listOf(emptyList<UUID>()), answers)
                // The list is shared now: Split This Receipt appears.
                active.value = listOf(personal, shared)
                runCurrent()
                assertEquals(listOf(shared.id), answers.last())
                // It's left: the button goes.
                active.value = listOf(personal)
                runCurrent()
                assertEquals(emptyList<UUID>(), answers.last())
                assertEquals(3, answers.size)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `receipt details lists the shared lists that can take the split`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasExtras = true
                device.start()
                val first = groceryList()
                val second = groceryList()
                val personal = groceryList(shared = false)
                val template = groceryList(template = true)
                val receipt = shop(listOf(line("Milk", 1.75)), total = 1.75)
                val all = listOf(first, personal, template, second)
                val eligible = GrocerySplitFlow.eligibleLists(all, receipt, device.bills, "scope", "GBP", london)
                assertEquals(listOf(first.id, second.id), eligible.map { it.id })
                // Another account's shared list isn't visible here.
                assertTrue(GrocerySplitFlow.eligibleLists(all, receipt, device.bills, "other", "GBP", london).isEmpty())
                // A viewer can't bill on any list, and a server without the extras has none to offer.
                device.role = ShareRole.VIEWER
                assertTrue(GrocerySplitFlow.eligibleLists(listOf(first, second), receipt, device.bills, "scope", "GBP", london).isEmpty())
                device.role = ShareRole.EDITOR
                val old = BillDevice(this)
                try {
                    old.start()
                    assertTrue(GrocerySplitFlow.eligibleLists(listOf(first, second), receipt, old.bills, "scope", "GBP", london).isEmpty())
                } finally {
                    old.remove()
                }
                assertTrue(
                    GrocerySplitFlow.eligibleLists(listOf(first), shop(emptyList(), 0.0), device.bills, "scope", "GBP", london).isEmpty(),
                )
            } finally {
                device.remove()
            }
        }
}
