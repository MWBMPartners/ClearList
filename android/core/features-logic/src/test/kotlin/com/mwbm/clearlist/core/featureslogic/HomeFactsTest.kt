package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** What V2's new Home cards are worked out from (iOS `HomeFeedTests`). */
class HomeFactsTest {
    private val now = Instant.parse("2026-12-23T10:00:00Z")

    @Test
    fun `a trip's cancel-by dates, progress and next step are collected, without what this account can't see`() {
        val trip = ClearList(name = "Rome", emoji = "✈️", layout = TripLayout.ITINERARY)
        val hidden =
            ClearList(
                name = "Theirs",
                layout = TripLayout.ITINERARY,
                parentListId = trip.id,
                rootListId = trip.id,
                isSharedRemotely = true,
                sharedAccountScope = "someone-else",
            )
        val items =
            mapOf(
                trip.id to
                    listOf(
                        ListItem(name = "Hotel", cancelByText = "2026-12-24 18:00 Europe/Rome assumed"),
                        ListItem(name = "Flights", isChecked = true, sortOrder = 1),
                    ),
                hidden.id to listOf(ListItem(name = "Secret", cancelByText = "2026-12-24 Europe/Rome")),
            )
        val fact = HomeFacts.trips(listOf(trip, hidden), items, ClearList.GUEST_SCOPE, now, ZoneOffset.UTC).single()
        assertEquals("", fact.startDay)
        assertEquals(listOf("Hotel"), fact.deadlines.map { it.name })
        assertEquals("2026-12-24 18:00 Europe/Rome assumed", fact.deadlines.single().cancelBy)
        assertEquals(1, fact.done)
        assertEquals(2, fact.total)
        assertEquals(
            emptyList(),
            HomeFacts.trips(listOf(trip, hidden), items, "another", now, ZoneOffset.UTC).flatMap { it.deadlines }.filter {
                it.name ==
                    "Secret"
            },
        )
    }

    @Test
    fun `meals and their unticked shopping are counted from the lists given`() {
        val shop = ClearList(name = "Shop")
        val unseen = ClearList(name = "Not mine")
        val plan = ClearList(name = "Week", projectType = "meal_plan")
        val link = "0f0f0f0f-0000-4000-8000-000000000001"

        fun bought(
            name: String,
            ticked: Boolean = false,
        ) = ListItem(
            name = name,
            isChecked = ticked,
            mealShoppingJson = MealShoppingRecord(key = name, name = name, amount = null, unit = null, link = link).encoded(),
        )
        val items =
            mapOf(
                plan.id to
                    listOf(
                        ListItem(name = "Curry", mealJson = PlannedMeal("2026-12-24", MealShopping.Slot.DINNER).encoded()),
                        ListItem(name = "Note"),
                    ),
                shop.id to listOf(bought("rice"), bought("peas", ticked = true)),
                unseen.id to listOf(bought("eggs")),
            )
        assertEquals(listOf("Curry"), HomeFacts.meals(listOf(plan), items).map { it.name })
        val links = mapOf(plan.id to listOf(java.util.UUID.fromString(link)))
        assertEquals(mapOf(plan.id.toString().lowercase() to 1), HomeFacts.mealShopping(listOf(plan), items, setOf(shop.id), links))
        assertEquals(emptyMap(), HomeFacts.mealShopping(emptyList(), items, setOf(shop.id), links))
    }

    @Test
    fun `a grocery list shows two running-low hints at most, less what was dismissed or it already has`() {
        val records =
            listOf("milk", "eggs", "bread").flatMap { name ->
                listOf(31L, 24L, 17L, 10L).map {
                    PurchaseRecord(
                        itemName = name,
                        quantity = 1.0,
                        unit = "each",
                        purchasedAt = now.minusSeconds(it * 86_400),
                        listName = "Shop",
                    )
                }
            }

        fun list(canAdd: Boolean = true) =
            WidgetListSnapshot(
                id = "g",
                name = "Shop",
                emoji = "",
                accentColorHex = "#000000",
                isPinned = false,
                items = emptyList(),
                canAdd = canAdd,
            )

        fun hints(
            prefs: HomeFeedPrefs = HomeFeedPrefs(),
            lists: List<WidgetListSnapshot> = listOf(list()),
            id: String = "G",
        ) = HomeFacts.runningLow(lists, id, records, prefs, now, ZoneOffset.UTC)
        val shown = hints()
        assertEquals(2, shown.size)
        val after = hints(HomeFeedPrefs().dismiss(shown.first(), now))
        assertEquals(false, shown.first().id in after.map { it.id })
        assertEquals(2, after.size)
        assertEquals(emptyList(), hints(HomeFeedPrefs().mute(HomeCardKind.LOW_STOCK)))
        assertEquals(emptyList(), hints(lists = listOf(list(canAdd = false))))
        assertEquals(emptyList(), hints(id = "other"))
    }

    @Test
    fun `only a card new to Needs attention is news, and never the first load`() {
        fun feed(vararg ids: String) =
            HomeFeed(listOf(HomeFeed.Block(HomeSection.ATTENTION, ids.map { HomeCard(it, HomeCardKind.OVERDUE, "1") }, 0)))
        val news = HomeNews()
        assertEquals(emptyList(), news.news(feed("a")))
        assertEquals(listOf("b"), news.news(feed("a", "b")).map { it.id })
        assertEquals(emptyList(), news.news(feed("b", "a")))
    }
}
