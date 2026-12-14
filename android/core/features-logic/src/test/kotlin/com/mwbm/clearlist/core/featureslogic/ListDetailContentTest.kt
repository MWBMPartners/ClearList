package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The list screen's content (iOS `ListDetailView`): sections in store order, sorting, the Collected group, the
 * banners and which entries and controls each kind of list offers. Also ports Round2ListDetailTests
 * `duplicateIDsRenderOnceAndDeletedItemsNotAtAll`.
 */
class ListDetailContentTest {
    private val t0 = Instant.parse("2026-10-28T09:00:00Z")

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun item(
        n: Int,
        name: String,
        category: AisleCategory = AisleCategory.OTHER,
        sortOrder: Int = n,
        checkedMinutes: Long? = null,
        price: Double? = null,
        createdMinutes: Long = n.toLong(),
        assignedTo: String? = null,
    ) = ListItem(
        id = id(n),
        name = name,
        category = category,
        sortOrder = sortOrder,
        isChecked = checkedMinutes != null,
        checkedAt = checkedMinutes?.let { t0.plusSeconds(it * 60) },
        estimatedPrice = price,
        createdAt = t0.plusSeconds(createdMinutes * 60),
        assignedTo = assignedTo,
    )

    private val groceries = ClearList(id = id(100), name = "Groceries", listType = ListType.GROCERY, createdAt = t0, updatedAt = t0)
    private val viewer = groceries.copy(isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.VIEWER)

    private fun names(section: ItemSection) = section.items.map { it.name }

    @Test
    fun `aisles follow the default order without a confident learned route, and the route when there is one`() {
        val items =
            listOf(
                item(1, "Milk", AisleCategory.DAIRY),
                item(2, "Bread", AisleCategory.BAKERY),
                item(3, "Apples", AisleCategory.PRODUCE),
            )
        val default = ListDetailContent.of(groceries, items)
        assertEquals(
            AisleCategory.defaultAisleOrder.filter { it in setOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE) },
            default.sections.map { it.category },
        )

