package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The New List sheet's rules (iOS `NewListSheet`, ViewsNewListSheet.swift) and starting a list from a template
 * (iOS `ListTemplates.startList`), with ports of ShareAndCycleTests' two template tests and the form half of
 * StylesAndKindsUITests `testNewListSuggestsAKindFromItsName`.
 */
class NewListFormTest {
    private val now: Instant = Instant.parse("2026-10-28T09:00:00Z")

    private fun kind(id: String): ListKind = ListKind.all.first { it.id == id }

    private val grocery = NewListForm.start(ListType.GROCERY, defaultAccentHex = "")

    /** iOS ShareAndCycleTests `groceriesWithMilkCollected`: Groceries with 2 L of Milk (collected) and Eggs. */
    private val groceries = ClearList(name = "Groceries", emoji = "🛒", listType = ListType.GROCERY, isTemplate = true)
    private val milk =
        ListItem(
            name = "Milk",
            emoji = "🥛",
            quantity = 2.0,
            unit = "L",
            sortOrder = 0,
            isChecked = true,
            checkedBy = "Sam",
            checkedAt = now,
        )
    private val eggs = ListItem(name = "Eggs", emoji = "🥚", sortOrder = 1)

    @Test
    fun `a list made to save to follows its name, is grocery for shopping and is never a trip`() {
        fun made(
            name: String,
            grocery: Boolean = false,
        ) = NewListForm.forSaving(name, grocery, "").newList(null, emptyList(), now)!!.first

        assertEquals("general", ListKind.matching(made("Pottery").emoji)?.id)
        assertEquals("wedding", ListKind.matching(made("Sam's wedding").emoji)?.id)
        assertEquals("general", ListKind.matching(made("Road trip").emoji)?.id)
        assertEquals(ListType.GROCERY, made("Sam's wedding", grocery = true).listType)
        assertEquals("#FF2D55", NewListForm.forSaving("Pottery", false, "#FF2D55").colorHex)
    }

    @Test
    fun `the sheet opens on the default list type's standard kind, in its colour unless Settings chose one`() {
        assertEquals("🛒", grocery.emoji)
        assertEquals(ListType.GROCERY, grocery.type)
        assertEquals("groceries", grocery.kind?.id)
        assertEquals("cart", grocery.symbol)
        assertEquals("#34C759", grocery.colorHex)
        assertFalse(grocery.colorManuallySet)
        assertFalse(grocery.canCreate)

        val packing = NewListForm.start(ListType.PACKING, defaultAccentHex = "#FF2D55")
        assertEquals("packing", packing.kind?.id)
        assertEquals("#FF2D55", packing.colorHex)
        assertTrue(packing.colorManuallySet)
        assertEquals("gifts", NewListForm.start(ListType.GIFT, "").kind?.id)
        assertEquals("todo", NewListForm.start(ListType.TODO, "").kind?.id)
        assertEquals("general", NewListForm.start(ListType.GENERAL, "").kind?.id)
    }

    @Test
    fun `new list suggests a kind from its name`() {
        // StylesAndKindsUITests testNewListSuggestsAKindFromItsName: a grocery default starts as Groceries…
        val typed = grocery.typing("Sam's wedding")
        // … "wedding" picks Wedding, in its colour …
        assertEquals("wedding", typed.kind?.id)
        assertEquals(ListType.TODO, typed.type)
        assertEquals("#FF2D55", typed.colorHex)
        assertFalse(typed.kindManuallySet)
        // … a picked kind isn't replaced by the name.
        val picked = typed.picking(kind("funeral"))
        assertEquals("funeral", picked.kind?.id)
        assertEquals("#636366", picked.colorHex)
        assertEquals("funeral", picked.typing("Sam's wedding party").kind?.id)
    }

    @Test
    fun `the name keeps the last kind it suggested, and words that suggest nothing change nothing`() {
        val party = grocery.typing("Leo's party")
        assertEquals("party", party.kind?.id)
        assertEquals("party", party.typing("Leo's").kind?.id)
        assertEquals("groceries", grocery.typing("Scarf").kind?.id)
        // "dinner party" beats "party"; then "party" alone moves on.
        assertEquals("dinner", grocery.typing("Friday dinner party").kind?.id)
    }

