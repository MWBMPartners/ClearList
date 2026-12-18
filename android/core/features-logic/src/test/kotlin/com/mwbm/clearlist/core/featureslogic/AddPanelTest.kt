package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The list screen's add panel (iOS `AddItemPanel`, `ListDetailView.visibleChips` and the chip pool its `.task`
 * builds): the chips and their order, what typing offers, receipt names, the usual amount's words, the More sheet's
 * search, frequently bought together and Bulk Add's rows.
 */
class AddPanelTest {
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")

    private fun item(
        name: String,
        checked: Boolean = false,
    ) = ListItem(name = name, isChecked = checked, createdAt = t0)

    private fun bought(
        name: String,
        times: Int,
    ) = List(times) { PurchaseRecord.create(name, 1.0, "each", t0.minusSeconds(it * 86_400L), listName = "Groceries") }

    private fun learned(
        name: String,
        uses: Int,
        type: ListType = ListType.GROCERY,
    ) = UserCustomItem(name = name, category = AisleCategory.SNACKS, listType = type, useCount = uses)

    @Test
    fun `the chip pool puts learned items, then favourites, then this month's seasonal items, then the bank`() {
        val history = bought("kombucha", 3) + bought("milk", 2) + bought("eggs", 1)
        val pool =
            AddPanel.chipPool(
                ListType.GROCERY,
                items = listOf(item("Eggs"), item("Apples", checked = true)),
                learned = listOf(learned("Oat Biscuits", 2), learned("Seaweed", 1), learned("Tent Pegs", 5, ListType.PACKING)),
                history = history,
                month = 10,
            )
        // Learned twice or more (not once, not another list type's); bought most (none already on the list,
        // collected ones included); October's seasonal items; then the bank, skipping what's on the list.
        assertEquals(
            listOf("Oat Biscuits", "kombucha", "milk", "Pumpkin", "Sweets", "Toffee Apples", "Bananas", "Oranges"),
            pool.take(8).map { it.name },
        )
        assertTrue(pool.filter { it.name in setOf("Pumpkin", "Sweets", "Toffee Apples") }.all { it.isSeasonal })
        assertEquals(AddPanel.CHIP_POOL_SIZE, pool.size)
        assertEquals(AisleCategory.DAIRY, pool.first { it.name == "milk" }.category)
    }

    @Test
    fun `favourites need five check-offs and only grocery lists use them`() {
        val few = AddPanel.chipPool(ListType.GROCERY, emptyList(), emptyList(), bought("kombucha", 4), month = 5)
        assertEquals("Apples", few.first().name)
        val todo = AddPanel.chipPool(ListType.TODO, emptyList(), emptyList(), bought("kombucha", 9), month = 5)
        assertFalse(todo.any { it.name == "kombucha" })
        assertEquals("Vacuum", todo.first().name)
    }

    @Test
    fun `the strip shows eight chips, never one on the list now or retired on this screen`() {
        val pool = (1..12).map { QuickAddChip("", "Chip $it") }
        val shown = AddPanel.visibleChips(pool, listOf(item("chip 2"), item("CHIP 3", checked = true)), used = setOf("chip 5"))
        assertEquals(listOf(1, 4, 6, 7, 8, 9, 10, 11).map { "Chip $it" }, shown.map { it.name })
        assertEquals(AddPanel.VISIBLE_CHIPS, AddPanel.visibleChips(pool, emptyList(), emptySet()).size)
    }

    @Test
    fun `typing offers autocomplete and the remembered emoji at once, and receipt names on grocery lists from three characters`() {
        assertNull(AddPanel.typing("  \t", ListType.GROCERY, emptyMap()))
        val milk = AddPanel.typing(" Mil ", ListType.GROCERY, mapOf("mil" to "🐄"))!!
        assertEquals("Mil", milk.term)
        assertEquals(ItemCatalog.suggestions("Mil").map { it.name }, milk.suggestions.map { it.name })
        assertTrue(milk.suggestions.size in 1..5)
        assertEquals("Milk", milk.suggestions.first().name)
        assertEquals("🐄", milk.liveEmoji)
        assertTrue(milk.wantsReceiptVariants)

        assertFalse(AddPanel.typing("Mi", ListType.GROCERY, emptyMap())!!.wantsReceiptVariants)
        assertFalse(AddPanel.typing("Milk", ListType.TODO, emptyMap())!!.wantsReceiptVariants)
        assertEquals("", AddPanel.typing("Milk", ListType.GROCERY, emptyMap())!!.liveEmoji)
        // Swift's `.whitespaces` keeps line breaks: a pasted second line is still text.
        assertEquals("a\n", AddPanel.typing("a\n", ListType.GENERAL, emptyMap())!!.term)
    }

