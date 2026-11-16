package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.featureslogic.receiptScan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `ShoppingActivityLifecycleTests` (LiveActivityPresentationTests.swift:111-427, TB9): what starts, what
 * updates and what ends, for the shopping trip's and the receipt scan's notices (iOS `ShoppingActivityService` over a
 * fake `ShoppingActivityCentre`; Android's over [ShoppingNotices], PLAN §6.3). Android keeps one notice of each kind
 * under a fixed notification id, so an activity an earlier process left is the notice of its kind on show now, and
 * iOS's `ends` are the dismissals that took a notice away ([RecordingNotices.ended]). Android has no stale date: its
 * notices stay until ended (an earlier process's go at the first foreground, ShoppingActivityServiceTest). The starts
 * shopping mode makes are ShoppingActivityStartPortTest's (feature:shopping).
 */
class ShoppingActivityLifecyclePortTest {
    /** [FakeShoppingNotices], with every dismissal kept: the kind asked for, and the notice it took away, if any. */
    private class RecordingNotices(
        val shown: FakeShoppingNotices = FakeShoppingNotices(),
    ) : ShoppingNotices by shown {
        val dismissals = mutableListOf<ShoppingNotices.Kind>()
        val ended = mutableListOf<ShoppingNotices.Notice>()

        override fun dismiss(kind: ShoppingNotices.Kind) {
            dismissals += kind
            shown.onShow[kind]?.let { ended += it }
            shown.dismiss(kind)
        }

        /** A notice an earlier process left on show: not this service's, and not in [ended] or [dismissals]. */
        fun leftBehind(notice: ShoppingNotices.Notice) {
            shown.onShow[notice.kind] = notice
        }
    }

    private val notices = RecordingNotices()
    private val activities = ShoppingActivityService(notices) { "scope-1" }

    private val both = ShoppingLiveStart("SESSION", "Both lists", "🧺", 9, "#FF9500", ShoppingMode.COMBINED)

    private fun trip(
        mode: ShoppingMode,
        listId: String = "L",
        state: ShoppingLiveState = ShoppingLiveState(checkedCount = 0),
        ending: Boolean = false,
    ) = ShoppingNotices.Notice(ShoppingLiveStart(listId, "Old", "🛒", 4, "#34C759", mode), state, "scope-1", ending)

    private fun scan(id: String) = ShoppingNotices.Notice(ShoppingLiveStart.receiptScan(id), ShoppingLiveState(checkedCount = 0), "scope-1")

    /** One row, Milk on list L, ticked or not, with 1 of 4 collected (iOS `tapState`). */
    private fun tapState(checked: Boolean = false) =
        ShoppingLiveState(
            checkedCount = 1,
            currentAisle = "🍎 Produce",
            currentAisleItems = listOf(LiveItem("milk", "L", "Milk", "🥛", checked)),
            totalItems = 4,
        )

    // Combined shopping

    @Test
    fun `starting shopping ends earlier shopping activities but not a receipt scan`() {
        val earlier = trip(ShoppingMode.SOLO, listId = "old-solo")
        notices.leftBehind(earlier)
        activities.startReceiptScan()
        val scanning = assertNotNull(notices.shown.receiptScan)

        activities.start(both, ShoppingLiveState(checkedCount = 2))

        assertEquals(listOf(earlier), notices.ended, "the earlier trip's notice went, nothing else")
        assertEquals(scanning, notices.shown.receiptScan)
        assertEquals(both, notices.shown.shopping?.start)
        assertEquals(2, notices.shown.onShow.size)
    }

    @Test
    fun `nothing starts or ends when live activities are switched off`() {
        val earlier = trip(ShoppingMode.SOLO, listId = "old")
        notices.leftBehind(earlier)
        notices.shown.enabled = false

        activities.start(both, ShoppingLiveState(checkedCount = 2))
        activities.startReceiptScan()
        activities.update(ShoppingLiveState(checkedCount = 3))

        assertEquals(mapOf(ShoppingNotices.Kind.SHOPPING to earlier), notices.shown.onShow, "the earlier notice is left alone")
        assertTrue(notices.shown.history.isEmpty() && notices.ended.isEmpty())
        assertFalse(activities.isShopping)
    }

    @Test
    fun `updates before any start do nothing`() {
        activities.update(ShoppingLiveState(checkedCount = 1))
        activities.end(checkedCount = 1, total = 2)
        assertTrue(notices.shown.history.isEmpty())
        assertTrue(notices.dismissals.isEmpty() && notices.shown.onShow.isEmpty())
    }

    // End

    @Test
    fun `end all ends everything there is right now, including a scan`() {
        val leftBehind = trip(ShoppingMode.COMBINED, listId = "left-behind")
        notices.leftBehind(leftBehind)
        activities.startReceiptScan()
        val scanning = assertNotNull(notices.shown.receiptScan)

        activities.endAll()

        assertTrue(notices.shown.onShow.isEmpty())
        assertEquals(setOf(leftBehind, scanning), notices.ended.toSet())
        // Android's dismissal is iOS's `.immediate`: nothing lingers, as Done's notice does.
        assertTrue(notices.ended.none { it.ending })
        // Later starts are not ended by the earlier end all.
        activities.start(both, ShoppingLiveState(checkedCount = 2))
        assertEquals(1, notices.shown.onShow.size)
        assertEquals(both, notices.shown.shopping?.start)
    }

    @Test
    fun `end all with nothing running does nothing`() {
        activities.endAll()
        assertTrue(notices.ended.isEmpty())
        assertTrue(notices.shown.history.isEmpty() && notices.shown.onShow.isEmpty())
        assertFalse(activities.isShopping)
    }

    // Receipt scan

    @Test
    fun `a receipt scan has its own activity and token`() {
        val token = activities.startReceiptScan()
        val started = assertNotNull(notices.shown.receiptScan)
        assertEquals(ShoppingMode.RECEIPT_SCAN, started.start.mode)
        assertEquals(token, started.start.listId)
        assertEquals("Scanning Receipt", started.start.listName)
        assertEquals(0, started.start.totalItems)
        assertEquals(0, started.state.scanItemsFound)
        assertEquals("scope-1", started.accountScope)
        assertNull(notices.shown.shopping)
    }

    @Test
    fun `scan progress never lands on a shopping trip`() {
        activities.start(both, ShoppingLiveState(checkedCount = 2))
        val trip = assertNotNull(notices.shown.shopping)
        val token = activities.startReceiptScan()

        activities.updateReceiptScan(itemsFound = 3, storeName = "Tesco", scanId = token)

        val scanning = assertNotNull(notices.shown.receiptScan)
        assertEquals(ShoppingLiveState(checkedCount = 0, scanItemsFound = 3, scanStoreName = "Tesco"), scanning.state)
        assertEquals(trip, notices.shown.shopping)

        activities.endReceiptScan(scanId = token)
        assertEquals(listOf(scanning), notices.ended)
        assertEquals(mapOf(ShoppingNotices.Kind.SHOPPING to trip), notices.shown.onShow)
    }

    @Test
    fun `an older scan cannot touch a newer scan's activity`() {
        val first = activities.startReceiptScan()
        val second = activities.startReceiptScan()
        val current = assertNotNull(notices.shown.receiptScan)
        assertEquals(second, current.start.listId)
        val shownSoFar = notices.shown.history.size

        activities.updateReceiptScan(itemsFound = 9, storeName = "Old", scanId = first)
        activities.endReceiptScan(scanId = first)

        assertEquals(shownSoFar, notices.shown.history.size, "no update")
        assertEquals(current, notices.shown.receiptScan)
        // Without a token the current scan is addressed.
        activities.updateReceiptScan(itemsFound = 1, storeName = null)
        assertEquals(
            second,
            notices.shown.receiptScan
                ?.start
                ?.listId,
        )
        assertEquals(
            1,
            notices.shown.receiptScan
                ?.state
                ?.scanItemsFound,
        )
    }

    @Test
    fun `starting a scan ends an earlier scan's activity, including one an earlier process left`() {
        val oldScan = scan("GONE")
        val trip = trip(ShoppingMode.SOLO, listId = "trip")
        notices.leftBehind(oldScan)
        notices.leftBehind(trip)

        val token = activities.startReceiptScan()

        assertEquals(listOf(oldScan), notices.ended)
        assertEquals(trip, notices.shown.shopping)
        assertEquals(
            token,
            notices.shown.receiptScan
                ?.start
                ?.listId,
        )
        assertNotEquals("GONE", token)
    }

    @Test
    fun `ending a scan with none running does nothing`() {
        activities.endReceiptScan()
        assertTrue(notices.dismissals.isEmpty() && notices.ended.isEmpty())
        // A scan an earlier process left isn't this one's to end either (iOS: no `receiptScan`, so no end).
        val leftBehind = scan("EARLIER")
        notices.leftBehind(leftBehind)
        activities.endReceiptScan()
        assertTrue(notices.dismissals.isEmpty())
        assertEquals(leftBehind, notices.shown.receiptScan)
    }

    // Reflecting a tap

    @Test
    fun `a tap with no shopping screen is reflected on the tapped activity`() {
        notices.leftBehind(trip(ShoppingMode.SOLO, state = tapState()))
        val scanning = ShoppingNotices.Notice(ShoppingLiveStart.receiptScan("scan"), tapState(), "scope-1")
        notices.leftBehind(scanning)

        activities.reflectTap(listId = "L", itemId = "milk", checked = true)

        val updated = assertNotNull(notices.shown.shopping).state
        assertEquals(true, updated.currentAisleItems?.first()?.isChecked)
        assertEquals(2, updated.checkedCount)
        assertEquals(listOf(ShoppingNotices.Kind.SHOPPING), notices.shown.history.map { it.kind }, "the trip's only")
        assertEquals(scanning, notices.shown.receiptScan)

        // An ended trip's notice (Done's, still lingering) isn't current: it takes no tap.
        val done = trip(ShoppingMode.SOLO, state = tapState(), ending = true)
        notices.leftBehind(done)
        activities.reflectTap(listId = "L", itemId = "milk", checked = true)
        assertEquals(done, notices.shown.shopping)
        assertEquals(1, notices.shown.history.size)
    }

    @Test
    fun `a tap that changes nothing is not pushed`() {
        notices.leftBehind(trip(ShoppingMode.SOLO, state = tapState(checked = true)))
        activities.reflectTap(listId = "L", itemId = "milk", checked = true)
        assertTrue(notices.shown.history.isEmpty())
    }

    @Test
    fun `a running shopping trip refreshes its own activity instead of reflecting taps`() {
        activities.start(both, tapState())
        val started = notices.shown.history.toList()
        activities.reflectTap(listId = "L", itemId = "milk", checked = true)
        assertEquals(started, notices.shown.history, "no update")
        assertEquals(
            1,
            notices.shown.shopping
                ?.state
                ?.checkedCount,
        )
    }
}
