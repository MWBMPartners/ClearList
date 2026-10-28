package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Ports of iOS ListAssignmentsTests (people, adding someone, Share Out, Take Turns, "yours"), plus the crown and roster. */
class ListAssignmentsTest {
    private fun person(
        name: String,
        userId: String? = null,
        isMe: Boolean = false,
    ) = AssignablePerson(name, userId, "#2DD4BF", isMe)

    private fun member(
        userId: String,
        name: String?,
        role: String = "editor",
    ) = ListMember(userId, role, name)

    private fun party(shared: Boolean = false) = ClearList(name = "Party", listType = ListType.GROCERY, isSharedRemotely = shared)

    private fun items(vararg specs: Pair<String, AisleCategory>) =
        specs.mapIndexed { index, (name, category) -> ListItem(name = name, category = category, sortOrder = index) }

    @Test
    fun `shared list offers me then owner then members then household names`() {
        val household =
            listOf(HouseholdMember(name = "You", isCurrentUser = true), HouseholdMember(name = "Lily"), HouseholdMember(name = "sam"))
        val members = listOf(member("B-ID", "Sam"), member("A-ID", "Olive", role = "owner"), member("ME-ID", "Xavier"))
        val people =
            ListAssignments.people(
                party(shared = true),
                items("Cake" to AisleCategory.BAKERY),
                members,
                household,
                myUserId = "me-id",
                myName = "Xavier",
            )
        assertEquals(listOf("Xavier", "Olive", "Sam", "Lily"), people.map { it.name })
        assertEquals(listOf(true, false, false, false), people.map { it.isMe })
        assertEquals("You", people[0].displayName)
        assertEquals(listOf("me-id", "a-id", "b-id", null), people.map { it.userId })
        // Colours for members are the same on every device.
        assertEquals(ListAssignments.colorHex("u:a-id"), people[1].colorHex)
    }

    @Test
    fun `members not loaded yet still include me and anyone an item names`() {
        val listItems = items("Cake" to AisleCategory.BAKERY, "Crisps" to AisleCategory.SNACKS)
        val named = listOf(listItems[0].assigned(person("Dana", userId = "D-ID")), listItems[1])
        val people = ListAssignments.people(party(shared = true), named, emptyList(), emptyList(), myUserId = "ME", myName = null)
        assertEquals(listOf("Me", "Dana"), people.map { it.name })
        assertEquals("me", people.first().userId)
    }

    @Test
    fun `personal list offers the household with you first`() {
        val chores = ClearList(name = "Chores", listType = ListType.TODO)
        val household = listOf(HouseholdMember(name = "Lily", colorHex = "#FF6B6B"), HouseholdMember(name = "Mum", isCurrentUser = true))
        val hoover = items("Hoover" to AisleCategory.OTHER)
        val people = ListAssignments.people(chores, hoover, listOf(member("x", "Stranger")), household, myUserId = "x", myName = "Stranger")
        assertEquals(listOf("Mum", "Lily"), people.map { it.name })
        assertEquals(listOf(true, false), people.map { it.isMe })
        assertEquals("#FF6B6B", people[1].colorHex)
        assertTrue(ListAssignments.offersAssigning(chores, people))
        // Nobody in the household yet: just "You", and no row buttons.
        val alone = ListAssignments.people(chores, hoover, emptyList(), emptyList(), myUserId = null, myName = null)
        assertEquals(listOf("You"), alone.map { it.displayName })
        assertFalse(ListAssignments.offersAssigning(chores, alone))
    }

    @Test
    fun `a name an item still holds is offered once in its stable colour`() {
        val chores = ClearList(name = "Chores", listType = ListType.TODO)
        val held = items("Bins" to AisleCategory.OTHER, "Dishes" to AisleCategory.OTHER).map { it.assigned(person("Lily")) }
        val people = ListAssignments.people(chores, held, emptyList(), emptyList(), myUserId = null, myName = null)
        assertEquals(listOf("You", "Lily"), people.map { it.name })
        assertEquals("#AF52DE", people[1].colorHex)
        // A shared item named by someone without a name reads as "Someone".
        val nameless = listOf(ListItem(name = "Cake", assignedToUserId = "x-id"))
        assertEquals("Someone", ListAssignments.people(party(shared = true), nameless, emptyList(), emptyList(), null, null).single().name)
    }

    @Test
    fun `colours match the iOS hash of the key`() {
        // Golden values from iOS's fold (h * 31 + scalar) & 0x7FFFFFFF over Unicode scalars.
        assertEquals("#34C759", ListAssignments.colorHex("u:a-id"))
        assertEquals("#AF52DE", ListAssignments.colorHex("n:lily"))
        assertEquals("#FF2D55", ListAssignments.colorHex("u:me"))
        // An emoji is one scalar, not two UTF-16 halves.
        assertEquals("#FF6B6B", ListAssignments.colorHex("n:grandma 👵"))
    }

