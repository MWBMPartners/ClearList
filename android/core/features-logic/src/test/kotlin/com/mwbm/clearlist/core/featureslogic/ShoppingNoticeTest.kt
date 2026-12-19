package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ongoing shopping notification's words and numbers, as iOS's Live Activity shows them (ShoppingActivityWidget.swift
 * `shoppingLockScreen`, `compactTrailing`, `expandedBottom`, `receiptScanLockScreen`).
 */
class ShoppingNoticeTest {
    private val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY, emoji = "🛒", accentColorHex = "#34C759")
    private val start = ShoppingLiveStart.solo(groceries, totalItems = 12)

    private fun live(
        name: String,
        emoji: String = "🥭",
        checked: Boolean = false,
    ) = LiveItem(name.uppercase(), groceries.id.toString().uppercase(), name, emoji, checked)

    private fun state(
        checked: Int = 3,
        items: List<LiveItem>? = listOf(live("Mango"), live("Bananas", "🍌"), live("Eggs", "🥚")),
        aisle: String? = "🍎 Produce",
        estimate: Double? = 8.4,
        total: Int? = 12,
    ) = ShoppingLiveState(
        checkedCount = checked,
        currentAisle = aisle,
        estimatedTotal = estimate,
        aisleProgress = 1,
        totalAisles = 5,
        currentAisleItems = items,
        totalItems = total,
    )

    private fun notice(
        state: ShoppingLiveState,
        from: ShoppingLiveStart = start,
    ) = ShoppingNotice.of(from, state, "GBP", Locale.UK)

    @Test
    fun `solo shopping leads with the next item, the count and the aisle`() {
        val shown = notice(state())
        assertEquals("Shopping · Groceries", shown.header)
        assertEquals("Next: Mango", shown.headline)
        assertEquals("3 of 12 items · 🍎 Produce", shown.detail)
        assertEquals("Aisle 1/5 · ~£8.40", shown.extra)
        assertEquals("🥭", shown.emoji)
        assertEquals("#34C759", shown.accentColorHex)
        assertEquals("3/12", shown.chip)
        assertEquals(3 to 12, shown.progress to shown.progressMax)
        assertEquals("Next item: Mango, 3 of 12 collected", shown.accessibilityLabel)
    }

    @Test
    fun `the start carries the list as iOS's attributes do`() {
        assertEquals(
            ShoppingLiveStart(groceries.id.toString().uppercase(), "Groceries", "🛒", 12, "#34C759", ShoppingMode.SOLO),
            start,
        )
        val scan = ShoppingLiveStart.receiptScan("scan-1")
        assertEquals(ShoppingLiveStart("scan-1", "Scanning Receipt", "🧾", 0, "#007AFF", ShoppingMode.RECEIPT_SCAN), scan)
    }

    @Test
    fun `no aisle, no estimate and no aisle count leave their parts out`() {
        val bare = notice(state(aisle = null, estimate = null).copy(aisleProgress = null))
        assertEquals("3 of 12 items", bare.detail)
        assertNull(bare.extra)
        assertEquals("~£8.40", notice(state(aisle = null).copy(totalAisles = null)).extra)
        assertEquals("Aisle 1/5", notice(state(estimate = 0.0)).extra)
    }

    @Test
    fun `everything collected reads all collected and done`() {
        val done = notice(state(checked = 12, items = null, aisle = null))
        assertEquals("All collected", done.headline)
        assertEquals("✅", done.emoji)
        assertEquals("Done", done.chip)
        assertEquals("12 of 12 items", done.detail)
        assertEquals("All 12 items collected", done.accessibilityLabel)
        assertTrue(done.rows.isEmpty())
        // iOS's final state at Done names no aisle: short of everything, the list's name.
        val stopped = notice(ShoppingLiveState(checkedCount = 4, totalItems = 12))
        assertEquals(listOf("Groceries", "🛒", "4/12"), listOf(stopped.headline, stopped.emoji, stopped.chip))
    }

    @Test
    fun `a count of one says item, as iOS's grammar agreement does`() {
        val one = notice(state(checked = 0, items = null, total = 1), from = ShoppingLiveStart.solo(groceries, totalItems = 1))
        assertEquals("0 of 1 item · 🍎 Produce", one.detail)
        val scan = ShoppingLiveStart.receiptScan("scan-1")
        val found = notice(ShoppingLiveState(checkedCount = 0, scanItemsFound = 1, scanStoreName = "Tesco"), from = scan)
        assertEquals("1 item found", found.detail)
        assertEquals("Scanning Receipt, Tesco, 1 item found", found.accessibilityLabel)
    }

    @Test
    fun `up to three rows can be ticked, the next one marked, moving along as rows are ticked`() {
        val first =
            notice(state(items = listOf(live("Apples", "🍎", checked = true), live("Mango"), live("Bananas", "🍌"), live("Kiwi", "🥝"))))
        assertEquals(listOf("✓ 🍎 Apples", "○ 🥭 Mango", "○ 🍌 Bananas"), first.rows.map { it.label })
        assertEquals(listOf(false, true, false), first.rows.map { it.isNext })
        val later =
            notice(
                state(
                    items =
                        listOf(
                            live("Apples", "🍎", checked = true),
                            live("Pears", "🍐", checked = true),
                            live("Plums", "🫐", checked = true),
                            live("Mango"),
                            live("Bananas", "🍌"),
                        ),
                ),
            )
        assertEquals(listOf("✓ 🍐 Pears", "✓ 🫐 Plums", "○ 🥭 Mango"), later.rows.map { it.label })
        assertEquals(listOf(false, false, true), later.rows.map { it.isNext })
        assertEquals(listOf("PEARS", "PLUMS", "MANGO"), later.rows.map { it.item.id })
        // A row without an emoji is its mark and name.
        assertEquals("○ Milk", ShoppingNotice.Row(live("Milk", " "), isNext = true).label)
    }

    @Test
    fun `combined shopping names the session`() {
        val party = ClearList(name = "Party", emoji = "🎉")
        val milk = ListItem(name = "Milk")
        val crisps = ListItem(name = "Crisps")
        val snapshot = ShoppingSnapshot(listOf(groceries, party), mapOf(groceries.id to listOf(milk), party.id to listOf(crisps)))
        val session = CombinedShoppingSession(snapshot.lists, snapshot.items)
        val combined = ShoppingLiveStart.combined(session, snapshot)
        assertEquals(ShoppingMode.COMBINED, combined.mode)
        assertEquals(listOf("2 lists combined", "🛒", "#34C759"), listOf(combined.listName, combined.listEmoji, combined.accentColorHex))
        assertEquals(2, combined.totalItems)
        // Its own id, never one list's.
        assertTrue(runCatching { UUID.fromString(combined.listId) }.isSuccess && combined.listId != groceries.id.toString().uppercase())
        val shown = notice(ShoppingLiveState(checkedCount = 0, totalItems = 2), from = combined)
        assertEquals("Combined Shopping · 2 lists combined", shown.header)
    }

    @Test
    fun `a receipt scan reads detecting until it has a shop, and counts what it found`() {
        val scan = ShoppingLiveStart.receiptScan("scan-1")
        val first = notice(ShoppingLiveState(checkedCount = 0, scanItemsFound = 0), from = scan)
        assertEquals(
            listOf("Scanning Receipt", "Detecting items…", "0 items found", "🧾", "0"),
            listOf(first.header, first.headline, first.detail, first.emoji, first.chip),
        )
        assertTrue(first.indeterminate)
        assertTrue(first.rows.isEmpty())
        val read = notice(ShoppingLiveState(checkedCount = 0, scanItemsFound = 7, scanStoreName = "Tesco"), from = scan)
        assertEquals(listOf("Tesco", "7 items found", "7"), listOf(read.headline, read.detail, read.chip))
        assertEquals("Scanning Receipt, Tesco, 7 items found", read.accessibilityLabel)
        assertNull(notice(ShoppingLiveState(checkedCount = 0), from = scan).detail)
    }

    @Test
    fun `can tick reads as true when an older state has none`() {
        val old = live("Milk")
        assertNull(old.canTick)
        assertTrue(old.isTickable)
        val refused = old.copy(canTick = false)
        assertEquals(false, refused.isTickable)
        assertTrue(old.copy(canTick = true).isTickable)
        // A row this person can't tick is text, a bullet, not an action's circle.
        assertEquals("• 🥭 Milk", ShoppingNotice.Row(refused, isNext = true).label)
        assertEquals("○ 🥭 Milk", ShoppingNotice.Row(old, isNext = true).label)
        // Rows say so through the row interface, and a plain row is tickable.
        val row = SoloRow(ListItem(name = "Milk"), UUID.randomUUID())
        assertTrue(row.liveCanTick)
    }
}
