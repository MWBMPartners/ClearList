package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.Recipe
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** How the stored rows become Home's facts (iOS `HomeFactsCollector`, ServicesHomeFeed.swift). Nothing is sent anywhere. */
public object HomeFacts {
    /** How far back a shopping habit is read. */
    public val STOCK_WINDOW: Duration = Duration.ofDays(180)

    /**
     * The account's live trips with their days, what is left to pack, and the plans on days still to come that overlap.
     * [lists] are each trip's root and stops, [items] their plans by list; [fallback] is the zone a trip without a place
     * reads in.
     */
    public fun trips(
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        accountScope: String,
        now: Instant,
        fallback: ZoneId,
    ): List<HomeTripFact> {
        // A stop or checklist this account can't see never counts, even under one of its trips.
        val all = lists.distinctBy { it.id }.filter { it.isVisible(accountScope) }
        val roots =
            all.filter { it.isItinerary && it.parentListId == null && !it.isArchived && !it.isTemplate }
        return roots.mapNotNull { root ->
            val days = TripTree.tripDays(root.id, all, fallback)
            val trip = TripHubFacts(root, all, items, fallback)
            val deadlines = deadlines(trip)
            // A trip with no days yet still has a booking to cancel by.
            if (days.isEmpty() && deadlines.isEmpty()) return@mapNotNull null
            val plans = trip.lists.flatMap(trip::plans).filter { !it.isCrossedOut }
            val step = TripHub.make(trip.input(now)).next
            HomeTripFact(
                id = root.id.toString().lowercase(),
                name = root.name,
                emoji = root.emoji,
                accentColorHex = root.accentColorHex,
                startDay = days.firstOrNull().orEmpty(),
                endDay = days.lastOrNull().orEmpty(),
                zoneID = trip.zone(root).id,
                unpacked = trip.packing?.left ?: 0,
                clashes = trip.clashes(now),
                deadlines = deadlines,
                done = plans.count { it.isChecked },
                total = plans.size,
                step =
                    step?.let { next ->
                        HomeTripFact.Step(next.kind, plans.firstOrNull { it.id.toString().lowercase() == next.planID }?.name)
                    },
            )
        }
    }

    private fun deadlines(trip: TripHubFacts): List<HomeTripFact.Deadline> =
        trip.lists.flatMap { list ->
            trip.plans(list).filter { it.isOpen }.mapNotNull { item ->
                StoredCancelBy.parse(item.cancelByText)?.let { by ->
                    HomeTripFact.Deadline(
                        planID = item.id.toString().lowercase(),
                        name = item.name,
                        stopID = list.id.toString().lowercase(),
                        cancelBy = by.text,
                        day = item.dayDate,
                    )
                }
            }
        }

    /** The most hints a grocery list's own screen shows. */
    public const val RUNNING_LOW_LIMIT: Int = 2

    /**
     * The hints on a grocery list's own screen: Home's estimate and Home's dismissals. [lists] are the ones Home reads, so a
     * list that isn't among them, or can't be added to, has none.
     */
    public fun runningLow(
        lists: List<WidgetListSnapshot>,
        listID: String,
        records: List<PurchaseRecord>,
        prefs: HomeFeedPrefs,
        now: Instant,
        zone: ZoneId,
    ): List<HomeCard> {
        val facts =
            HomeFeedFacts(
                lists = lists,
                groceryID = lists.firstOrNull { it.id.equals(listID, ignoreCase = true) }?.id,
                stock = stock(records, now),
            )
        return HomeFeed.runningLow(facts, now, zone).filterNot { prefs.hides(it, now) }.take(RUNNING_LOW_LIMIT)
    }

    /**
     * The saved recipes cooked before (iOS `cookedRecipes`): by this device's own log, or a ticked meal of the same name on a
     * past day.
     */
    public fun cookedRecipes(
        meals: List<HomeMealFact>,
        recipes: List<Recipe>,
        log: Map<String, Instant>,
        now: Instant,
        zone: ZoneId,
    ): List<HomeRecipeFact> {
        val last = HashMap(log)
        val today = HomeDays.text(now, zone)
        for (meal in meals) {
            if (!meal.isDone || meal.date > today) continue
            // Noon, so the day is the same day here.
            val date =
                MealWeek
                    .date(meal.date)
                    ?.atTime(12, 0)
                    ?.atZone(zone)
                    ?.toInstant() ?: continue
            val key = StockEstimate.key(meal.name)
            last[key] = maxOf(last[key] ?: date, date)
        }
        return recipes
            .mapNotNull { recipe -> last[StockEstimate.key(recipe.name)]?.let { HomeRecipeFact(recipe.id.toString(), recipe.name, it) } }
            .sortedBy { it.id }
    }

    /** The meals on [plans] (meal plan projects the account sees), crossed-out ones left out. */
    public fun meals(
        plans: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
    ): List<HomeMealFact> =
        plans.flatMap { plan ->
            items[plan.id].orEmpty().distinctBy { it.id }.filter { !it.isCrossedOut }.mapNotNull { item ->
                item.meal?.let { meal ->
                    HomeMealFact(
                        listID = plan.id.toString(),
                        itemID = item.id.toString(),
                        name = item.name,
                        date = meal.date,
                        slot = meal.slot.ordinal,
                        isDone = item.isChecked,
                    )
                }
            }
        }

    /**
     * Unticked items each plan put on a list this account can see, told by the plan's link on them
     * ([MealShoppingRecord.link]). [visible] are those lists' ids; [serverLinks] the open links of shared plans, known only
     * once a plan's page has been opened this run: until then it has no count, and Home says nothing.
     */
    public fun mealShopping(
        plans: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        visible: Set<UUID>,
        serverLinks: Map<UUID, List<UUID>> = emptyMap(),
    ): Map<String, Int> {
        val planOfLink = HashMap<String, String>()
        for (plan in plans) {
            val ids =
                plan.projectLinks.filter { it.kind == LocalProjectLink.Kind.LIST }.map { it.id } + serverLinks[plan.id].orEmpty()
            for (id in ids) planOfLink[id.toString().lowercase()] = plan.id.toString().lowercase()
        }
        return visible
            .flatMap { items[it].orEmpty() }
            .filter { it.isOpen }
            .mapNotNull { item -> item.mealShopping?.let { planOfLink[it.link] } }
            .groupingBy { it }
            .eachCount()
    }

    /**
     * What was ticked off in the last [STOCK_WINDOW], by name, for those ticked [atLeast] times: often enough to judge,
     * unless names that mean one thing are counted together afterwards ([AtHome]).
     */
    public fun stock(
        records: List<PurchaseRecord>,
        now: Instant,
        atLeast: Int = StockEstimate.MIN_DAYS,
    ): List<HomeStockFact> {
        val cutoff = now - STOCK_WINDOW
        return records
            .filter { it.purchasedAt >= cutoff && it.listName != null && it.itemName.isNotEmpty() }
            .groupBy { it.itemName }
            .filterValues { it.size >= atLeast }
            .map { (name, bought) ->
                HomeStockFact(
                    name = name,
                    emoji = bought.firstNotNullOfOrNull { record -> record.emoji?.takeIf { it.isNotEmpty() } }.orEmpty(),
                    purchases = bought.map { it.purchasedAt },
                )
            }.sortedBy { it.name }
    }
}