    /** F3 §1 (iOS `AddItemPanel.textChanged`'s `typedName`): the emoji follows the name, not a typed amount. */
    @Test
    fun `the remembered emoji follows the name without a typed amount, except on a to-do list`() {
        val remembered = mapOf("milk" to "🐄", "2 loads of washing" to "🧺")
        assertEquals("🐄", AddPanel.typing("2 milk", ListType.GROCERY, remembered)!!.liveEmoji)
        assertEquals("🐄", AddPanel.typing("milk x2", ListType.GENERAL, remembered)!!.liveEmoji)
        assertEquals("2 milk", AddPanel.typing("2 milk", ListType.GROCERY, remembered)!!.term)
        assertEquals("🧺", AddPanel.typing("2 loads of washing", ListType.TODO, remembered)!!.liveEmoji)
        assertEquals("", AddPanel.typing("2 milk", ListType.TODO, remembered)!!.liveEmoji)
    }

    @Test
    fun `receipt names contain the text, each once, not what was typed, at most five`() {
        fun line(name: String) = ReceiptItem(name = name, unitPrice = 1.0)
        val lines =
            listOf(
                line(" Lamb Mince 500g "),
                line("lamb mince 500g"),
                line("Lamb"),
                line("300g Lamb Leg Steaks"),
                line("Lamb Chops"),
                line("Lamb Shanks"),
                line("Lamb Kofta"),
                line("Lamb Burgers"),
                line("Beef Mince"),
            )
        assertEquals(
            listOf("Lamb Mince 500g", "300g Lamb Leg Steaks", "Lamb Chops", "Lamb Shanks", "Lamb Kofta"),
            AddPanel.receiptVariants("Lamb", lines),
        )
        assertEquals("lamb", AddPanel.receiptVariantKey(" LAMB "))
        assertTrue(AddPanel.receiptVariants("la", lines).isEmpty())
    }

    @Test
    fun `the usual amount reads as a number and unit, or just the number for each`() {
        assertEquals("2 kg", AddPanel.quantityText(AmountDefault(2.0, "kg"), Locale.UK))
        assertEquals("1.5 pints", AddPanel.quantityText(AmountDefault(1.5, "pints"), Locale.UK))
        assertEquals("1,5 L", AddPanel.quantityText(AmountDefault(1.5, "L"), Locale.GERMANY))
        assertEquals("3", AddPanel.quantityText(AmountDefault(3.0, "each"), Locale.UK))
    }

    @Test
    fun `searching the More sheet keeps matching items and drops empty sections`() {
        val sections = SuggestionBank.allItems(ListType.GROCERY, month = 10)
        assertEquals(sections, AddPanel.filteredSections(sections, "  "))
        val found = AddPanel.filteredSections(sections, " MILK")
        assertEquals(listOf("Dairy & Eggs"), found.map { it.subcategory })
        assertEquals(listOf("Milk", "Oat Milk", "Almond Milk"), found.single().items.map { it.name })
        assertTrue(AddPanel.filteredSections(sections, "xyzzy").isEmpty())
    }

    @Test
    fun `bought together follows the newest add with suggestions, and a chosen one leaves the offer`() {
        fun suggestion(name: String) = BoughtTogether.Suggestion(name, name.lowercase(), "", 2, 1.0)
        val pasta = AddPanel.offerAfterAdding(null, "Pasta", listOf(suggestion("Parmesan"), suggestion("Basil")))!!
        assertEquals("Pasta", pasta.sourceName)
        // An add with nothing bought alongside keeps the offer showing.
        assertEquals(pasta, AddPanel.offerAfterAdding(pasta, "Salt", emptyList()))
        val basil = AddPanel.offerWithout(pasta, suggestion("Parmesan"))!!
        assertEquals(listOf("Basil"), basil.items.map { it.name })
        assertNull(AddPanel.offerWithout(basil, suggestion("Basil")))
        assertNull(AddPanel.offerWithout(null, suggestion("Basil")))
    }

    @Test
    fun `Bulk Add capitalises the first character it shows`() {
        assertEquals("Milk", AddPanel.bulkDisplayName("milk"))
        assertEquals("Éclairs", AddPanel.bulkDisplayName("éclairs"))
        assertEquals("👨‍👩‍👧 snacks", AddPanel.bulkDisplayName("👨‍👩‍👧 snacks"))
        assertEquals("", AddPanel.bulkDisplayName(""))
    }
}
