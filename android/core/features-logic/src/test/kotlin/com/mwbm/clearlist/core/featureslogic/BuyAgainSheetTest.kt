package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The Buy Again sheet's rules (iOS `BuyAgainSheet`, ViewsBuyAgainSheet.swift) and where a receipt's Buy Again adds
 * (iOS `ReceiptDetailView.buyAgainTarget(in:)`). iOS has no unit tests of the sheet's state beyond `newItems` (ported
 * in ReceiptsTest); these pin what its view does.
 */
class BuyAgainSheetTest {
    private val t0 = Instant.parse("2026-10-01T09:00:00Z")

    private fun id(n: Int) = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun line(
        n: Int,
        name: String,
        quantity: Int = 1,
        price: Double = 1.0,
        category: AisleCategory = AisleCategory.OTHER,
    ) = ReceiptItem.create(name, unitPrice = price, quantity = quantity, category = category).copy(id = id(100 + n))

    private val tesco =
        Receipt(
            id = id(1),
            storeName = "Tesco",
            receiptDate = Instant.parse("2026-10-28T12:00:00Z"),
            total = 12.80,
            items =
                listOf(
                    line(1, "Semi Skimmed Milk", price = 1.45, category = AisleCategory.DAIRY),
                    line(2, "Sourdough Bread", price = 1.40),
                    line(3, "Free Range Eggs", quantity = 2, price = 1.85),
                    line(4, "Bananas", price = 0.95, category = AisleCategory.PRODUCE),
                    line(5, "Clubcard Price", price = -0.50),
                ),
        )
    private val sainsburys =
        Receipt(
            id = id(2),
            storeName = "Sainsbury's",
            receiptDate = Instant.parse("2026-10-21T12:00:00Z"),
            total = 2.25,
            items = listOf(line(6, "Whole Milk", price = 1.30), line(7, "Penne Pasta", price = 0.95)),
        )

    private fun receipts(n: Int) =
        (0 until n).map { i ->
            Receipt(id = id(50 + i), storeName = "Shop $i", receiptDate = t0.minusSeconds(i * 86_400L), total = 1.0, createdAt = t0)
        }

    private val groceries = listOf("Milk", "Sourdough", "Bananas", "Eggs")

    @Test
    fun `the picker offers the five newest receipts and shows only with more than one`() {
        val form = BuyAgainForm.of(receipts(7), preselectedId = null, listNames = groceries)
        assertEquals(receipts(5), form.receipts)
        assertTrue(form.showsPicker)
        assertFalse(BuyAgainForm.of(receipts(1), null, groceries).showsPicker)
    }

    @Test
    fun `opened on a receipt it offers only that one, without a picker, and nothing once it has gone`() {
        val form = BuyAgainForm.of(listOf(tesco, sainsburys), preselectedId = sainsburys.id, listNames = groceries)
        assertEquals(listOf(sainsburys), form.receipts)
        assertFalse(form.showsPicker)
        assertTrue(BuyAgainForm.of(listOf(tesco), preselectedId = sainsburys.id, listNames = groceries).hasNoReceipts)
    }

    @Test
    fun `as it appears the newest receipt is chosen and every new line ticked`() {
        val form = BuyAgainForm.of(listOf(tesco, sainsburys), null, groceries).appeared()
        assertEquals(tesco.id, form.selectedReceiptId)
        // Bananas are on the list and the Clubcard Price is a saving.
        assertEquals(listOf("Semi Skimmed Milk", "Sourdough Bread", "Free Range Eggs"), form.availableItems.map { it.name })
        assertEquals(setOf("semi skimmed milk", "sourdough bread", "free range eggs"), form.selected)
        assertEquals(3, form.addCount)
        assertTrue(form.isChosen(tesco))
        assertFalse(form.isChosen(sainsburys))
    }

    @Test
    fun `before it appears the newest receipt shows and is drawn chosen`() {
        val form = BuyAgainForm.of(listOf(tesco, sainsburys), null, groceries)
        assertSame(tesco, form.activeReceipt)
        assertTrue(form.isChosen(tesco))
        assertEquals(0, form.addCount)
    }

    @Test
    fun `choosing another receipt ticks all of its lines again, and choosing the same one changes nothing`() {
        val form = BuyAgainForm.of(listOf(tesco, sainsburys), null, groceries).appeared()
        val unticked = form.toggling(form.availableItems.first())
        assertEquals(2, unticked.addCount)
        assertSame(unticked, unticked.choosing(tesco.id))
        val other = unticked.choosing(sainsburys.id)
        assertEquals(listOf("Whole Milk", "Penne Pasta"), other.availableItems.map { it.name })
        assertEquals(setOf("whole milk", "penne pasta"), other.selected)
        assertEquals(setOf("semi skimmed milk", "sourdough bread", "free range eggs"), other.choosing(tesco.id).selected)
    }

    @Test
    fun `a line toggles by its product key`() {
        val form = BuyAgainForm.of(listOf(tesco), null, groceries).appeared()
        val eggs = form.availableItems.single { it.name == "Free Range Eggs" }
        val off = form.toggling(eggs)
        assertFalse(off.isSelected(eggs))
        assertEquals(2, off.addCount)
        assertTrue(off.toggling(eggs).isSelected(eggs))
    }