    @Test
    fun `the colour follows the kind until the person picks one`() {
        val swatch = grocery.pickingColor("#5856D6")
        assertTrue(swatch.colorManuallySet)
        assertEquals("#5856D6", swatch.typing("Camping trip").colorHex)
        assertEquals("camping", swatch.typing("Camping").kind?.id)
        assertEquals("#5856D6", swatch.picking(kind("party")).colorHex)
        // Settings' default accent counts as chosen.
        val accent = NewListForm.start(ListType.GROCERY, "#AF52DE")
        assertEquals("#AF52DE", accent.picking(kind("travel")).colorHex)
        assertEquals("#007AFF", grocery.picking(kind("travel")).colorHex)
    }

    @Test
    fun `a template fills in its name, kind, colour and budget, and tapping it again only deselects it`() {
        val template = groceries.copy(name = "Weekly basics", accentColorHex = "#2DD4BF", budget = 1.005)
        val chosen = grocery.typing("Mine").choosing(template)
        assertEquals(template.key, chosen.template)
        assertEquals("Weekly basics", chosen.name)
        assertEquals("groceries", chosen.kind?.id)
        assertEquals("#2DD4BF", chosen.colorHex)
        // Swift's String(format: "%.2f") rounds the binary value: 1.005 is 1.00499…
        assertEquals("1.00", chosen.budgetText)
        assertTrue(chosen.kindManuallySet)
        assertTrue(chosen.colorManuallySet)
        // The kind no longer follows the name.
        assertEquals("groceries", chosen.typing("Weekly basics for the party").kind?.id)

        val deselected = chosen.choosing(template)
        assertNull(deselected.template)
        assertEquals("Weekly basics", deselected.name)
        assertEquals("1.00", deselected.budgetText)

        assertEquals("", grocery.choosing(template.copy(budget = null)).budgetText)
    }

    @Test
    fun `the budget is what was typed when it reads as an amount above zero`() {
        assertNull(grocery.budget(Locale.UK))
        assertNull(grocery.withBudgetText("abc").budget(Locale.UK))
        assertNull(grocery.withBudgetText("0").budget(Locale.UK))
        assertNull(grocery.withBudgetText("-5").budget(Locale.UK))
        assertNull(grocery.withBudgetText("12abc").budget(Locale.UK))
        assertEquals(80.0, grocery.withBudgetText("80").budget(Locale.UK))
        assertEquals(12.5, grocery.withBudgetText(" 12.50 ").budget(Locale.UK))
        assertEquals(12.5, grocery.withBudgetText("12,50").budget(Locale.GERMANY))
        assertEquals("75.00", grocery.usingSuggestedBudget(75.0).budgetText)
    }

    @Test
    fun `a budget typed before choosing Trip isn't saved, as a trip never shows one`() {
        val typed = grocery.typing("Rome").withBudgetText("80")
        assertEquals(80.0, typed.budget(Locale.UK))
        val trip = typed.picking(kind("trip"))
        assertTrue(trip.makesTrip)
        assertNull(trip.budget(Locale.UK))
        assertNull(trip.newList(null, emptyList(), now, Locale.UK)!!.first.budget)
        // Back to a list kind, the budget typed is the list's again.
        assertEquals(80.0, trip.picking(kind("groceries")).budget(Locale.UK))
        // From a template the Trip kind makes a list, not a trip, so its budget stays.
        val fromTemplate = trip.choosing(groceries).picking(kind("trip")).withBudgetText("80")
        assertFalse(fromTemplate.makesTrip)
        assertEquals(80.0, fromTemplate.budget(Locale.UK))
    }

