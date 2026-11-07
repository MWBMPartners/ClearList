package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The people filter bar's chips (iOS `PeopleFilterBar`, ViewsListDetailView.swift:2033-2066). */
class PeopleFilterChipTest {
    private val sam = HouseholdMember(name = "Sam", colorHex = "#FF6B6B")
    private val jo = HouseholdMember(name = "Jo", colorHex = "#2DD4BF")
    private val you = AssignablePerson("You", null, ListAssignments.YOU_COLOR, isMe = true)
    private val samPerson = AssignablePerson("Sam", null, "#FF6B6B")
    private val joPerson = AssignablePerson("Jo", null, "#2DD4BF")

    private fun content(
        type: ListType,
        vararg items: ListItem,
        filter: PersonFilter = PersonFilter.Everyone,
    ) = ListDetailContent.of(ClearList(name = "Example", listType = type), items.toList(), filter = filter, household = listOf(sam, jo))

    private val hall = ListItem(name = "Book the hall", sortOrder = 0).assigned(you)
    private val cake = ListItem(name = "Order the cake", sortOrder = 1).assigned(samPerson)
    private val invites = ListItem(name = "Send invites", sortOrder = 2, isChecked = true).assigned(joPerson)
    private val balloons = ListItem(name = "Balloons", sortOrder = 3)

    @Test
    fun `everyone with what's still open, each person with items and how many are done, then what's up for grabs`() {
        val chips = content(ListType.GENERAL, hall, cake, invites, balloons).peopleFilterChips

        assertEquals(
            listOf(
                PeopleFilterChip.Everyone(3),
                PeopleFilterChip.Person(you, AssigneeProgress(0, 1), isLeader = false),
                PeopleFilterChip.Person(samPerson, AssigneeProgress(0, 1), isLeader = false),
                PeopleFilterChip.Person(joPerson, AssigneeProgress(1, 1), isLeader = false),
                PeopleFilterChip.UpForGrabs(1),
            ),
            chips,
        )
        assertEquals(
            listOf(
                PersonFilter.Everyone,
                PersonFilter.Person("n:you"),
                PersonFilter.Person("n:sam"),
                PersonFilter.Person("n:jo"),
                PersonFilter.Nobody,
            ),
            chips.map { it.filter },
        )
    }

    @Test
    fun `people without items get no chip, and nothing up for grabs means no Up for Grabs`() {
        val chips = content(ListType.GENERAL, cake, invites.copy(isChecked = false)).peopleFilterChips

        assertEquals(listOf(PersonFilter.Everyone, PersonFilter.Person("n:sam"), PersonFilter.Person("n:jo")), chips.map { it.filter })
        assertEquals(PeopleFilterChip.Everyone(2), chips.first())
    }

    @Test
    fun `only a chores list crowns whoever has done most`() {
        val second = ListItem(name = "Bunting", sortOrder = 4, isChecked = true).assigned(joPerson)
        val chores = content(ListType.TODO, hall, cake, invites, second).peopleFilterChips
        assertTrue(chores.filterIsInstance<PeopleFilterChip.Person>().single { it.isLeader }.person == joPerson)
        assertTrue(chores.all { it !is PeopleFilterChip.Person || !it.isChores || it.isLeader == (it.person == joPerson) })
        assertTrue(chores.filterIsInstance<PeopleFilterChip.Person>().all { it.isChores })

        val general = content(ListType.GENERAL, hall, cake, invites, second).peopleFilterChips
        assertTrue(general.filterIsInstance<PeopleFilterChip.Person>().none { it.isLeader || it.isChores })
    }
}
