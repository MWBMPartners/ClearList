package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Lists screen's search (iOS `HomeListSections`). */
class HomeSearchTest {
    private val groceries = ClearList(name = "Groceries", isPinned = true)
    private val party = ClearList(name = "Party")
    private val diy = ClearList(name = "DIY")
    private val weeklyTemplate = ClearList(name = "Weekly groceries", isTemplate = true)
    private val items =
        mapOf(
            groceries.id to listOf("Milk", "Oat milk").map { ListItem(name = it) },
            party.id to listOf("Balloons", "Milk chocolate", "Milkshake", "Buttermilk", "Cake").map { ListItem(name = it) },
            diy.id to listOf("Screws").map { ListItem(name = it) },
        )

    private fun sections(query: String) =
        HomeListSections.of(listOf(groceries), listOf(party, diy), listOf(weeklyTemplate), query) { items[it.id].orEmpty() }

    @Test
    fun `no query shows everything without item matches`() {
        for (query in listOf("", "  ", "\t")) {
            val all = sections(query)
            assertEquals(listOf(groceries), all.pinned, query)
            assertEquals(listOf(party, diy), all.regular)
            assertEquals(listOf(weeklyTemplate), all.templates)
            assertTrue(all.itemMatches.isEmpty())
            assertTrue(all.hasAnyLists)
        }
        assertFalse(HomeListSections.of(emptyList(), emptyList(), emptyList(), "") { emptyList() }.hasAnyLists)
        assertTrue(HomeListSections.of(emptyList(), emptyList(), listOf(weeklyTemplate), "") { emptyList() }.hasAnyLists)
        assertTrue(HomeListSections.of(listOf(groceries), emptyList(), emptyList(), "") { emptyList() }.hasAnyLists)
    }

    @Test
    fun `names match first, then lists holding matching items`() {
        val grocery = sections(" GROC ")
        assertEquals(listOf(groceries), grocery.pinned)
        assertTrue(grocery.regular.isEmpty())
        assertEquals(listOf(weeklyTemplate), grocery.templates)
        assertTrue(grocery.itemMatches.isEmpty())

        val milk = sections("milk")
        assertTrue(milk.pinned.isEmpty() && milk.regular.isEmpty() && milk.templates.isEmpty())
        // Pinned lists first; a template's items aren't searched.
        assertEquals(listOf(groceries, party), milk.itemMatches.map { it.list })
        assertEquals(listOf("Milk", "Oat milk"), milk.itemMatches[0].items.map { it.name })
        assertNull(milk.itemMatches[0].moreText)
        val partyMatch = milk.itemMatches[1]
        assertEquals(listOf("Milk chocolate", "Milkshake", "Buttermilk"), partyMatch.shownItems.map { it.name })
        assertEquals(null, partyMatch.copy(items = partyMatch.items.take(3)).moreText)
        val fourMilks = partyMatch.copy(items = partyMatch.items + ListItem(name = "Milk"))
        assertEquals("+1", fourMilks.moreText)
        assertEquals(3, fourMilks.shownItems.size)

        // A list whose name matches isn't repeated under items, though its "Oat milk" matches too.
        val o = sections("o")
        assertEquals(listOf(groceries), o.pinned)
        assertEquals(listOf(party), o.itemMatches.map { it.list })
    }

    @Test
    fun `no results replaces the lists while the box isn't empty`() {
        val none = sections("zebra")
        assertTrue(none.isEmpty)
        assertTrue(HomeListSections.showsNoResults("zebra", none))
        assertFalse(HomeListSections.showsNoResults("", none))
        assertFalse(HomeListSections.showsNoResults("milk", sections("milk")))
        assertEquals("No results for \"zebra\"", HomeListSections.noResultsTitle("zebra"))
    }

    @Test
    fun `matching ignores case like iOS but keeps accents`() {
        assertTrue(HomeSearch.matches("Straße", "STRASSE"))
        assertTrue(HomeSearch.matches("STRASSE", "straße"))
        assertTrue(HomeSearch.matches("Ελληνικός καφές", "ΚΑΦΈΣ"))
        // Composed and decomposed accents are the same letter, either way round.
        assertTrue(HomeSearch.matches("Cafe\u0301", "café"))
        assertTrue(HomeSearch.matches("Café", "cafe\u0301"))
        assertFalse(HomeSearch.matches("Café", "cafe"))
        assertFalse(HomeSearch.matches("Cafe\u0301", "cafe"))
        assertTrue(HomeSearch.matches("anything", ""))
    }
}