    @Test
    fun `Create needs a name with more than spaces and line breaks`() {
        assertFalse(grocery.typing("   ").canCreate)
        assertFalse(grocery.typing(" \n\t ").canCreate)
        assertTrue(grocery.typing(" Tea ").canCreate)
        assertEquals("Tea", grocery.typing(" Tea　\n").trimmedName)
        // Swift's set doesn't hold the information separators Java counts as whitespace.
        assertEquals("\u001FTea", grocery.typing("\u001FTea").trimmedName)
        assertNull(grocery.typing("  ").newList(null, emptyList(), now))
    }

    @Test
    fun `Create makes a personal list of the chosen kind, colour and budget`() {
        val (list, items) =
            grocery
                .typing("  Camping weekend ")
                .pickingColor("#FF9500")
                .withBudgetText("40")
                .newList(null, emptyList(), now, Locale.UK)!!
        assertEquals("Camping weekend", list.name)
        assertEquals("🏕️", list.emoji)
        assertEquals(ListType.PACKING, list.listType)
        assertEquals("#FF9500", list.accentColorHex)
        assertEquals(40.0, list.budget)
        assertFalse(list.isTemplate)
        assertEquals(now, list.createdAt)
        assertEquals(now, list.updatedAt)
        assertTrue(items.isEmpty())
    }

    @Test
    fun `Create from a template copies its items, then takes the form's name, kind, colour and budget`() {
        val template = groceries.copy(accentColorHex = "#34C759", budget = 60.0)
        val form =
            grocery
                .choosing(template)
                .typing("Holiday shop")
                .picking(kind("holiday"))
                .pickingColor("#007AFF")
                .withBudgetText("")
        val (list, items) = form.newList(template, listOf(eggs, milk), now, Locale.UK)!!
        assertEquals("Holiday shop", list.name)
        assertEquals("🏖️", list.emoji)
        assertEquals(ListType.PACKING, list.listType)
        assertEquals("#007AFF", list.accentColorHex)
        // An emptied budget field is no budget, though the template had one.
        assertNull(list.budget)
        assertEquals(listOf("Milk", "Eggs"), items.map { it.name })
    }

    @Test
    fun `starting from a template makes a fresh unchecked list`() {
        // ShareAndCycleTests startingFromATemplateMakesAFreshUncheckedList
        val (started, items) = ListTemplates.startList(groceries, listOf(eggs, milk), "  Holiday Shop  ", now)
        assertEquals("Holiday Shop", started.name)
        assertFalse(started.isTemplate)
        assertNotEquals(groceries.id, started.id)
        assertEquals(listOf("Milk", "Eggs"), items.sortedBy { it.sortOrder }.map { it.name })
        assertTrue(items.none { it.isChecked || it.checkedBy != null || it.checkedAt != null })
        assertEquals(2.0, items.first { it.name == "Milk" }.quantity)
        assertTrue(items.none { it.id == milk.id || it.id == eggs.id })
        assertEquals("🛒", started.emoji)
        assertEquals(ListType.GROCERY, started.listType)
    }

    @Test
    fun `a blank name keeps the template name`() {
        // ShareAndCycleTests aBlankNameKeepsTheTemplateName
        assertEquals("Groceries", ListTemplates.startList(groceries, listOf(milk, eggs), "   ", now).first.name)
        assertEquals("Groceries", ListTemplates.startList(groceries, emptyList(), null, now).first.name)
    }

    @Test
    fun `a started list keeps the template's colour, budget and who does what`() {
        val chores = ClearList(name = "Chores", emoji = "🧹", listType = ListType.TODO, accentColorHex = "#2DD4BF", budget = 12.0)
        val bins = ListItem(name = "Bins", assignedTo = "Sam", assignedToUserId = "u1", notes = "Tuesday")
        val (started, items) = ListTemplates.startList(chores, listOf(bins), now = now)
        assertEquals("#2DD4BF", started.accentColorHex)
        assertEquals(12.0, started.budget)
        assertEquals("Sam", items.single().assignedTo)
        assertEquals("u1", items.single().assignedToUserId)
        assertEquals("Tuesday", items.single().notes)
        assertEquals(now, items.single().createdAt)
    }
}