        fun route(confidence: Double) = LearnedStoreLayout("groceries", listOf("dairy", "bakery", "produce"), confidence, 3, t0)
        val learned = ListDetailContent.of(groceries, items, learned = route(0.9))
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE), learned.sections.map { it.category })
        // A route the trips don't agree on isn't used.
        assertEquals(
            default.sections.map {
                it.category
            },
            ListDetailContent.of(groceries, items, learned = route(0.5)).sections.map { it.category },
        )
    }

    @Test
    fun `each aisle sorts by hand, by name or by date added`() {
        val items =
            listOf(
                item(1, "banana", sortOrder = 2, createdMinutes = 1),
                item(2, "Apple", sortOrder = 0, createdMinutes = 3),
                item(3, "cherry", sortOrder = 1, createdMinutes = 2),
            )
        val other = { order: ItemSortOrder -> names(ListDetailContent.of(groceries, items, order).sections.single()) }
        assertEquals(listOf("Apple", "cherry", "banana"), other(ItemSortOrder.CATEGORY))
        assertEquals(listOf("Apple", "banana", "cherry"), other(ItemSortOrder.NAME))
        assertEquals(listOf("banana", "cherry", "Apple"), other(ItemSortOrder.ADDED))
        assertEquals(listOf("Category", "Name", "Date Added"), ItemSortOrder.entries.map { it.label })
    }

    @Test
    fun `collected items leave the aisles and list most recently collected first`() {
        val items =
            listOf(
                item(1, "Milk", AisleCategory.DAIRY),
                item(2, "Sourdough", AisleCategory.BAKERY, checkedMinutes = 1),
                item(3, "Bananas", AisleCategory.PRODUCE, checkedMinutes = 3),
                item(4, "Eggs", AisleCategory.DAIRY, checkedMinutes = 2),
            )
        val content = ListDetailContent.of(groceries, items)
        assertEquals(listOf(AisleCategory.DAIRY), content.sections.map { it.category })
        assertEquals(listOf("Milk"), names(content.sections.single()))
        assertEquals(listOf("Bananas", "Eggs", "Sourdough"), content.collected.map { it.name })
        assertEquals(3, content.collectedCount)
        assertTrue(content.offersClearCollected)
        assertTrue(content.offersClearInCollected)
    }

    @Test
    fun `a person filter shows their items, counts every collected item, and falls back once they have none`() {
        val items =
            listOf(
                item(1, "Milk", assignedTo = "Sam"),
                item(2, "Bread"),
                item(3, "Eggs", checkedMinutes = 1),
                item(4, "Jam", assignedTo = "Sam", checkedMinutes = 2),
            )
        val sam = PersonFilter.Person(AssignablePerson.key("Sam", null))
        val content = ListDetailContent.of(groceries, items, filter = sam)
        assertEquals(listOf("Milk"), content.sections.flatMap { names(it) })
        assertEquals(listOf("Jam"), content.collected.map { it.name })
        assertEquals(2, content.collectedCount)
        assertTrue(content.showsPeopleFilter)
        assertEquals("Sam", content.assignee(items[0])?.name)
        assertNull(content.assignee(items[1]))

        val nobody = ListDetailContent.of(groceries, items.filter { it.assignedTo != null }, filter = PersonFilter.Nobody)
        assertEquals(ListDetailContent.FilterEmpty.NOBODY, nobody.filterEmpty)
        // Someone who has nothing left on the list: everyone's items again.
        val gone = ListDetailContent.of(groceries, items.filter { it.assignedTo == null }, filter = sam)
        assertEquals(PersonFilter.Everyone, gone.filter)
        assertNull(gone.filterEmpty)
    }

    @Test
    fun `the budget banner shows a set budget or any price, with a bar, over budget or a chevron`() {
        assertNull(ListDetailContent.of(groceries, listOf(item(1, "Milk"))).budgetBanner)

        val priced = ListDetailContent.of(groceries, listOf(item(1, "Milk", price = 1.5))).budgetBanner!!
        assertEquals(1.5, priced.spent)
        assertNull(priced.budget)
        assertEquals(BudgetTrailing.Chevron, priced.trailing)
        assertFalse(priced.hasBudget)

        val budget = ListDetailContent.of(groceries.copy(budget = 20.0), emptyList()).budgetBanner!!
        assertNull(budget.spent)
        assertEquals(BudgetTrailing.Chevron, budget.trailing)
        assertTrue(budget.hasBudget)

        val bar = ListDetailContent.of(groceries.copy(budget = 20.0), listOf(item(1, "Steak", price = 17.0))).budgetBanner!!
        assertEquals(BudgetTrailing.Bar(0.85), bar.trailing)
        assertEquals(ListStats.ORANGE, bar.statusColorHex)

        val over = ListDetailContent.of(groceries.copy(budget = 20.0), listOf(item(1, "Steak", price = 20.0))).budgetBanner!!
        assertEquals(BudgetTrailing.OverBudget, over.trailing)
        assertEquals(ListStats.RED, over.statusColorHex)

        // A viewer sees what's spent but can't set a budget.
        val watching = ListDetailContent.of(viewer, listOf(item(1, "Milk", price = 1.5))).budgetBanner!!
        assertTrue(watching.isReadOnly)
        assertEquals(BudgetTrailing.None, watching.trailing)
    }

    @Test
    fun `a viewer's copy shows the items and offers nothing that writes`() {
        val items = listOf(item(1, "Milk"), item(2, "Eggs", checkedMinutes = 1))
        val content = ListDetailContent.of(viewer, items)
        assertTrue(content.isReadOnly)
        assertEquals(listOf("Milk"), content.sections.flatMap { names(it) })
        assertEquals(listOf("Eggs"), content.collected.map { it.name })
        assertFalse(content.canEditItems)
        assertFalse(content.offersStartShopping)
        assertFalse(content.offersClearCollected)
        assertFalse(content.offersClearInCollected)
        assertFalse(content.offersReorder)
        assertFalse(content.offersBudget)
        assertFalse(content.roster.offersAssigning)
        // An editor's copy of the same list offers them all.
        val editor = ListDetailContent.of(viewer.copy(shareRole = ShareRole.EDITOR), items)
        assertTrue(editor.canEditItems && editor.offersStartShopping && editor.offersClearCollected && editor.offersReorder)
        // A revoked copy is read-only too.
        assertTrue(ListDetailContent.of(viewer.copy(shareRole = ShareRole.REVOKED), items).isReadOnly)
    }

    @Test
    fun `Start Shopping is for everyday grocery lists with something to get`() {
        assertTrue(ListDetailContent.of(groceries, listOf(item(1, "Milk"))).offersStartShopping)
        assertFalse(ListDetailContent.of(groceries, listOf(item(1, "Milk", checkedMinutes = 1))).offersStartShopping)
        assertFalse(ListDetailContent.of(groceries.copy(isTemplate = true), listOf(item(1, "Milk"))).offersStartShopping)
        assertFalse(ListDetailContent.of(groceries.copy(listType = ListType.TODO), listOf(item(1, "Milk"))).offersStartShopping)
    }

    @Test
    fun `Scan Receipt is offered on grocery lists the user can change, a grocery template too, as iOS has it`() {
        assertTrue(ListDetailContent.of(groceries, emptyList()).offersScanReceipt)
        assertTrue(ListDetailContent.of(groceries.copy(isTemplate = true), emptyList()).offersScanReceipt)
        assertFalse(ListDetailContent.of(groceries.copy(listType = ListType.TODO), emptyList()).offersScanReceipt)
        assertFalse(ListDetailContent.of(viewer, emptyList()).offersScanReceipt)
        assertTrue(ListDetailContent.of(viewer.copy(shareRole = ShareRole.EDITOR), emptyList()).offersScanReceipt)
    }

    @Test
    fun `a template shows its banner, keeps its ticked items and records no purchases`() {
        val template = groceries.copy(isTemplate = true)
        val content = ListDetailContent.of(template, listOf(item(1, "Milk", checkedMinutes = 1)))
        assertTrue(content.showsTemplateBanner)
        assertFalse(content.offersClearInCollected)
        assertFalse(content.offersClearCollected)
        assertFalse(content.recordsPurchases)
        assertTrue(ListDetailContent.of(groceries, emptyList()).recordsPurchases)
        assertFalse(ListDetailContent.of(groceries.copy(listType = ListType.TODO), emptyList()).recordsPurchases)
    }

    @Test
    fun `reordering by hand is offered only while sorted by category`() {
        assertTrue(ListDetailContent.of(groceries, emptyList(), ItemSortOrder.CATEGORY).offersReorder)
        assertFalse(ListDetailContent.of(groceries, emptyList(), ItemSortOrder.NAME).offersReorder)
        assertFalse(ListDetailContent.of(groceries, emptyList(), ItemSortOrder.ADDED).offersReorder)
    }

    @Test
    fun `the header names the other members, and who is shopping now`() {
        val members =
            listOf(
                ListMember("ME", "owner", "Xavi"),
                ListMember("u2", "editor", "Aleesha"),
                ListMember("u3", "viewer", null),
            )
        val shared = groceries.copy(isSharedRemotely = true, sharedAccountScope = "me", shareRole = ShareRole.OWNER)
        val content = ListDetailContent.of(shared, emptyList(), members = members, myUserId = "me", shoppers = listOf("Aleesha"))
        assertEquals(listOf("Aleesha", "Member"), content.otherNames)
        assertEquals(listOf(true, false, false), content.participants.map { it.isCurrentUser })
        assertEquals("Aleesha is shopping now", content.shoppingNowText)
        assertEquals("You", content.people.first().displayName)
        // A personal list names nobody.
        assertNull(ListDetailContent.of(groceries, emptyList()).otherNames)
        assertNull(ListDetailContent.of(groceries, emptyList()).shoppingNowText)
    }

    @Test
    fun `shopping now names one, two, or the first and how many others`() {
        assertEquals("James is shopping now", ListHeaderText.shoppingNow(listOf("James")))
        assertEquals("A and B are shopping now", ListHeaderText.shoppingNow(listOf("A", "B")))
        assertEquals("A and 2 others are shopping now", ListHeaderText.shoppingNow(listOf("A", "B", "C")))
    }

    @Test
    fun `the household gives a personal list's items to people`() {
        val household = listOf(HouseholdMember(name = "Me", isCurrentUser = true), HouseholdMember(name = "Sam"))
        val content = ListDetailContent.of(groceries, listOf(item(1, "Milk", assignedTo = "Me")), household = household)
        assertTrue(content.assignee(content.items.single())!!.isMe)
        assertTrue(content.roster.showsControls)
    }

    @Test
    fun `the event card shows for a date or a place`() {
        assertFalse(ListDetailContent.of(groceries, emptyList()).showsEventCard)
        assertFalse(ListDetailContent.of(groceries.copy(eventPlace = ""), emptyList()).showsEventCard)
        assertTrue(ListDetailContent.of(groceries.copy(eventPlace = "The park"), emptyList()).showsEventCard)
        assertTrue(ListDetailContent.of(groceries.copy(eventDate = t0), emptyList()).showsEventCard)
    }

    @Test
    fun `More offers event details on lists the user can change, but not on templates`() {
        val plain = ListDetailContent.of(groceries, emptyList())
        assertTrue(plain.offersEventDetails)
        assertFalse(plain.hasEventDetails)
        // iOS checks for nil, so an empty place still reads "Event Details…".
        assertTrue(ListDetailContent.of(groceries.copy(eventPlace = ""), emptyList()).hasEventDetails)
        assertFalse(ListDetailContent.of(groceries.copy(isTemplate = true), emptyList()).offersEventDetails)
        val viewer = groceries.copy(isSharedRemotely = true, sharedAccountScope = "me", shareRole = ShareRole.VIEWER)
        assertFalse(ListDetailContent.of(viewer, emptyList()).offersEventDetails)
    }

    @Test
    fun `the card counts who's coming only on a shared list`() {
        val replies = mapOf("a" to "going", "b" to "maybe")
        assertNull(ListDetailContent.of(groceries.copy(eventDate = t0), emptyList()).rsvpSummary(replies))
        val shared = groceries.copy(eventDate = t0, isSharedRemotely = true, sharedAccountScope = "me", shareRole = ShareRole.EDITOR)
        assertEquals("1 going · 1 maybe", ListDetailContent.of(shared, emptyList()).rsvpSummary(replies))
        assertNull(ListDetailContent.of(shared, emptyList()).rsvpSummary(mapOf("a" to "not_going")))
    }

    /**
     * iOS Round2ListDetailTests `duplicateIDsRenderOnceAndDeletedItemsNotAtAll`: a mirrored copy of one row renders
     * once, and a deleted item not at all (on Android a deleted row is simply no longer in what the store returns).
     */
    @Test
    fun duplicateIDsRenderOnceAndDeletedItemsNotAtAll() {
        val milk = item(1, "Milk")
        val items = listOf(milk, item(2, "Eggs"), item(3, "Bread"), milk.copy(sortOrder = 9))
        val content = ListDetailContent.of(groceries, items)
        assertEquals(3, content.items.size)
        assertEquals(
            3,
            content.items
                .map { it.id }
                .toSet()
                .size,
        )
        val rendered = content.sections.flatMap { section -> section.items.map { it.id } }
        assertEquals(rendered.size, rendered.toSet().size)
        assertEquals(3, content.stats.totalCount)

        val withoutEggs = ListDetailContent.of(groceries, items.filter { it.name != "Eggs" })
        assertFalse(withoutEggs.sections.flatMap { it.items }.any { it.name == "Eggs" })
    }

    @Test
    fun `an empty list is empty, and a filter that hides everything says so`() {
        assertTrue(ListDetailContent.of(groceries, emptyList()).isEmpty)
        val sam = PersonFilter.Person(AssignablePerson.key("Sam", null))
        val content = ListDetailContent.of(groceries, listOf(item(1, "Milk", assignedTo = "Sam", checkedMinutes = null)), filter = sam)
        assertNull(content.filterEmpty)
        assertIs<PersonFilter.Person>(content.filter)
    }
}