    @Test
    fun `adding someone reuses an existing name or joins the household`() {
        val existing = person("Lily")
        assertSame(existing, ListAssignments.addPerson(" lily ", listOf(existing))?.person)
        assertNull(ListAssignments.addPerson(" lily ", listOf(existing))?.newMember)
        assertNull(ListAssignments.addPerson("   ", listOf(existing)))
        val id = UUID.randomUUID()
        val max = ListAssignments.addPerson("Max", listOf(existing)) { id }
        assertEquals(AssignablePerson("Max", null, "#FF6B6B"), max?.person)
        assertEquals("Max", max?.newMember?.name)
        assertEquals(id, max?.newMember?.id)
        assertEquals("#FF6B6B", max?.newMember?.colorHex)
        // Every palette colour taken: the name's stable colour.
        val everyone = HouseholdMember.memberColors.map { AssignablePerson(it.label, null, it.hex) }
        assertEquals(ListAssignments.colorHex("n:max"), ListAssignments.addPerson("Max", everyone)?.person?.colorHex)
    }

    @Test
    fun `evenly deals one each to whoever has least`() {
        val listItems =
            items(
                "A" to AisleCategory.PRODUCE,
                "B" to AisleCategory.PRODUCE,
                "C" to AisleCategory.DAIRY,
                "D" to AisleCategory.DAIRY,
                "E" to AisleCategory.SNACKS,
            )
        val you = person("You", isMe = true)
        val sam = person("Sam")
        // Sam already has one item, so the five new ones go 3 to you, 2 to Sam.
        val kept = ListItem(name = "Kept").assigned(sam)
        val plan = ListAssignments.shareOut(listItems, listOf(you, sam), listOf(kept), ShareOutStrategy.EVENLY, emptyList())
        assertEquals(5, plan.size)
        assertEquals(3, plan.values.count { it == you })
        assertEquals(2, plan.values.count { it == sam })
        // Dealt in list order to whoever has least; a tie goes to the first person offered.
        assertEquals(listOf(you, you, sam, you, sam), listItems.map { plan[it.id] })
    }

