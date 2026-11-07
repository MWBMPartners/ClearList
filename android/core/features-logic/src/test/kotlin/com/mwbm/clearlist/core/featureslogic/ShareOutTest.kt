package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Share Out sheet's working (iOS `ShareOutSheet`, ViewsShareOutSheet.swift:24-41, 113-237) over the gallery's
 * Example list (tools/ios_gallery_shareout.patch): "Book the hall" yours, "Order the cake" Sam's, "Send invites" Jo's
 * and collected, "Balloons" nobody's, in a household of Sam and Jo. Plus the list screen's More entries for it and
 * Take Turns.
 */
class ShareOutTest {
    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private val sam = HouseholdMember(id = id(60), name = "Sam", colorHex = "#FF6B6B")
    private val jo = HouseholdMember(id = id(61), name = "Jo", colorHex = "#2DD4BF")
    private val example = ClearList(id = id(3), name = "Example", listType = ListType.GENERAL, accentColorHex = "#007AFF")

    private val hall = ListItem(id = id(70), name = "Book the hall", sortOrder = 0, assignedTo = "You")
    private val cake = ListItem(id = id(71), name = "Order the cake", category = AisleCategory.BAKERY, sortOrder = 1, assignedTo = "Sam")
    private val invites = ListItem(id = id(72), name = "Send invites", sortOrder = 2, assignedTo = "Jo", isChecked = true)
    private val balloons = ListItem(id = id(73), name = "Balloons", sortOrder = 3)
    private val items = listOf(hall, cake, invites, balloons)

    private val content = ListDetailContent.of(example, items, household = listOf(sam, jo))
    private val people = content.people

    private fun person(name: String) = people.single { it.name == name }

    private fun names(plan: Map<UUID, AssignablePerson>) = items.filter { it.id in plan }.associate { it.name to plan.getValue(it.id).name }

    @Test
    fun `it opens with everyone helping, by category, keeping what people have, so only the free item goes, to whoever has least`() {
        val sheet = ShareOut.of(content.items, people)

        assertEquals(listOf("You", "Sam", "Jo"), sheet.helpers.map { it.name })
        assertFalse(sheet.needsMorePeople)
        assertEquals(ShareOutStrategy.BY_CATEGORY, sheet.strategy)
        assertTrue(sheet.keepsClaims)
        // The collected item isn't shared out, nor counted as anyone's.
        assertEquals(listOf("Book the hall", "Order the cake", "Balloons"), sheet.openItems.map { it.name })
        assertEquals(listOf("Book the hall", "Order the cake"), sheet.claimedItems.map { it.name })
        assertTrue(sheet.showsKeepClaims)
        // You and Sam keep one each; Jo has nothing open, so Balloons is hers.
        assertEquals(mapOf("Balloons" to "Jo"), names(sheet.plan))
        assertEquals(
            listOf(
                ShareOut.Row(person("You"), emptyList(), 1),
                ShareOut.Row(person("Sam"), emptyList(), 1),
                ShareOut.Row(person("Jo"), listOf(balloons), 0),
            ),
            sheet.preview,
        )
    }

    @Test
    fun `dealt out evenly without keeping claims, every open item goes, one each in list order`() {
        val sheet = ShareOut.of(content.items, people, strategy = ShareOutStrategy.EVENLY, keepsClaims = false)

        assertEquals(mapOf("Book the hall" to "You", "Order the cake" to "Sam", "Balloons" to "Jo"), names(sheet.plan))
        assertEquals(listOf(1, 1, 1), sheet.preview.map { it.items.size })
        // Nothing is kept once claims aren't.
        assertEquals(listOf(0, 0, 0), sheet.preview.map { it.kept })
    }

    @Test
    fun `with fewer than two helping there's no plan, and a card's tap leaves its person out or brings them back`() {
        val alone = ShareOut.of(content.items, people, deselected = setOf(person("Sam").id, person("Jo").id))

        assertTrue(alone.needsMorePeople)
        assertTrue(alone.plan.isEmpty())
        assertEquals(listOf("You"), alone.helpers.map { it.name })
        assertFalse(alone.isHelping(person("Sam")))
        assertTrue(alone.isHelping(person("You")))
        assertEquals(setOf(person("Jo").id), alone.toggled(person("Sam")))

        val two = ShareOut.of(content.items, people, deselected = alone.toggled(person("Sam")))
        assertFalse(two.needsMorePeople)
        // Jo is left out: Balloons goes to whoever of you and Sam has least, a tie to the first.
        assertEquals(mapOf("Balloons" to "You"), names(two.plan))
        assertEquals(listOf("You", "Sam"), two.preview.map { it.person.name })
        assertEquals(setOf(person("Jo").id, person("Sam").id), two.toggled(person("Sam")))
    }

