package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.StarterGroceryList.Settlement
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The starter Groceries rules (iOS `StarterGroceryList`) and launch's completion dates (iOS `updateListCompletionDates`). */
class AppLaunchTest {
    private val now = Instant.parse("2026-10-28T09:00:00Z")

    private fun grocery(
        name: String,
        createdAt: Instant,
        id: UUID = UUID.randomUUID(),
    ) = ClearList(id = id, name = name, listType = ListType.GROCERY, createdAt = createdAt, updatedAt = createdAt)

    @Test
    fun `the starter is a pinned personal Groceries list, only for an empty store`() {
        val starter = assertNotNull(StarterGroceryList.seed(listCount = 0, backupScope = "unassigned", now = now))
        assertEquals("Groceries", starter.name)
        assertEquals("🛒", starter.emoji)
        assertEquals(ListType.GROCERY, starter.listType)
        assertEquals("#34C759", starter.accentColorHex)
        assertTrue(starter.isPinned)
        assertFalse(starter.isSharedRemotely || starter.isArchived || starter.isTemplate || starter.isPermanent)
        assertEquals("unassigned", starter.backupAccountScope)
        assertEquals(now, starter.createdAt)
        assertEquals(now, starter.updatedAt)
        assertEquals("user-a", StarterGroceryList.seed(0, "user-a", now)?.backupAccountScope)
        assertNull(StarterGroceryList.seed(listCount = 1, backupScope = "unassigned", now = now))
    }

    @Test
    fun `only an older active personal grocery list replaces an unused starter`() {
        val starter = assertNotNull(StarterGroceryList.seed(0, "unassigned", now))
        val older = now.minusSeconds(86_400)
        assertEquals(Settlement.UNDECIDED, StarterGroceryList.settle(starter.id, listOf(starter), 0))
        val notCounted =
            listOf(
                grocery("Archived", older).copy(isArchived = true),
                grocery("Template", older).copy(isTemplate = true),
                grocery("Shared", older).copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER),
                ClearList(name = "Party", listType = ListType.GIFT, createdAt = older),
                grocery("Newer", now.plusSeconds(60)),
            )
        assertEquals(Settlement.UNDECIDED, StarterGroceryList.settle(starter.id, listOf(starter) + notCounted, 0))
        assertEquals(Settlement.DELETE_STARTER, StarterGroceryList.settle(starter.id, listOf(starter, grocery("Groceries", older)), 0))
    }

    @Test
    fun `two starters made at the same moment keep the one with the smaller upper-case id`() {
        val low = UUID.fromString("0a000000-0000-4000-8000-000000000000")
        val high = UUID.fromString("b0000000-0000-4000-8000-000000000000")
        val lists = listOf(grocery("Groceries", now, low), grocery("Groceries", now, high))
        assertEquals(Settlement.DELETE_STARTER, StarterGroceryList.settle(high, lists, 0))
        assertEquals(Settlement.UNDECIDED, StarterGroceryList.settle(low, lists, 0))
    }

    @Test
    fun `a starter that is gone, in use or edited is settled`() {
        val starter = assertNotNull(StarterGroceryList.seed(0, "unassigned", now))
        val older = grocery("Groceries", now.minusSeconds(3_600))
        assertEquals(Settlement.SETTLED, StarterGroceryList.settle(UUID.randomUUID(), listOf(starter, older), 0))
        assertEquals(Settlement.SETTLED, StarterGroceryList.settle(starter.id, listOf(starter, older), starterItemCount = 1))
        val edited = starter.copy(updatedAt = now.plusSeconds(1))
        assertEquals(Settlement.SETTLED, StarterGroceryList.settle(starter.id, listOf(edited, older), 0))
        // Within a second of being made, it still counts as unused.
        val touched = starter.copy(updatedAt = now.plusMillis(999))
        assertEquals(Settlement.DELETE_STARTER, StarterGroceryList.settle(starter.id, listOf(touched, older), 0))
        assertEquals(Settlement.SETTLED, StarterGroceryList.settle(starter.id, listOf(starter.copy(isArchived = true), older), 0))
    }

    @Test
    fun `a list is marked complete once every item is ticked, and unmarked when one isn't`() {
        val list = ClearList(name = "Party")
        val earlier = now.minusSeconds(600)
        val ticked = listOf(ListItem(name = "Cake", isChecked = true), ListItem(name = "Candles", isChecked = true))
        assertEquals(now, ListCompletion.completedAt(list, ticked, now))
        assertEquals(earlier, ListCompletion.completedAt(list.copy(completedAt = earlier), ticked, now))
        assertNull(ListCompletion.completedAt(list.copy(completedAt = earlier), ticked + ListItem(name = "Balloons"), now))
        assertNull(ListCompletion.completedAt(list.copy(completedAt = earlier), emptyList(), now))
    }

    @Test
    fun `only active editable everyday lists the account can see are tracked`() {
        val list = ClearList(name = "Party")
        assertTrue(ListCompletion.isTracked(list, "guest"))
        assertFalse(ListCompletion.isTracked(list.copy(isArchived = true), "guest"))
        assertFalse(ListCompletion.isTracked(list.copy(isPermanent = true), "guest"))
        assertFalse(ListCompletion.isTracked(list.copy(isTemplate = true), "guest"))
        val shared = list.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
        assertTrue(ListCompletion.isTracked(shared, "user-a"))
        assertFalse(ListCompletion.isTracked(shared, "user-b"))
        assertFalse(ListCompletion.isTracked(shared.copy(shareRole = ShareRole.VIEWER), "user-a"))
    }
}
