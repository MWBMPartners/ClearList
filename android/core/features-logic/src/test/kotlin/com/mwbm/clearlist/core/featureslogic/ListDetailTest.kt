package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS ModelLogicTests (counts, totals, budget), Cycle2ListDetailTests
 * (sections), FeatureArchivedListTests (grouping), AppShellOrderingTests,
 * ListAssignmentsTests (filter and progress) and ListViewSafetyTests (reorder,
 * budget ratio).
 */
class ListDetailTest {
    private fun item(
        name: String,
        category: AisleCategory = AisleCategory.OTHER,
        sortOrder: Int = 0,
        checked: Boolean = false,
        price: Double? = null,
    ) = ListItem(name = name, category = category, sortOrder = sortOrder, isChecked = checked, estimatedPrice = price)

    @Test
    fun `progress is zero for an empty list`() {
        val stats = ListStats(emptyList(), null)
        assertEquals(0.0, stats.progress)
        assertEquals(0, stats.totalCount)
        assertEquals(0, stats.uncheckedCount)
        assertEquals(0, stats.checkedCount)
    }

    @Test
    fun `progress and counts reflect checked items`() {
        val stats = ListStats(listOf(item("Milk", checked = true), item("Bread"), item("Eggs"), item("Jam", checked = true)), null)
        assertEquals(4, stats.totalCount)
        assertEquals(2, stats.checkedCount)
        assertEquals(2, stats.uncheckedCount)
        assertEquals(0.5, stats.progress)
    }

    @Test
    fun `estimated total is nil without any prices`() {
        assertNull(ListStats(listOf(item("Milk")), null).estimatedTotal)
    }

    @Test
    fun `estimated total sums only priced items`() {
        assertEquals(7.75, ListStats(listOf(item("Milk", price = 1.50), item("Bread"), item("Steak", price = 6.25)), null).estimatedTotal)
    }

    @Test
    fun `budget usage ratio requires budget and prices`() {
        val items = listOf(item("Milk", price = 5.0))
        assertNull(ListStats(items, null).budgetUsageRatio)
        // A zero budget guards against division by zero.
        assertNull(ListStats(items, 0.0).budgetUsageRatio)
        assertEquals(0.25, ListStats(items, 20.0).budgetUsageRatio)
    }

    @Test
    fun `budget status color thresholds`() {
        fun color(price: Double) = ListStats(listOf(item("Shop", price = price)), 100.0).budgetStatusColor
        assertEquals("#34C759", color(79.0)) // 79% → green
        assertEquals("#FF9500", color(80.0)) // 80% → orange
        assertEquals("#FF9500", color(99.0)) // 99% → still orange
        assertEquals("#FF3B30", color(100.0)) // 100% → red
    }

    @Test
    fun `budget status color is green when ratio unavailable`() {
        assertEquals("#34C759", ListStats(emptyList(), 50.0).budgetStatusColor)
    }

    @Test
    fun `list sections order aisles then sort order`() {
        val items = listOf(item("Third", sortOrder = 2), item("First", sortOrder = 0), item("Second", sortOrder = 1))
        val sections = ListDetail.sections(items, AisleCategory.defaultAisleOrder, ItemSortOrder.CATEGORY)
        assertEquals(listOf("First", "Second", "Third"), sections.flatMap { it.items }.map { it.name })
    }