    @Test
    fun `when every open item is someone's and claims are kept, nothing is left to share out`() {
        val sheet = ShareOut.of(content.items.map { if (it.id == balloons.id) it.assigned(person("Jo")) else it }, people)

        assertTrue(sheet.plan.isEmpty())
        assertFalse(sheet.needsMorePeople)
        assertEquals(listOf(1, 1, 1), sheet.preview.map { it.kept })
        // Not keeping them shares all three out again.
        assertEquals(3, ShareOut.of(sheet.openItems, people, keepsClaims = false).plan.size)
    }

    @Test
    fun `with nothing open anyone's, Keep doesn't show`() {
        val sheet = ShareOut.of(content.items.map { it.assigned(null) }, people)

        assertFalse(sheet.showsKeepClaims)
        assertEquals(3, sheet.plan.size)
    }

    @Test
    fun `by aisle gives whole aisles in the default store order, not a learned route`() {
        val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val shop =
            listOf(
                ListItem(name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0),
                ListItem(name = "Apples", category = AisleCategory.PRODUCE, sortOrder = 1),
                ListItem(name = "Cheese", category = AisleCategory.DAIRY, sortOrder = 2),
                ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 3),
            )
        val everyone = ListDetailContent.of(groceries, shop, household = listOf(sam)).people
        val sheet = ShareOut.of(shop, everyone)

        val byName = shop.associate { it.name to sheet.plan.getValue(it.id).name }
        // Produce, then Bakery, then Dairy (AisleCategory.defaultAisleOrder): whole aisles to whoever has least.
        assertEquals(mapOf("Apples" to "You", "Bread" to "Sam", "Milk" to "You", "Cheese" to "You"), byName)
        // A preview row lists its items in the list's order.
        assertEquals(
            listOf("Milk", "Apples", "Cheese"),
            sheet.preview
                .first()
                .items
                .map { it.name },
        )
    }

    @Test
    fun `a preview row shows the first eight items' own emoji`() {
        val many = (0 until 10).map { ListItem(id = id(100 + it), name = "Item $it", emoji = if (it == 1) "" else "🎈", sortOrder = it) }
        val sheet = ShareOut.of(many, people, deselected = setOf(person("Jo").id), strategy = ShareOutStrategy.EVENLY)
        val yours = sheet.preview.first()

        assertEquals(5, yours.items.size)
        assertEquals("🎈 🎈 🎈 🎈 🎈", yours.emojis)
        val sams = sheet.preview[1]
        // Item 1's emoji is empty, and stays in the line as iOS joins it.
        assertEquals(" 🎈 🎈 🎈 🎈", sams.emojis)
        val all = ShareOut.Row(person("You"), many, 0)
        assertEquals(8, all.emojis.split(" ").size)
    }

    /** iOS SplitDuplicateIDTests `duplicateItemIDsDoNotTrap`: an item stored twice is given out once, by either strategy. */
    @Test
    fun duplicateItemIDsDoNotTrap() {
        val milk = ListItem(id = id(200), name = "Milk")
        val items = listOf(milk, milk.copy(name = "Milk copy"))
        val alex = AssignablePerson("Alex", null, "#FF6B6B")
        for (strategy in ShareOutStrategy.entries) {
            assertEquals(
                mapOf(milk.id to alex),
                ListAssignments.shareOut(items, listOf(alex), strategy = strategy, aisleOrder = emptyList()),
            )
        }
        assertEquals(1, ShareOut.of(items, listOf(person("You"), alex)).openItems.size)
    }

    @Test
    fun `More offers Share Out where items can be given out, on only while something is left, and Take Turns once two people have items`() {
        assertTrue(content.offersShareOut)
        assertTrue(content.sharesOut)
        // You, Sam and Jo each have one: everyone moves on by one, the collected item too.
        assertEquals(
            mapOf("Book the hall" to "Sam", "Order the cake" to "Jo", "Send invites" to "You"),
            names(checkNotNull(content.takeTurnsPlan)),
        )

        val done = ListDetailContent.of(example, items.map { it.copy(isChecked = true) }, household = listOf(sam, jo))
        assertTrue(done.offersShareOut)
        assertFalse(done.sharesOut)

        val onlyYours = ListDetailContent.of(example, listOf(hall, balloons), household = listOf(sam, jo))
        assertNull(onlyYours.takeTurnsPlan)

        val template = ListDetailContent.of(example.copy(isTemplate = true), items, household = listOf(sam, jo))
        assertFalse(template.offersShareOut)
        assertNull(template.takeTurnsPlan)

        val viewer =
            ListDetailContent.of(
                example.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER),
                items.map { it.copy(assignedToUserId = it.assignedTo?.lowercase()) },
                myUserId = "me",
            )
        assertFalse(viewer.offersShareOut)
        assertNull(viewer.takeTurnsPlan)
    }
}
