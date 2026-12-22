package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A project's edits, what its summary is worked out from, and that nothing picks one by itself (iOS `ProjectChoiceTests`). */
class ProjectsTest {
    private val now = Instant.parse("2026-12-22T10:00:00Z")
    private val project = ClearList(name = "Party", layout = ProjectLayout.PROJECT, projectType = "dinner_party")

    @Test
    fun `the budget is typed in whole minor units`() {
        assertEquals(12_000, ProjectEdits.budgetMinor("120", "GBP", Locale.UK))
        assertEquals(1_999, ProjectEdits.budgetMinor("19.99", "GBP", Locale.UK))
        assertEquals(1_950, ProjectEdits.budgetMinor("19,5", "EUR", Locale.GERMANY))
        assertEquals(1_500, ProjectEdits.budgetMinor("1500", "JPY", Locale.UK))
        for (bad in listOf("", "0", "-4", "lots", "100000000")) assertNull(ProjectEdits.budgetMinor(bad, "GBP", Locale.UK), bad)
        assertEquals("19.99", ProjectEdits.budgetText(ProjectBudget(1_999, "GBP"), Locale.UK))
        assertEquals("120", ProjectEdits.budgetText(ProjectBudget(12_000, "GBP"), Locale.UK))
        assertEquals("19,5", ProjectEdits.budgetText(ProjectBudget(1_950, "EUR"), Locale.GERMANY))
    }

    @Test
    fun `an owner's project turned into something else can be made one again`() {
        assertFalse(ProjectEdits.canRestore(project, listOf(project)))
        val trip = project.copy(layout = TripLayout.ITINERARY)
        assertTrue(trip.wasProject && ProjectEdits.canRestore(trip, listOf(trip)))
        val stop = ClearList(name = "Stop", parentListId = trip.id)
        assertFalse(ProjectEdits.canRestore(trip, listOf(trip, stop)), "not with stops filed in it")
        val editors = trip.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)
        assertFalse(ProjectEdits.canRestore(editors, listOf(editors)))
        val restored = ProjectEdits.restore(editors.copy(shareRole = ShareRole.OWNER), now)
        assertTrue(restored.isProject && !restored.wasProject)
        assertEquals(ProjectType.DINNER_PARTY, restored.projectKind)
    }

    @Test
    fun `tasks and costs are read from the list`() {
        val mine = ListItem(name = "Cook", assignedTo = "Xav")
        val priced = ListItem(name = "Wine", estimatedPrice = 9.5)
        val costed = ListItem(name = "Cake", costMinor = 2_000, currency = "GBP")
        val me = AssignablePerson("Xav", colorHex = "#000000", isMe = true)
        val tasks = ProjectFacts.tasks(listOf(mine, priced, costed), listOf(me), null)
        assertEquals("me", tasks.first { it.id == mine.id.toString() }.assigneeId, "a household 'me' is me")
        val costs = ProjectFacts.costs(listOf(project to listOf(mine, priced, costed))) { emptyList() }
        assertEquals(2, costs.size)
        assertEquals(2_000, costs.first { it.id == costed.id.toString() }.minor)
        assertNull(costs.first { it.id == priced.id.toString() }.minor, "a price without a currency is unknown")
    }

    @Test
    fun `an item in the project and a linked list is planned once, at its item's price`() {
        val main = ListItem(name = "Wine", costMinor = 900, currency = "GBP")
        val row = ListItem(name = "Wine", sameItemId = main.id)
        val other = ClearList(name = "Drinks")
        val both = ProjectFacts.costs(listOf(project to listOf(row), other to listOf(main))) { emptyList() }
        assertEquals(listOf(900L), both.map { it.minor })
        // The item itself on a list the project doesn't hold: the linked row still brings its price.
        val alone = ProjectFacts.costs(listOf(project to listOf(row)), mapOf(other.key to listOf(main))) { emptyList() }
        assertEquals(listOf(900L), alone.map { it.minor })
        assertEquals(
            mapOf(row.id to null),
            SameItem.linkedAmounts(mapOf(project.key to listOf(row), other.key to listOf(main)), project.key),
        )
    }

    @Test
    fun `nothing picks a project by itself`() {
        val party = project.copy(listType = ListType.GROCERY)
        val other = ClearList(name = "Ideas")
        assertEquals(other.id, RecipeImport.primaryWritableList(listOf(party, other), "")?.id)
        assertNull(RecipeImport.primaryWritableList(listOf(party), party.id.toString()))

        fun snapshot(
            id: String,
            pinned: Boolean,
            isProject: Boolean?,
        ) = WidgetListSnapshot(id, id, "📝", "#000000", pinned, items = emptyList(), isProject = isProject)
        val lists = listOf(snapshot("p", true, true), snapshot("l", false, null))
        assertEquals("l", WidgetListSnapshot.primary(lists, null)?.id)
        assertNull(WidgetListSnapshot.primary(lists.take(1), null))
        assertEquals("p", WidgetListSnapshot.primary(lists, "p")?.id, "one the person set is theirs")

        val shares = listOf(ShareList("p", "P", "a", isProject = true), ShareList("l", "L", "a"))
        assertEquals("l", ShareImport.defaultDestination(shares, ""))
    }

    @Test
    fun `a finished project is never tidied away`() {
        val list = project.copy(isPermanent = true)
        val done = ListItem(name = "Cook", isChecked = true, checkedAt = Instant.EPOCH)
        assertNull(PermanentListCycle.archiveEndedTrip(list, listOf(done), now, "unassigned"))
    }

    @Test
    fun `only dinner party and meal plan suggest tasks`() {
        assertTrue(ProjectType.GENERAL.suggestedTasks.isEmpty() && ProjectType.TRIP.suggestedTasks.isEmpty())
        assertTrue(ProjectType.DINNER_PARTY.suggestedTasks.isNotEmpty() && ProjectType.MEAL_PLAN.suggestedTasks.isNotEmpty())
    }
}
