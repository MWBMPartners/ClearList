package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chores list's cheer (iOS ViewsListDetailView.swift:274-278): who has finished every job, on a to-do list only,
 * and whom to cheer as that changes, over the gallery's Example list made a to-do list (tools/ios_gallery_shareout.patch
 * `chores-done`): "Book the hall" yours, "Order the cake" Sam's, "Send invites" Jo's and done, "Balloons" nobody's.
 */
class ChoresCelebrationTest {
    private val chores = ClearList(name = "Example", listType = ListType.TODO)
    private val household = listOf(HouseholdMember(name = "Sam", colorHex = "#FF6B6B"), HouseholdMember(name = "Jo", colorHex = "#2DD4BF"))
    private val hall = ListItem(name = "Book the hall", sortOrder = 0, assignedTo = "You")
    private val cake = ListItem(name = "Order the cake", sortOrder = 1, assignedTo = "Sam")
    private val invites = ListItem(name = "Send invites", sortOrder = 2, assignedTo = "Jo", isChecked = true)
    private val balloons = ListItem(name = "Balloons", sortOrder = 3)

    private fun content(
        items: List<ListItem>,
        list: ClearList = chores,
    ) = ListDetailContent.of(list, items, household = household)

    private fun ticked(item: ListItem) = item.copy(isChecked = true)

    @Test
    fun `on a to-do list whoever has done every job given to them has finished, and nobody with none`() {
        assertEquals(setOf("n:jo"), ChoresCelebration.finished(content(listOf(hall, cake, invites, balloons))))
        assertEquals(setOf("n:you", "n:jo"), ChoresCelebration.finished(content(listOf(ticked(hall), cake, invites, balloons))))
        // Nobody's items finish nobody, however many are done.
        assertEquals(setOf("n:jo"), ChoresCelebration.finished(content(listOf(hall, cake, invites, ticked(balloons)))))
    }

    @Test
    fun `any other list cheers nobody`() {
        for (type in ListType.entries.filter { it != ListType.TODO }) {
            assertTrue(
                ChoresCelebration.finished(content(listOf(ticked(hall), cake, invites), chores.copy(listType = type))).isEmpty(),
                "$type",
            )
        }
    }

    @Test
    fun `the one cheered is the first person, in the people's order, who has just finished`() {
        val people = content(listOf(hall, cake, invites)).people
        assertEquals(listOf("You", "Sam", "Jo"), people.map { it.name })

        assertEquals("You", ChoresCelebration.justFinished(setOf("n:jo"), setOf("n:jo", "n:you"), people)?.name)
        assertEquals("Sam", ChoresCelebration.justFinished(setOf("n:jo"), setOf("n:jo", "n:sam"), people)?.name)
        // Two at once (Take Turns, a pull): the first of them.
        assertEquals("You", ChoresCelebration.justFinished(emptySet(), setOf("n:sam", "n:you"), people)?.name)
        // Someone unticking, or nothing new: nobody.
        assertNull(ChoresCelebration.justFinished(setOf("n:jo", "n:you"), setOf("n:jo"), people))
        assertNull(ChoresCelebration.justFinished(setOf("n:jo"), setOf("n:jo"), people))
    }
}
