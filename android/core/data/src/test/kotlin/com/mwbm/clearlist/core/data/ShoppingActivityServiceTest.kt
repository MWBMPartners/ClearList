package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shopping notification's life (iOS `ShoppingActivityService`, ServicesShoppingActivityService.swift): a trip's
 * notice from start to Done or close, a receipt scan's beside it, stale ones, and taps with no shopping screen.
 */
class ShoppingActivityServiceTest {
    private val notices = FakeShoppingNotices()
    private var account = "user-a"
    private val activities = ShoppingActivityService(notices) { account }

    private val list = "11111111-1111-4111-8111-111111111111".uppercase()
    private val groceries = ShoppingLiveStart(list, "Groceries", "🛒", 3, "#34C759", ShoppingMode.SOLO)

    private fun item(
        id: String,
        checked: Boolean = false,
        listId: String = list,
    ) = LiveItem(id, listId, id, "🥛", checked)

    private fun state(
        checked: Int,
        vararg items: LiveItem,
    ) = ShoppingLiveState(checkedCount = checked, currentAisle = "🥛 Dairy", currentAisleItems = items.toList(), totalItems = 3)

    @Test
    fun `a trip's notice starts with its state, follows each change and keeps the account`() {
        activities.start(groceries, state(0, item("MILK"), item("EGGS")))
        assertTrue(activities.isShopping)
        assertEquals(ShoppingNotices.Notice(groceries, state(0, item("MILK"), item("EGGS")), "user-a"), notices.shopping)
        activities.update(state(1, item("MILK", checked = true), item("EGGS")))
        assertEquals(1, notices.shopping?.state?.checkedCount)
        assertFalse(notices.shopping!!.ending)
    }

    @Test
    fun `done leaves the last count on show for a few seconds, and nothing updates it after`() {
        activities.start(groceries, state(1, item("MILK", checked = true)))
        activities.end(checkedCount = 2, total = 3)
        val last = assertNotNull(notices.shopping)
        assertTrue(last.ending)
        assertEquals(ShoppingLiveState(checkedCount = 2, totalItems = 3), last.state)
        assertFalse(activities.isShopping)
        activities.update(state(3))
        assertEquals(last, notices.shopping)
        // Done twice ends nothing more.
        activities.end(3, 3)
        assertEquals(last, notices.shopping)
        assertEquals(5_000, ShoppingNotices.LINGER_MILLIS)
    }

    @Test
    fun `closing without done takes every notice away at once, a scan's too`() {
        activities.startReceiptScan()
        activities.start(groceries, state(0))
        activities.endAll()
        assertTrue(notices.onShow.isEmpty())
        assertFalse(activities.isShopping)
        activities.update(state(1))
        assertNull(notices.shopping)
    }

    @Test
    fun `without permission to post nothing starts`() {
        notices.enabled = false
        activities.start(groceries, state(0))
        assertFalse(activities.isShopping)
        activities.startReceiptScan()
        activities.update(state(1))
        assertTrue(notices.history.isEmpty())
    }

    @Test
    fun `a new trip replaces another's notice, and a receipt scan keeps its own`() {
        val scan = activities.startReceiptScan()
        activities.start(groceries, state(0))
        val party = groceries.copy(listId = "PARTY", listName = "Party", mode = ShoppingMode.COMBINED)
        activities.start(party, state(0))
        assertEquals(party, notices.shopping?.start)
        assertEquals(scan, notices.receiptScan?.start?.listId)
    }

    @Test
    fun `a receipt scan's notice belongs to its scan only`() {
        val first = activities.startReceiptScan()
        val scanning = assertNotNull(notices.receiptScan)
        assertEquals(
            listOf("Scanning Receipt", "🧾", first),
            listOf(scanning.start.listName, scanning.start.listEmoji, scanning.start.listId),
        )
        assertEquals(ShoppingLiveState(checkedCount = 0, scanItemsFound = 0), scanning.state)
        val second = activities.startReceiptScan()
        // The first scan finishing late touches nothing of the second's.
        activities.updateReceiptScan(9, "Aldi", first)
        activities.endReceiptScan(first)
        assertEquals(second, notices.receiptScan?.start?.listId)
        assertEquals(0, notices.receiptScan?.state?.scanItemsFound)
        activities.updateReceiptScan(7, "Tesco", second)
        assertEquals(ShoppingLiveState(checkedCount = 0, scanItemsFound = 7, scanStoreName = "Tesco"), notices.receiptScan?.state)
        // A scan never ends a trip's notice.
        activities.start(groceries, state(0))
        activities.endReceiptScan(second)
        assertNull(notices.receiptScan)
        assertNotNull(notices.shopping)
        // Scan progress never lands on the trip's notice either.
        activities.updateReceiptScan(3, null, second)
        assertNull(notices.receiptScan)
        assertEquals(groceries, notices.shopping?.start)
    }

    @Test
    fun `a stale notice an earlier process left goes at the first foreground only`() {
        notices.show(ShoppingNotices.Notice(groceries, state(1), "user-a"))
        activities.endStaleOnce()
        assertNull(notices.shopping)
        activities.start(groceries, state(0))
        activities.endStaleOnce()
        assertNotNull(notices.shopping)
    }

    @Test
    fun `with no trip running here, a tap shows on the notice at once`() {
        // A notice an earlier process left, and the app started just to take its tap.
        notices.show(ShoppingNotices.Notice(groceries, state(1, item("MILK"), item("EGGS", checked = true)), "user-a"))
        activities.reflectTap(list, "MILK", checked = true)
        val shown = assertNotNull(notices.shopping).state
        assertEquals(2, shown.checkedCount)
        assertEquals(listOf(true, true), shown.currentAisleItems?.map { it.isChecked })
        // An item it doesn't show moves the count of a solo trip's own list only.
        activities.reflectTap(list, "BREAD", checked = true)
        assertEquals(3, notices.shopping?.state?.checkedCount)
        activities.reflectTap("OTHER", "BREAD", checked = false)
        assertEquals(3, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `with a trip running here, its screen redraws the notice, not the tap`() {
        activities.start(groceries, state(1, item("MILK")))
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `a combined trip's tap moves only the rows it shows`() {
        val combined = groceries.copy(listId = "SESSION", mode = ShoppingMode.COMBINED)
        notices.show(ShoppingNotices.Notice(combined, state(0, item("MILK")), "user-a"))
        activities.reflectTap(list, "BREAD", checked = true)
        assertEquals(0, notices.shopping?.state?.checkedCount)
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `the last state after done takes no taps`() {
        activities.start(groceries, state(1, item("MILK")))
        activities.end(1, 3)
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }
}
