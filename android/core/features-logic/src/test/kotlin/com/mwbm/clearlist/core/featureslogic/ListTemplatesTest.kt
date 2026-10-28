package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Saving a copy as a template and turning a list into one (iOS `ListTemplates.saveAsTemplate`,
 * `HomeView.markAsTemplate`), with a port of ShareAndCycleTests `savingATemplateKeepsTheOriginal`. Starting a list
 * from a template is in NewListFormTest.
 */
class ListTemplatesTest {
    private val now: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private val earlier: Instant = Instant.parse("2026-10-20T09:00:00Z")

    /** iOS ShareAndCycleTests `groceriesWithMilkCollected`: Groceries with 2 L of Milk (collected) and Eggs. */
    private val groceries =
        ClearList(
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            accentColorHex = "#34C759",
            isPinned = true,
            isPermanent = true,
            completedAt = earlier,
            createdAt = earlier,
            updatedAt = earlier,
        )
    private val milk =
        ListItem(
            name = "Milk",
            emoji = "🥛",
            quantity = 2.0,
            unit = "L",
            sortOrder = 0,
            isChecked = true,
            checkedBy = "Sam",
            checkedAt = earlier,
            assignedTo = "Sam",
        )
    private val eggs = ListItem(name = "Eggs", emoji = "🥚", sortOrder = 1)

    @Test
    fun `saving a template keeps the original`() {
        // ShareAndCycleTests savingATemplateKeepsTheOriginal
        val list = groceries.copy(budget = 60.0)
        val (template, items) = ListTemplates.saveAsTemplate(list, listOf(eggs, milk), now)

        assertTrue(template.isTemplate)
        assertFalse(list.isTemplate)
        assertEquals(2, items.size)
        assertTrue(items.none { it.isChecked || it.checkedBy != null || it.checkedAt != null })
        assertEquals(60.0, template.budget)
        // A new list with the list's look, its items copied in order with new ids.
        assertNotEquals(list.id, template.id)
        assertEquals(listOf("Milk", "Eggs"), items.map { it.name })
        assertTrue(items.none { it.id == milk.id || it.id == eggs.id })
        assertEquals("Groceries", template.name)
        assertEquals("🛒", template.emoji)
        assertEquals(ListType.GROCERY, template.listType)
        assertEquals("#34C759", template.accentColorHex)
        assertEquals(2.0, items.first().quantity)
        assertEquals("Sam", items.first().assignedTo)
        // Not the list's own flags: a template isn't pinned, permanent or done.
        assertFalse(template.isPinned)
        assertFalse(template.isPermanent)
        assertNull(template.completedAt)
        assertEquals(now, template.updatedAt)
    }

    @Test
    fun `moving a list to templates unticks it, unpins and unlocks it, and changes only the ticked items`() {
        val (template, changed) = ListTemplates.movedToTemplates(groceries, listOf(milk, eggs), now)
        assertTrue(template.isTemplate)
        assertEquals(groceries.id, template.id)
        assertFalse(template.isPinned)
        assertFalse(template.isPermanent)
        assertNull(template.completedAt)
        assertEquals("Groceries", template.name)
        assertEquals(listOf(milk.id), changed.map { it.id })
        assertFalse(changed.single().isChecked)
        assertNull(changed.single().checkedBy)
        assertNull(changed.single().checkedAt)
        // Everything else on the item stays.
        assertEquals(milk.copy(isChecked = false, checkedBy = null, checkedAt = null), changed.single())
    }

    @Test
    fun `only the person's own active lists move to templates`() {
        assertTrue(ListTemplates.canMoveToTemplates(groceries))
        val shared = groceries.copy(isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.OWNER)
        assertFalse(ListTemplates.canMoveToTemplates(shared))
        assertFalse(ListTemplates.canMoveToTemplates(shared.copy(shareRole = ShareRole.VIEWER)))
        assertFalse(ListTemplates.canMoveToTemplates(groceries.copy(isTemplate = true)))
        assertFalse(ListTemplates.canMoveToTemplates(groceries.copy(isArchived = true)))
    }
}