    @Test
    fun `a receipt whose lines are all on the list shows all on list`() {
        val coop = Receipt(id = id(3), storeName = "Co-op", total = 3.0, items = listOf(line(8, "Milk"), line(9, "Eggs")))
        val form = BuyAgainForm.of(listOf(coop), null, groceries).appeared()
        assertTrue(form.allOnList)
        assertFalse(form.hasNoReceipts)
        assertEquals(0, form.addCount)
        assertTrue(BuyAgainForm.of(emptyList(), null, groceries).appeared().hasNoReceipts)
        assertFalse(BuyAgainForm.of(emptyList(), null, groceries).allOnList)
    }

    @Test
    fun `a chosen receipt that leaves the five newest shows nothing rather than another`() {
        val form = BuyAgainForm.of(listOf(tesco, sainsburys), null, groceries).appeared().choosing(sainsburys.id)
        val after = form.withReceipts(listOf(tesco))
        assertNull(after.activeReceipt)
        assertTrue(after.allOnList)
        // The choice stays; the ticked keys too, as iOS's `@State` keeps them.
        assertEquals(sainsburys.id, after.selectedReceiptId)
        assertEquals(2, after.addCount)
    }

    @Test
    fun `a line added to the list elsewhere leaves the sheet, its tick still counted as iOS counts it`() {
        val form = BuyAgainForm.of(listOf(tesco), null, groceries).appeared()
        val after = form.withListNames(groceries + "Free Range Eggs")
        assertEquals(listOf("Semi Skimmed Milk", "Sourdough Bread"), after.availableItems.map { it.name })
        assertEquals(3, after.addCount)
        assertEquals(listOf("Semi Skimmed Milk", "Sourdough Bread"), after.itemsToAdd(emptyList(), emptyMap(), t0).map { it.name })
    }

    @Test
    fun `added items carry the line's name, the person's own emoji, the clamped quantity of each and the aisle, after the last item`() {
        val form = BuyAgainForm.of(listOf(tesco), null, groceries).appeared()
        val existing = listOf(ListItem(name = "Milk", sortOrder = 3), ListItem(name = "Eggs", sortOrder = 7))
        val remembered = mapOf(EmojiMemory.key("Semi Skimmed Milk") to "🐄")
        val items = form.toggling(form.availableItems[1]).itemsToAdd(existing, remembered, t0)
        assertEquals(listOf("Semi Skimmed Milk", "Free Range Eggs"), items.map { it.name })
        assertEquals(listOf("🐄", ""), items.map { it.emoji })
        assertEquals(listOf(1.0, 2.0), items.map { it.quantity })
        assertEquals(listOf("each", "each"), items.map { it.unit })
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.OTHER), items.map { it.category })
        assertEquals(listOf(8, 9), items.map { it.sortOrder })
        assertEquals(listOf(t0, t0), items.map { it.createdAt })
        assertTrue(items.none { it.isChecked })
    }

    @Test
    fun `an absurd receipt quantity is clamped when added`() {
        val rice = ReceiptItem.create("Rice", quantity = 5_000, unitPrice = 0.001, totalPrice = 5.0).copy(id = id(110))
        val bulk = Receipt(id = id(4), storeName = "Cash & Carry", total = 5.0, items = listOf(rice))
        val items = BuyAgainForm.of(listOf(bulk), null, emptyList()).appeared().itemsToAdd(emptyList(), emptyMap(), t0)
        assertEquals(999.0, items.single().quantity)
        assertEquals(0, items.single().sortOrder)
    }

    @Test
    fun `after adding nothing is ticked and the count is shown`() {
        val form = BuyAgainForm.of(listOf(tesco), null, groceries).appeared().added(3)
        assertEquals(3, form.addedCount)
        assertEquals(0, form.addCount)
        assertTrue(form.itemsToAdd(emptyList(), emptyMap(), t0).isEmpty())
    }

    // Where a receipt's Buy Again adds

    private val scope = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    private fun list(
        n: Int,
        type: ListType,
        minutesAgo: Long,
        archived: Boolean = false,
        template: Boolean = false,
        viewer: Boolean = false,
        otherAccount: Boolean = false,
    ) = ClearList(
        id = id(n),
        name = "List $n",
        listType = type,
        isArchived = archived,
        isTemplate = template,
        isSharedRemotely = viewer || otherAccount,
        sharedAccountScope =
            if (otherAccount) {
                "someone-else"
            } else if (viewer) {
                scope
            } else {
                null
            },
        shareRole =
            if (viewer) {
                ShareRole.VIEWER
            } else if (otherAccount) {
                ShareRole.EDITOR
            } else {
                null
            },
        updatedAt = t0.minusSeconds(minutesAgo * 60),
    )

    @Test
    fun `a receipt's Buy Again adds to the newest editable grocery list`() {
        val older = list(1, ListType.GROCERY, minutesAgo = 60)
        val newer = list(2, ListType.GROCERY, minutesAgo = 5)
        val todo = list(3, ListType.TODO, minutesAgo = 1)
        assertSame(newer, BuyAgainTarget.forReceipt(listOf(older, todo, newer), scope))
    }

    @Test
    fun `else the newest editable list, never a template, an archive, a view-only list or another account's`() {
        val todo = list(1, ListType.TODO, minutesAgo = 30)
        val general = list(2, ListType.GENERAL, minutesAgo = 10)
        val excluded =
            listOf(
                list(3, ListType.GROCERY, minutesAgo = 1, archived = true),
                list(4, ListType.GROCERY, minutesAgo = 1, template = true),
                list(5, ListType.GROCERY, minutesAgo = 1, viewer = true),
                list(6, ListType.GROCERY, minutesAgo = 1, otherAccount = true),
            )
        assertSame(general, BuyAgainTarget.forReceipt(excluded + todo + general, scope))
        assertNull(BuyAgainTarget.forReceipt(excluded, scope))
    }
}
