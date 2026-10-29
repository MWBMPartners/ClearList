package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Solo shopping mode's content (iOS `ShoppingModeView`'s derived data, `ShoppingModeScaffold`'s counts and basket,
 * `ShoppingSummaryView`'s numbers and the check-off sequence `checkItem` keeps).
 */
class ShoppingModeTest {
    private val now: Instant = Instant.parse("2026-10-28T09:41:00Z")
    private val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY, accentColorHex = "#34C759")

    private fun item(
        name: String,
        category: AisleCategory,
        sortOrder: Int,
        checkedMinutesAgo: Long? = null,
        price: Double? = null,
    ) = ListItem(
        name = name,
        category = category,
        sortOrder = sortOrder,
        isChecked = checkedMinutesAgo != null,
        checkedAt = checkedMinutesAgo?.let { now.minusSeconds(it * 60) },
        estimatedPrice = price,
    )

    private val milk = item("Milk", AisleCategory.DAIRY, 0)
    private val sourdough = item("Sourdough", AisleCategory.BAKERY, 1, checkedMinutesAgo = 3, price = 2.40)
    private val bananas = item("Bananas", AisleCategory.PRODUCE, 2, checkedMinutesAgo = 2, price = 1.10)
    private val eggs = item("Eggs", AisleCategory.DAIRY, 3, checkedMinutesAgo = 1, price = 2.95)
    private val yogurt = item("Yogurt", AisleCategory.DAIRY, 4)
    private val apples = item("Apples", AisleCategory.PRODUCE, 5)
    private val gallery = listOf(milk, sourdough, bananas, eggs)

    private val confident = LearnedStoreLayout("groceries", listOf("dairy", "bakery", "produce"), 0.9, 4, now)

    @Test
    fun `aisles follow the default order, rows the list's order, and only what's still to get shows`() {
        val content = ShoppingModeContent.of(groceries, listOf(yogurt, apples, milk, sourdough))
        assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY), content.sections.map { it.category })
        assertEquals(listOf("Milk", "Yogurt"), content.sections[1].items.map { it.name })
        assertFalse(content.showsLearnedRoute)
    }

    @Test
    fun `a confident learned route orders the aisles and says so, an unsure one doesn't`() {
        val items = listOf(milk, yogurt, apples, item("Bread", AisleCategory.BAKERY, 6))
        val routed = ShoppingModeContent.of(groceries, items, learned = confident)
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE), routed.sections.map { it.category })
        assertTrue(routed.showsLearnedRoute)

        val unsure = ShoppingModeContent.of(groceries, items, learned = confident.copy(confidence = 0.5))
        assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.BAKERY, AisleCategory.DAIRY), unsure.sections.map { it.category })
        assertFalse(unsure.showsLearnedRoute)
        // A manual layout beats the learned route, and the indicator only speaks for a learned one.
        val manual =
            ShoppingModeContent.of(
                groceries,
                items,
                learned = confident,
                storeLayout = StoreLayout("Tesco", listOf(AisleCategory.PRODUCE)),
            )
        assertEquals(AisleCategory.PRODUCE, manual.sections.first().category)
        assertFalse(manual.showsLearnedRoute)
    }

    @Test
    fun `a row just collected stays in its aisle while it flashes, then goes`() {
        val collected = milk.copy(isChecked = true, checkedAt = now)
        val flashing = ShoppingModeContent.of(groceries, listOf(collected, yogurt), flashing = setOf(milk.id))
        assertEquals(
            listOf("Milk", "Yogurt"),
            flashing.sections
                .single()
                .items
                .map { it.name },
        )
        assertEquals(listOf("Milk"), flashing.collected.map { it.name })
        val after = ShoppingModeContent.of(groceries, listOf(collected, yogurt))
        assertEquals(
            listOf("Yogurt"),
            after.sections
                .single()
                .items
                .map { it.name },
        )
    }

    @Test
    fun `collected rows are newest first, those without a time last`() {
        val untimed = item("Tea", AisleCategory.BEVERAGES, 7).copy(isChecked = true)
        val content = ShoppingModeContent.of(groceries, gallery + untimed)
        assertEquals(listOf("Eggs", "Bananas", "Sourdough", "Tea"), content.collected.map { it.name })
    }

    @Test
    fun `the header counts what's collected of every item on the list`() {
        val content = ShoppingModeContent.of(groceries, gallery)
        assertEquals(3, content.checkedCount)
        assertEquals(4, content.totalCount)
        assertEquals(0.75, content.progress)
        assertEquals(0.0, ShoppingModeContent.of(groceries, emptyList()).progress)
    }

    @Test
    fun `the person filter shows their rows, while the total stays the whole list's, as on iOS`() {
        val mine = milk.copy(assignedTo = "Sam")
        val theirs = eggs.copy(assignedTo = "Jo")
        val items = listOf(mine, theirs, sourdough)
        val filter = PersonFilter.Person(checkNotNull(theirs.assigneeKey))
        val content = ShoppingModeContent.of(groceries, items, filter)
        assertTrue(content.sections.isEmpty())
        assertEquals(listOf("Eggs"), content.collected.map { it.name })
        assertEquals(1, content.checkedCount)
        assertEquals(3, content.totalCount)
    }

    @Test
    fun `a row arriving twice shows once`() {
        val content = ShoppingModeContent.of(groceries, listOf(milk, milk.copy(quantity = 2.0), eggs))
        assertEquals(
            listOf("Milk"),
            content.sections
                .single()
                .items
                .map { it.name },
        )
        assertEquals(1, content.rows.count { it.id == milk.id })
    }

    @Test
    fun `the basket adds what's collected in exact pennies, and shows only once something collected has a price`() {
        val priced =
            ShoppingModeContent.of(
                groceries.copy(budget = 40.0),
                gallery + milk.copy(id = UUID.randomUUID(), estimatedPrice = 9.99),
            )
        assertEquals(6.45, priced.basketTotal)
        assertEquals(40.0, priced.budget)
        val pennies =
            ShoppingModeContent.of(
                groceries,
                listOf(item("A", AisleCategory.OTHER, 0, 1, 0.1), item("B", AisleCategory.OTHER, 1, 1, 0.2)),
            )
        assertEquals(0.3, pennies.basketTotal)
        val unpriced =
            ShoppingModeContent.of(
                groceries.copy(budget = 0.0),
                listOf(eggs.copy(estimatedPrice = null), milk.copy(estimatedPrice = 3.0)),
            )
        assertNull(unpriced.basketTotal)
        assertNull(unpriced.budget)
    }

    @Test
    fun `only someone who can edit a shared list is offered Tell everyone, and a viewer can't collect`() {
        val shared = groceries.copy(isSharedRemotely = true, sharedAccountScope = "me", shareRole = ShareRole.EDITOR)
        assertTrue(ShoppingModeContent.of(shared, gallery).offersTellEveryone)
        assertTrue(ShoppingModeContent.of(shared, gallery).canEdit)
        val viewer = shared.copy(shareRole = ShareRole.VIEWER)
        assertFalse(ShoppingModeContent.of(viewer, gallery).offersTellEveryone)
        assertFalse(ShoppingModeContent.of(viewer, gallery).canEdit)
        assertFalse(ShoppingModeContent.of(groceries, gallery).offersTellEveryone)
    }

    @Test
    fun `the ongoing notification shows the first aisle with something to get, never one only a flashing row holds`() {
        val collected = apples.copy(isChecked = true, checkedAt = now)
        val content =
            ShoppingModeContent.of(
                groceries,
                listOf(collected, yogurt, milk.copy(category = AisleCategory.FROZEN)),
                flashing = setOf(apples.id),
            )
        assertEquals(AisleCategory.PRODUCE, content.sections.first().category)
        val live = content.liveState()
        assertEquals("${AisleCategory.DAIRY.emoji} ${AisleCategory.DAIRY.displayName}", live.currentAisle)
        assertEquals(listOf("Yogurt"), live.currentAisleItems?.map { it.name })
        assertEquals(1, live.checkedCount)
        assertEquals(3, live.totalItems)
        assertEquals(1, live.aisleProgress)
        assertEquals(3, live.totalAisles)
    }

    @Test
    fun `the summary counts the whole list at Done, and a permanent list with something collected says Finish clears it`() {
        val summary = ShoppingSummary.of(groceries, gallery)
        assertEquals(ShoppingSummary(collectedCount = 3, totalCount = 4, isGrocery = true, clearsCollected = false), summary)
        assertTrue(ShoppingSummary.of(groceries.copy(isPermanent = true), gallery).clearsCollected)
        assertFalse(ShoppingSummary.of(groceries.copy(isPermanent = true), listOf(milk)).clearsCollected)
        assertFalse(ShoppingSummary.of(groceries.copy(listType = ListType.TODO), gallery).isGrocery)
    }

    @Test
    fun `the route records each aisle as it's first collected in a row, repeats in a row once`() {
        val route =
            listOf(AisleCategory.PRODUCE, AisleCategory.PRODUCE, AisleCategory.DAIRY, AisleCategory.PRODUCE)
                .fold(emptyList<AisleCategory>()) { sequence, category -> sequence.afterCollecting(category) }
        assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY, AisleCategory.PRODUCE), route)
    }
}
