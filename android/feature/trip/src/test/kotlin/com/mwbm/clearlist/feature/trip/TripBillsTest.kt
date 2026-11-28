package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The trip screens' bill rules (seams review S1; [TripBills]): ports of iOS `TripBillsTests` (ClearlistTests/TripBillsTests.swift,
 * the S1 suite), under the same names, over lists and bills held in memory.
 */
class TripBillsTest {
    private val root = ClearList(name = "Italy", layout = TripLayout.ITINERARY)
    private val rome = stop("Rome", root, order = 0)
    private val naples = stop("Naples", root, order = 1)
    private val trastevere = stop("Trastevere", rome)
    private val early: Instant = Instant.ofEpochSecond(1_794_480_000)

    private fun stop(
        name: String,
        under: ClearList,
        order: Int = 0,
    ) = ClearList(
        name = name,
        layout = TripLayout.ITINERARY,
        parentListId = under.id,
        rootListId = under.treeRootId,
        sortOrderInParent = order,
    )

    /** A personal bill on [listId]: one line, You and Sam (iOS `personalBill(_:on:in:at:)`). */
    private fun bill(
        merchant: String,
        listId: UUID?,
        at: Instant = early,
        claimed: Boolean = false,
    ): BillSnapshot {
        val line = BillSnapshot.Line(UUID.randomUUID(), "Pasta", 1, totalMinor = 1200, position = 0)
        val me = BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Me, position = 0)
        val sam = BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Guest, "Sam", position = 1)
        return BillSnapshot(
            id = UUID.randomUUID(),
            listId = listId,
            merchant = merchant,
            createdAt = at,
            lines = listOf(line),
            participants = listOf(me, sam),
            claims = if (claimed) listOf(BillMath.Claim(line.id, me.id, BillMath.PARTS_PER_UNIT)) else emptyList(),
        )
    }

    /** Each list's bills, newest first, as a store gives them. */
    private fun byList(bills: List<BillSnapshot>): (UUID) -> List<BillSnapshot> =
        { id -> bills.filter { it.listId == id }.sortedByDescending { it.createdAt } }

    @Test
    fun `a trip screen's bills cover its node and everything below it`() {
        val lists = listOf(root, trastevere, naples, rome)
        // The trip's root covers the whole trip, a stop its own sub-stops, a leaf only itself.
        assertEquals(listOf(root.id, rome.id, naples.id, trastevere.id), TripBills.scope(root, lists).map { it.id })
        assertEquals(listOf(rome.id, trastevere.id), TripBills.scope(rome, lists).map { it.id })
        assertEquals(listOf(naples.id), TripBills.scope(naples, lists).map { it.id })
    }

    @Test
    fun `scan bill shows to whoever edits the trip`() {
        val mine = TripAccess(isShared = false, role = null)
        assertTrue("A personal trip always can", TripBills.showsScan(root, mine, readOnly = false, sharedCanCreate = false))
        assertFalse("Not the Archive's read-only trip", TripBills.showsScan(root, mine, readOnly = true, sharedCanCreate = true))
        val shared = root.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)
        val editor = TripAccess(isShared = true, role = "editor")
        assertTrue(TripBills.showsScan(shared, editor, readOnly = false, sharedCanCreate = true))
        assertFalse("Not until the server has bills", TripBills.showsScan(shared, editor, readOnly = false, sharedCanCreate = false))
        val viewer = shared.copy(shareRole = ShareRole.VIEWER)
        assertFalse(
            "Viewers claim; they don't start bills",
            TripBills.showsScan(viewer, TripAccess(isShared = true, role = "viewer"), readOnly = false, sharedCanCreate = true),
        )
        assertFalse("Not on a template", TripBills.showsScan(root.copy(isTemplate = true), mine, readOnly = false, sharedCanCreate = true))
    }

    @Test
    fun `bills counts the node's bills and lists them stop by stop`() {
        val lists = listOf(root, rome, naples, trastevere)
        val trattoria = bill("Trattoria", rome.id)
        val bills =
            listOf(
                trattoria,
                bill("Pizzeria", naples.id),
                bill("Gelato", root.id),
                bill("Elsewhere", UUID.randomUUID()),
                bill("From Receipts", null),
            )
        val held = byList(bills)

        fun count(node: ClearList) = TripBills.count(TripBills.scope(node, lists), held)
        assertEquals(listOf(3, 1, 1, 0), listOf(root, rome, naples, trastevere).map(::count))

        // The trip's bills list: a section per list that has bills, in the trip's order (Trastevere has none).
        val sections = TripBills.sections(TripBills.scope(root, lists), held)
        assertEquals(listOf(root.id, rome.id, naples.id), sections.map { it.list.id })
        assertEquals(listOf(listOf("Gelato"), listOf("Trattoria"), listOf("Pizzeria")), sections.map { s -> s.bills.map { it.merchant } })

        // A shared trip counts the server's bills, whichever store holds them.
        assertEquals(1, TripBills.count(listOf(rome, trastevere)) { if (it == trastevere.id) listOf(trattoria) else emptyList() })
    }

    @Test
    fun `the pick banner offers the newest bill across the node's lists`() {
        val lists = listOf(root, rome, naples)
        val trattoria = bill("Trattoria", rome.id, early)
        val pizzeria = bill("Pizzeria", naples.id, early.plusSeconds(60))

        fun pick(
            node: ClearList,
            bills: List<BillSnapshot> = listOf(trattoria, pizzeria),
            dismissed: Set<UUID> = emptySet(),
        ) = TripBills.billToPick(TripBills.scope(node, lists), byList(bills), null, dismissed)?.id
        assertEquals("The trip's screen offers the newest of the whole trip", pizzeria.id, pick(root))
        assertEquals("A stop's offers its own", listOf(trattoria.id, pizzeria.id), listOf(pick(rome), pick(naples)))
        assertEquals(trattoria.id, pick(root, dismissed = setOf(pizzeria.id)))
        // Once I've picked something of it, a bill isn't offered.
        val picked = listOf(trattoria, bill("Pizzeria", naples.id, early.plusSeconds(60), claimed = true))
        assertEquals(trattoria.id, pick(root, picked))
        assertNull(pick(naples, picked))
    }

    @Test
    fun `a bill alert opens on the screen of the list it is on`() {
        val lists = listOf(root, rome, naples, trastevere)
        assertEquals(TripBills.AlertRoute.Open, TripBills.alertRoute(rome.id, rome, lists))
        assertEquals(TripBills.AlertRoute.Open, TripBills.alertRoute(root.id, root, lists))
        assertEquals(
            "The trip's screen goes to the sub-stop, which opens it",
            TripBills.AlertRoute.Push(trastevere.id),
            TripBills.alertRoute(trastevere.id, root, lists),
        )
        assertEquals(TripBills.AlertRoute.Push(root.id), TripBills.alertRoute(root.id, naples, lists))
        assertEquals("Another list's bill", TripBills.AlertRoute.Ignore, TripBills.alertRoute(UUID.randomUUID(), root, lists))
        assertEquals(TripBills.AlertRoute.Ignore, TripBills.alertRoute(null, root, lists))
    }

    @Test
    fun `make this a trip keeps the list's bills`() {
        val list = ClearList(name = "Dinner club")
        val dishoom = bill("Dishoom", list.id)
        val trip = TripTreeEdits.makeTrip(list, early, ZoneOffset.UTC)
        assertTrue("It now opens as a trip", trip?.isTripNode == true)
        val scope = TripBills.scope(trip!!, listOf(trip))
        assertEquals("The trip's More menu shows Bills (1)", 1, TripBills.count(scope, byList(listOf(dishoom))))
        assertEquals(listOf(listOf("Dishoom")), TripBills.sections(scope, byList(listOf(dishoom))).map { s -> s.bills.map { it.merchant } })
    }
}