    @Test
    fun `by aisle keeps whole aisles together`() {
        val listItems =
            items(
                "Apples" to AisleCategory.PRODUCE,
                "Pears" to AisleCategory.PRODUCE,
                "Milk" to AisleCategory.DAIRY,
                "Crisps" to AisleCategory.SNACKS,
            )
        val you = person("You", isMe = true)
        val sam = person("Sam")
        val plan =
            ListAssignments.shareOut(
                listItems,
                listOf(you, sam),
                strategy = ShareOutStrategy.BY_CATEGORY,
                aisleOrder = listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY, AisleCategory.SNACKS),
            )
        val byName = listItems.associate { it.name to plan[it.id]?.name }
        assertEquals(byName["Apples"], byName["Pears"])
        assertEquals("You", byName["Apples"])
        assertEquals("Sam", byName["Milk"])
        assertEquals("Sam", byName["Crisps"])
        assertTrue(ListAssignments.shareOut(listItems, emptyList(), strategy = ShareOutStrategy.EVENLY, aisleOrder = emptyList()).isEmpty())
    }

    @Test
    fun `share out names its strategies for the list type`() {
        assertEquals("By Aisle", ShareOutStrategy.BY_CATEGORY.displayName(ListType.GROCERY))
        assertEquals("By Category", ShareOutStrategy.BY_CATEGORY.displayName(ListType.TODO))
        assertEquals("Evenly", ShareOutStrategy.EVENLY.displayName(ListType.GROCERY))
        assertEquals(
            "Each person takes whole aisles, so nobody crosses the shop.",
            ShareOutStrategy.BY_CATEGORY.description(ListType.GROCERY),
        )
        assertEquals(
            "Each person takes whole categories, so nobody crosses the shop.",
            ShareOutStrategy.BY_CATEGORY.description(ListType.PACKING),
        )
        assertEquals(
            "Items are dealt out one at a time, so everyone gets the same number.",
            ShareOutStrategy.EVENLY.description(ListType.TODO),
        )
    }

    @Test
    fun `taking turns moves everyone's items on by one`() {
        val lily = person("Lily")
        val sam = person("Sam")
        val max = person("Max")
        val hoover = ListItem(name = "Hoover").assigned(lily)
        val dishes = ListItem(name = "Dishes").assigned(sam)
        val bins = ListItem(name = "Bins").assigned(sam)
        val free = ListItem(name = "Free")
        // Max has nothing, so the rota is Lily → Sam → Lily.
        val plan = ListAssignments.takeTurns(listOf(hoover, dishes, bins, free), listOf(lily, sam, max))
        assertEquals(sam, plan?.get(hoover.id))
        assertEquals(lily, plan?.get(dishes.id))
        assertEquals(lily, plan?.get(bins.id))
        assertNull(plan?.get(free.id))
        assertNull(ListAssignments.takeTurns(listOf(hoover, dishes.assigned(lily), bins.assigned(lily)), listOf(lily, sam)))
    }

    @Test
    fun `taking turns wraps the last person back to the first`() {
        val (a, b, c) = listOf(person("A"), person("B"), person("C"))
        val chores = listOf(a, b, c).map { ListItem(name = "for ${it.name}").assigned(it) }
        val plan = ListAssignments.takeTurns(chores, listOf(a, b, c))
        assertEquals(listOf(b, c, a), chores.map { plan?.get(it.id) })
    }

    @Test
    fun `yours counts open items by account or household name`() {
        val (cake, crisps, dip) = items("Cake" to AisleCategory.BAKERY, "Crisps" to AisleCategory.SNACKS, "Dip" to AisleCategory.SNACKS)
        val listItems =
            listOf(
                cake.assigned(person("Xavier", userId = "ME")),
                crisps.assigned(person("Xavier", userId = "me")).copy(isChecked = true),
                dip.assigned(person("You")),
            )
        assertEquals(1, ListAssignments.openItemsForMe(party(shared = true), listItems, myUserId = "me", myHouseholdName = "You"))
        assertEquals(0, ListAssignments.openItemsForMe(party(shared = true), listItems, myUserId = null, myHouseholdName = "You"))
        assertEquals(1, ListAssignments.openItemsForMe(party(), listItems, myUserId = "me", myHouseholdName = null))
    }

    @Test
    fun `the crown goes to whoever has done most and nobody on a tie`() {
        val lily = person("Lily")
        val sam = person("Sam")
        val done = { who: AssignablePerson -> ListItem(name = "x", isChecked = true).assigned(who) }
        val open = { who: AssignablePerson -> ListItem(name = "y").assigned(who) }
        assertNull(ListAssignments.leader(listOf(lily, sam), listOf(open(lily), open(sam))))
        // Alone with nothing done yet: no crown.
        assertNull(ListAssignments.leader(listOf(lily), listOf(open(lily))))
        assertEquals(sam, ListAssignments.leader(listOf(lily, sam), listOf(done(lily), done(sam), done(sam))))
        assertNull(ListAssignments.leader(listOf(lily, sam), listOf(done(lily), done(sam))))
        assertEquals(lily, ListAssignments.leader(listOf(lily), listOf(done(lily))))

        val items = listOf(done(lily), done(sam), open(sam))
        assertEquals(setOf(lily.id), ListAssignments.finished(listOf(lily, sam, person("Max")), items))
        assertEquals(AssigneeProgress(1, 2), ListAssignments.progress(sam.id, items))
    }

    @Test
    fun `the roster finds people by key and shows controls only when there's someone to give to`() {
        val me = person("You", isMe = true)
        val lily = person("Lily")
        val roster = AssignmentRoster(listOf(me, lily, person("LILY", isMe = true)), canEdit = true, isShared = false)
        assertSame(lily, roster.byKey[lily.id])
        assertTrue(roster.offersAssigning)
        assertTrue(roster.showsControls)
        assertFalse(AssignmentRoster(listOf(me), canEdit = true, isShared = false).showsControls)
        assertTrue(AssignmentRoster(listOf(me), canEdit = true, isShared = true).showsControls)
        val viewer = AssignmentRoster(listOf(me, lily), canEdit = false, isShared = true)
        assertFalse(viewer.offersAssigning)
        assertFalse(viewer.showsControls)
    }

    @Test
    fun `every device keeps the same one of several yous`() {
        val t = Instant.parse("2026-10-01T09:00:00Z")
        val a =
            HouseholdMember(id = UUID.fromString("b0000000-0000-0000-0000-000000000000"), name = "You", isCurrentUser = true, createdAt = t)
        val b =
            HouseholdMember(id = UUID.fromString("a0000000-0000-0000-0000-000000000000"), name = "You", isCurrentUser = true, createdAt = t)
        val later = HouseholdMember(name = "You", isCurrentUser = true, createdAt = t.minusSeconds(1).plusSeconds(2))
        val older = HouseholdMember(name = "Lily", createdAt = t.minusSeconds(60))
        assertEquals(b, HouseholdMember.currentUserSurvivor(listOf(later, a, older, b)))
        assertNull(HouseholdMember.currentUserSurvivor(listOf(older)))
    }
}
