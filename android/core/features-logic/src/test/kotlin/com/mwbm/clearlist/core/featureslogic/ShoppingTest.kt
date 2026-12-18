package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS ShoppingOrderingTests, Round2LiveActivityTests (sections and
 * aisle progress), Cycle2AisleAndRecipeTests (the learned route),
 * PermanentListCycleTests and Round2AppShell trip-archive tests.
 */
class ShoppingTest {
    private val now: Instant = Instant.parse("2026-10-27T18:00:00Z")

    private fun hoursAgo(hours: Long): Instant = now.minusSeconds(hours * 3600)

    private fun item(
        name: String,
        category: AisleCategory = AisleCategory.OTHER,
        checked: Boolean = false,
        sortOrder: Int = 0,
        checkedAt: Instant? = null,
    ) = ListItem(name = name, category = category, isChecked = checked, sortOrder = sortOrder, checkedAt = checkedAt)

    @Test
    fun `partial route keeps every available aisle`() {
        val order =
            ListDetail.categories(listOf(AisleCategory.DAIRY), setOf(AisleCategory.PRODUCE, AisleCategory.DAIRY, AisleCategory.OTHER))
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.PRODUCE, AisleCategory.OTHER), order)
    }

    @Test
    fun `repeated route aisles never duplicate rows`() {
        val order =
            ListDetail.categories(
                listOf(AisleCategory.DAIRY, AisleCategory.DAIRY, AisleCategory.FROZEN),
                setOf(AisleCategory.DAIRY, AisleCategory.BAKERY),
            )
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY), order)
    }

    @Test
    fun `remotely restored item is visible after collection animation`() {
        val milk = item("Milk", checked = true)
        assertTrue(ShoppingItemOrdering.visibleItems(listOf(milk), emptySet()).isEmpty())
        val restored = milk.copy(isChecked = false)
        assertEquals(listOf(milk.id), ShoppingItemOrdering.visibleItems(listOf(restored), emptySet()).map { it.id })
    }

    @Test
    fun `collected item remains visible only during flash`() {
        val milk = item("Milk", checked = true)
        assertEquals(1, ShoppingItemOrdering.visibleItems(listOf(milk), setOf(milk.id)).size)
        assertTrue(ShoppingItemOrdering.visibleItems(listOf(milk), emptySet()).isEmpty())
    }

    /** F3 §17: the shopper's own swipe on the last row still to get opens the summary; nothing else does. */
    @Test
    fun `collecting the last row still to get opens the summary`() {
        val listId = UUID.randomUUID()
        val milk = SoloRow(item("Milk", checked = true), listId)
        var bread = item("Bread")
        // Milk collected, Bread still to get: not the last.
        assertFalse(ShoppingItemOrdering.collectedTheLast(true, listOf(milk, SoloRow(bread, listId))))
        // A crossed-out row isn't to get, so it doesn't hold the summary back.
        bread = bread.copy(crossedOutAt = Instant.EPOCH)
        assertTrue(ShoppingItemOrdering.collectedTheLast(true, listOf(milk, SoloRow(bread, listId))))
        // Collecting the crossed-out row itself (it wasn't to get) doesn't open it.
        bread = bread.copy(isChecked = true)
        assertFalse(ShoppingItemOrdering.collectedTheLast(false, listOf(milk, SoloRow(bread, listId))))
        // Bread was to get and now everything is collected: the summary opens.
        bread = bread.copy(crossedOutAt = null)
        assertTrue(ShoppingItemOrdering.collectedTheLast(true, listOf(milk, SoloRow(bread, listId))))
    }

    @Test
    fun `flashing row keeps its aisle on screen but not on the island`() {
        val milk = item("Milk", AisleCategory.DAIRY, checked = true)
        val bread = item("Bread", AisleCategory.BAKERY)
        val order = listOf(AisleCategory.DAIRY, AisleCategory.BAKERY)
        val screen = ShoppingItemOrdering.sections(listOf(milk, bread), setOf(milk.id), order)
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY), screen.map { it.category })
        // The ongoing notification moves straight on to the next aisle with something left.
        val island = ShoppingItemOrdering.sections(listOf(milk, bread), emptySet(), order)
        assertEquals(listOf(AisleCategory.BAKERY), island.map { it.category })
        assertEquals(listOf(bread.id), island.first().items.map { it.id })
    }

    @Test
    fun `sections sort rows when asked and keep route order`() {
        val b = item("B", AisleCategory.PRODUCE, sortOrder = 2)
        val a = item("A", AisleCategory.PRODUCE, sortOrder = 1)
        val c = item("C", AisleCategory.FROZEN)
        val sections =
            ShoppingItemOrdering.sections(
                listOf(
                    b,
                    c,
                    a,
                ),
                emptySet(),
                listOf(AisleCategory.FROZEN, AisleCategory.PRODUCE),
                compareBy {
                    it.sortOrder
                },
            )
        assertEquals(listOf(AisleCategory.FROZEN, AisleCategory.PRODUCE), sections.map { it.category })
        assertEquals(listOf("A", "B"), sections.last().items.map { it.name })
    }

    @Test
    fun `aisle progress counts only finished aisles`() {
        val items =
            listOf(
                item("Milk", AisleCategory.DAIRY, checked = true),
                item("Cheese", AisleCategory.DAIRY),
                item("Bread", AisleCategory.BAKERY, checked = true),
                item("Peas", AisleCategory.FROZEN),
            )
        assertEquals(1, ShoppingItemOrdering.completedAisles(items))
        assertEquals(0, ShoppingItemOrdering.completedAisles(emptyList()))
    }

    @Test
    fun `learned route follows majority order with average edge strength`() {
        val records =
            listOf(listOf("produce", "dairy", "bakery"), listOf("produce", "dairy", "bakery"), listOf("produce", "bakery", "dairy"))
                .mapIndexed { index, sequence -> AisleMemory.path("Weekly Shop", sequence, 5, now.plusSeconds(index.toLong()))!! }
        val layout = assertNotNull(AisleMemory.learn("weekly shop", records))
        assertEquals(listOf("produce", "dairy", "bakery"), layout.learnedOrder.take(3))
        assertEquals(AisleCategory.defaultAisleOrder.map { it.raw }.toSet(), layout.learnedOrder.toSet())
        assertTrue(abs(layout.confidence - (2.0 / 3 + 1 + 1) / 3) < 0.000_1)
        assertEquals(3, layout.tripCount)
        assertEquals("weekly shop", layout.storeName)
    }

    @Test
    fun `an even split between two aisles counts at half strength`() {
        val trips = listOf(listOf("produce", "dairy", "bakery"), listOf("produce", "bakery", "dairy"))
        val records = (0 until 4).map { AisleMemory.path("Tesco", trips[it % 2], 3, now.plusSeconds(it.toLong()))!! }
        val layout = assertNotNull(AisleMemory.learn("Tesco", records))
        // produce leads both others every time (1, 1); dairy vs bakery is 2:2 (0.5).
        assertTrue(abs(layout.confidence - (1 + 1 + 0.5) / 3) < 0.000_1)
        assertEquals("produce", layout.learnedOrder.first())
    }

    @Test
    fun `routes need three trips, two aisles and a store, and keep the newest twenty`() {
        assertNull(AisleMemory.path("  ", listOf("produce", "dairy"), 2))
        assertNull(AisleMemory.path("Tesco", listOf("produce"), 1))
        assertEquals(
            listOf("produce", "dairy", "produce"),
            AisleMemory.path("Tesco", listOf("produce", "produce", "dairy", "produce"), 4)!!.categorySequence,
        )
        val two = (0 until 2).map { AisleMemory.path("Tesco", listOf("produce", "dairy"), 2, now.plusSeconds(it.toLong()))!! }
        assertNull(AisleMemory.learn("Tesco", two))
        val many = (0 until 25).map { AisleMemory.path("Tesco", listOf("produce", "dairy"), 2, now.plusSeconds(it.toLong()))!! }
        assertEquals(20, AisleMemory.prune(many).size)
        assertEquals(now.plusSeconds(24), AisleMemory.prune(many).first().recordedAt)
        assertEquals(20, AisleMemory.learn("TESCO ", many)!!.tripCount)
    }

    @Test
    fun `a manual layout beats a confident learned route, which beats the default`() {
        val learned = LearnedStoreLayout("tesco", listOf("frozen", "produce"), 0.9, 5, now)
        assertEquals(
            listOf(AisleCategory.BAKERY),
            ShoppingItemOrdering.preferredOrder(StoreLayout("Tesco", listOf(AisleCategory.BAKERY)), learned),
        )
        assertEquals(listOf(AisleCategory.FROZEN, AisleCategory.PRODUCE), ShoppingItemOrdering.preferredOrder(null, learned))
        assertEquals(AisleCategory.defaultAisleOrder, ShoppingItemOrdering.preferredOrder(null, learned.copy(confidence = 0.59)))
        assertEquals(AisleCategory.defaultAisleOrder, ShoppingItemOrdering.preferredOrder(StoreLayout("Empty", emptyList()), null))
    }

    @Test
    fun `finish records the primary grocery list's route and archives editable permanent lists`() {
        val weekly = ClearList(name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true)
        val route = listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY)
        assertEquals("weekly shop", ShoppingTrip.pathToRecord(weekly, null, route, 4, now)!!.storeName)
        assertEquals("tesco extra", ShoppingTrip.pathToRecord(weekly, StoreLayout("Tesco Extra"), route, 4, now)!!.storeName)
        assertNull(ShoppingTrip.pathToRecord(weekly.copy(listType = ListType.TODO), null, route, 4, now))
        assertNull(ShoppingTrip.pathToRecord(weekly, null, route.take(1), 1, now))
        val viewing = weekly.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        val everyday = weekly.copy(isPermanent = false)
        assertEquals(listOf(weekly), ShoppingTrip.listsToArchive(listOf(weekly, viewing, everyday)))
    }

    @Test
    fun `finishing a trip archives it and clears the live list`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY, isPermanent = true, completedAt = now)
        val milk = item("Milk", checked = true, checkedAt = hoursAgo(1)).copy(checkedBy = "Sam", assignedTo = "Jo")
        val eggs = item("Eggs")
        val trip =
            assertNotNull(PermanentListCycle.archiveTripAndClear(list, listOf(milk, eggs), now, "user-a", ZoneOffset.UTC, Locale.UK, now))
        assertEquals(listOf(milk.id), trip.clearedItemIds)
        assertEquals("Completed", trip.archive.archiveReason)
        assertTrue(trip.archive.isArchived)
        assertEquals("user-a", trip.archive.backupAccountScope)
        val copy = trip.archivedItems.single()
        assertEquals("Milk", copy.name)
        assertTrue(copy.isChecked)
        assertEquals("Sam", copy.checkedBy)
        assertEquals("Jo", copy.assignedTo)
        assertTrue(copy.id != milk.id)
        assertNull(trip.updatedList.completedAt)
        assertNull(PermanentListCycle.archiveTripAndClear(list, listOf(eggs), now, "user-a"))
    }

    @Test
    fun `a trip that may still be in progress is left alone`() {
        val list = ClearList(name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true)
        val items =
            listOf(
                item("Bread"),
                item("Milk", checked = true, checkedAt = hoursAgo(20)),
                item("Eggs", checked = true, checkedAt = hoursAgo(1)),
            )
        assertNull(PermanentListCycle.archiveEndedTrip(list, items, now, "user-a"))
    }

    @Test
    fun `an ended trip is archived then cleared`() {
        val list = ClearList(name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true)
        val items =
            listOf(
                item("Bread"),
                item("Milk", checked = true, checkedAt = hoursAgo(30)),
                item("Eggs", checked = true, checkedAt = hoursAgo(13)),
            )
        val trip = assertNotNull(PermanentListCycle.archiveEndedTrip(list, items, now, "user-a", ZoneOffset.UTC, Locale.UK))
        assertEquals(2, trip.clearedItemIds.size)
        assertEquals(setOf("Milk", "Eggs"), trip.archivedItems.map { it.name }.toSet())
        assertTrue(trip.archivedItems.all { it.isChecked })
        // Dated by the trip, not by when the app next opened.
        val day =
            DateTimeFormatter
                .ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(Locale.UK)
                .withZone(ZoneOffset.UTC)
                .format(hoursAgo(13))
        assertEquals("Weekly Shop · $day", trip.archive.name)
        assertEquals("Weekly Shop · 27 Oct 2026", trip.archive.name)
    }

    @Test
    fun `shared, non-permanent and untimed lists follow the rules`() {
        val permanent = ClearList(name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true)
        val old = listOf(item("Bread"), item("Milk", checked = true, checkedAt = hoursAgo(48)))
        assertNull(
            PermanentListCycle.archiveEndedTrip(permanent.copy(isSharedRemotely = true, sharedAccountScope = "alice"), old, now, "alice"),
        )
        assertNull(PermanentListCycle.archiveEndedTrip(permanent.copy(isPermanent = false), old, now, "alice"))
        // Check-offs from builds that didn't record a time count as long over.
        val legacy = listOf(item("Bread"), item("Tea", checked = true))
        assertEquals(1, PermanentListCycle.archiveEndedTrip(permanent, legacy, now, "alice")?.clearedItemIds?.size)
    }

    /**
     * iOS `ItemLinkTests.templatesAndArchivesKeepTheLink` (ItemLinkTests.swift:243-272): copies keep the item's web page
     * (`ListTemplates.copy`, ModelsList.swift:568-569), in a template saved from a list, a list started from it and a
     * trip's archive.
     */
    @Test
    fun `templates and archives keep the link`() {
        val kettle = "https://example.com/kettle"
        val list = ClearList(name = "Wedding gifts", emoji = "🎁", listType = ListType.GENERAL, isPermanent = true)
        val gift = ListItem(name = "Kettle", sortOrder = 0, link = kettle, isChecked = true, checkedAt = hoursAgo(1))
        val plain = ListItem(name = "Card", sortOrder = 1)

        assertEquals(kettle, PermanentListCycle.copyOf(gift).link)
        assertNull(PermanentListCycle.copyOf(plain).link)
        val (template, templateItems) = ListTemplates.saveAsTemplate(list, listOf(gift, plain), now)
        assertEquals(kettle, templateItems.first { it.name == "Kettle" }.link)
        val (_, started) = ListTemplates.startList(template, templateItems, now = now)
        assertEquals(kettle, started.first { it.name == "Kettle" }.link)
        assertNull(started.first { it.name == "Card" }.link)
        val archive = assertNotNull(PermanentListCycle.archiveTripAndClear(list, listOf(gift, plain), now, "account", now = now))
        assertEquals(kettle, archive.archivedItems.single { it.name == "Kettle" }.link)
    }
}