    @Test
    fun `sections follow preferred aisles then default order`() {
        val items =
            listOf(
                item("Bread", AisleCategory.BAKERY, 2),
                item("Milk", AisleCategory.DAIRY, 1),
                item("Apples", AisleCategory.PRODUCE, 3),
                item("Soap", AisleCategory.CLEANING, 0),
                item("Cake", AisleCategory.BAKERY, 1),
            )
        val learned = listOf(AisleCategory.DAIRY, AisleCategory.BAKERY) // a partial learned route
        val sections = ListDetail.sections(items, learned, ItemSortOrder.CATEGORY)
        assertEquals(
            listOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE, AisleCategory.CLEANING),
            sections.map { it.category },
        )
        assertEquals(listOf("Cake", "Bread"), sections[1].items.map { it.name })
        assertEquals(listOf("Bread", "Cake"), ListDetail.sections(items, learned, ItemSortOrder.NAME)[1].items.map { it.name })
    }

    @Test
    fun `collected and uncollected items share their aisle in list detail order`() {
        val items =
            listOf(
                item("Crisps", AisleCategory.SNACKS),
                item("Apples", AisleCategory.PRODUCE, checked = true),
                item("Pears", AisleCategory.PRODUCE),
            )
        val sections = ListDetail.sections(items, AisleCategory.defaultAisleOrder, ItemSortOrder.CATEGORY)
        assertEquals(
            AisleCategory.defaultAisleOrder.filter { it == AisleCategory.SNACKS || it == AisleCategory.PRODUCE },
            sections.map { it.category },
        )
        assertEquals(listOf("Apples", "Pears"), sections.first { it.category == AisleCategory.PRODUCE }.items.map { it.name })
    }

    @Test
    fun `sorting by date added and duplicate ids`() {
        val early = item("Late name").copy(createdAt = Instant.parse("2026-10-01T09:00:00Z"))
        val late = item("Early name").copy(createdAt = Instant.parse("2026-10-02T09:00:00Z"))
        val sections = ListDetail.sections(listOf(late, early, late), AisleCategory.defaultAisleOrder, ItemSortOrder.ADDED)
        assertEquals(listOf("Late name", "Early name"), sections.single().items.map { it.name })
    }

    @Test
    fun `the collected group lists the most recently checked first`() {
        val first = item("First", checked = true).copy(checkedAt = Instant.parse("2026-10-27T10:00:00Z"))
        val second = item("Second", checked = true).copy(checkedAt = Instant.parse("2026-10-27T11:00:00Z"))
        val undated = item("Undated", checked = true)
        assertEquals(
            listOf("Second", "First", "Undated"),
            ListDetail.collected(listOf(first, undated, second, item("Open"))).map { it.name },
        )
    }

    @Test
    fun `companions see lists and items in home order`() {
        val base = Instant.ofEpochSecond(1_800_000_000)
        val old = ClearList(name = "Old", updatedAt = base)
        val recent = ClearList(name = "Recent", updatedAt = base.plusSeconds(60))
        val pinned = ClearList(name = "Pinned", isPinned = true, updatedAt = base.minusSeconds(60))
        assertEquals(listOf("Pinned", "Recent", "Old"), ListDetail.inHomeOrder(listOf(old, recent, pinned)).map { it.name })
        val items = listOf(item("Third", sortOrder = 2), item("First", sortOrder = 0), item("Second", sortOrder = 1))
        assertEquals(listOf("First", "Second", "Third"), ListDetail.orderedItems(items).map { it.name })
        assertEquals(3, ListDetail.nextSortOrder(items))
        assertEquals(0, ListDetail.nextSortOrder(emptyList()))
    }

    @Test
    fun `filter and progress follow the assignee`() {
        val lily = AssignablePerson("Lily", colorHex = "#FF6B6B")
        val items = listOf(item("A").assigned(lily), item("B", checked = true).assigned(lily), item("C"))
        assertTrue(PersonFilter.Person(lily.id).includes(items[0]))
        assertFalse(PersonFilter.Person(lily.id).includes(items[2]))
        assertTrue(PersonFilter.Nobody.includes(items[2]))
        assertTrue(PersonFilter.Everyone.includes(items[1]))
        assertEquals(1 to 2, ListDetail.progress(lily.id, items))
        assertEquals(0 to 1, ListDetail.progress(null, items))
        // A filter for someone with nothing left falls back to everyone.
        assertEquals(PersonFilter.Everyone, PersonFilter.active(PersonFilter.Person("n:sam"), items))
        assertEquals(PersonFilter.Person(lily.id), PersonFilter.active(PersonFilter.Person(lily.id), items))
    }

    @Test
    fun `reorder uses rendered ids after remote removal and checkoff`() {
        val list = ClearList(name = "Shared")
        val (a, b, c, d) = listOf("A", "B", "C", "D").mapIndexed { index, name -> item(name, sortOrder = index) }
        val rendered = listOf(a, b, c, d).map { it.id }
        // Drag D to the top while A disappears and B is collected elsewhere.
        val newcomer = item("E", sortOrder = 4)
        val now = listOf(b.copy(isChecked = true), c, d, newcomer)
        val changed = ListDetail.reorder(list, now, AisleCategory.OTHER, rendered, setOf(3), 0)
        val result = (now.associateBy { it.id } + changed.associateBy { it.id }).values
        assertEquals(listOf("D", "C", "E"), result.filter { !it.isChecked }.sortedBy { it.sortOrder }.map { it.name })
        assertTrue(result.first { it.name == "B" }.isChecked)
    }

    @Test
    fun `invalid drag offsets and viewer moves do not change order`() {
        val list = ClearList(name = "Shared")
        val milk = item("Milk", sortOrder = 7)
        assertTrue(ListDetail.reorder(list, listOf(milk), AisleCategory.OTHER, listOf(milk.id), setOf(8), 0).isEmpty())
        assertTrue(ListDetail.reorder(list, listOf(milk), AisleCategory.OTHER, listOf(milk.id), setOf(0), -1).isEmpty())
        val viewing = list.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        assertTrue(ListDetail.reorder(viewing, listOf(milk), AisleCategory.OTHER, listOf(milk.id), setOf(0), 0).isEmpty())
    }

    @Test
    fun `extreme budget ratios always produce finite geometry and percentages`() {
        for (ratio in listOf(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NaN, -1e300, 1e300, -0.5, 0.0, 0.4, 1.0)) {
            val displayed = ListDetail.budgetDisplayRatio(ratio)
            assertTrue(displayed.isFinite())
            assertTrue(displayed in 0.0..1.0)
            assertTrue(((1 - displayed) * 100).toInt() in 0..100)
        }
        assertEquals(0.4, ListDetail.budgetDisplayRatio(0.4))
    }

    @Test
    fun `the header line counts what's left and names who it's shared with`() {
        assertEquals("1 item", ListHeaderText.nativeLine(3, 2, null))
        assertEquals("8 items · Shared with Aleesha", ListHeaderText.nativeLine(10, 2, listOf("Aleesha")))
        assertEquals("0 items · Shared with you", ListHeaderText.nativeLine(1, 1, emptyList()))
        assertEquals("Nothing yet", ListHeaderText.tintLine(0, 0, ListType.TODO, null))
        assertEquals("All done · You and Aleesha and Sam", ListHeaderText.tintLine(2, 2, ListType.GROCERY, listOf("Aleesha", "Sam")))
        assertEquals(
            "8 to do · You and Aleesha and 3 others",
            ListHeaderText.tintLine(9, 1, ListType.TODO, listOf("Aleesha", "B", "C", "D")),
        )
        assertEquals("3 left", ListHeaderText.tintLine(3, 0, ListType.GENERAL, null))
        assertEquals("3 to get", ListHeaderText.tintLine(3, 0, ListType.GROCERY, null))
    }
}
