package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.AtHome
import com.mwbm.clearlist.core.featureslogic.HomeFacts
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.model.ProjectType
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.pow
import kotlin.math.round

/** What [Kitchen] works from, read once (iOS `KitchenFacts`). */
public data class KitchenFacts(
    val today: String,
    val bought: List<Kitchen.Bought> = emptyList(),
    val prices: List<Kitchen.Price> = emptyList(),
    /** Settings ▸ Currency. */
    val currency: String,
) {
    public fun atHome(ingredients: List<String>): Map<String, Kitchen.Hint> = Kitchen.atHome(ingredients, bought, today)

    public fun estimate(ingredients: List<String>): Kitchen.Estimate? = Kitchen.estimate(ingredients, prices, currency, today)

    public fun reuse(
        base: List<String>,
        candidates: List<Kitchen.Dish>,
        excluding: Set<String>,
    ): List<Kitchen.Reuse> = Kitchen.reuse(base, candidates, excluding, bought, today)
}

/**
 * Gathers what [Kitchen] works from (iOS ServicesKitchen.swift): what was ticked off or on a receipt, receipt prices, and
 * the saved recipes. All on this device; nothing is sent anywhere.
 */
public class KitchenSource(
    private val purchases: PurchaseHistoryStore,
    private val receipts: AnalyticsStore,
    private val store: ListStore,
    private val engine: SharedListSyncEngine,
    private val currency: () -> String,
    private val clock: Clock,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val firstDay: () -> DayOfWeek = { WeekFields.of(Locale.getDefault()).firstDayOfWeek },
) {
    private fun day(at: Instant): String = MealWeek.day(at.atZone(zone()).toLocalDate())

    public suspend fun facts(): KitchenFacts {
        val now = clock.instant()
        val cutoff = now.minusSeconds(Kitchen.WINDOW_DAYS * SECONDS_A_DAY)
        val bought =
            purchases
                .all()
                .filter { it.purchasedAt >= cutoff }
                .mapTo(mutableListOf()) { Kitchen.Bought(it.itemName, day(it.purchasedAt)) }
        val prices = mutableListOf<Kitchen.Price>()
        for (receipt in receipts.receipts().first()) {
            val day = day(receipt.receiptDate)
            val scale = 10.0.pow(MinorUnits.exponent(receipt.currency))
            for (item in receipt.items) {
                bought += Kitchen.Bought(item.normalizedName, day)
                // Receipts keep prices as Doubles; minor units from here on.
                val minor = round(item.unitPrice * scale)
                if (minor.isFinite() && minor > 0 && minor <= MAX_MINOR) {
                    prices += Kitchen.Price(item.normalizedName, minor.toLong(), receipt.currency, day)
                }
            }
        }
        return KitchenFacts(day(now), bought, prices, currency())
    }

    /** What is probably at home, from what was ticked off and what the person noted (iOS `AtHome.page(in:)`). */
    public suspend fun home(noted: List<Pantry.Entry>): AtHome.Page {
        val now = clock.instant()
        return AtHome.page(HomeFacts.stock(purchases.all(), now, atLeast = 1), noted, now, zone())
    }

    /** The saved recipes; [planned] are those on this week's plan. */
    public suspend fun savedDishes(
        scope: String,
        planned: Set<UUID>,
    ): List<Kitchen.Dish> =
        store.recipes(scope).first().mapNotNull { recipe ->
            recipe.document?.let { document ->
                Kitchen.Dish(recipe.id.toString(), recipe.name, document.ingredients.map { it.name }, recipe.id in planned)
            }
        }

    /** The recipes on any meal plan for this week. */
    public suspend fun plannedRecipes(scope: String): Set<UUID> {
        val week = MealWeek.days(clock.instant().atZone(zone()).toLocalDate(), firstDay()).toSet()
        val plans =
            store.activeLists(scope).first().filter { it.isProject && it.projectKind == ProjectType.MEAL_PLAN }
        if (plans.isEmpty()) return emptySet()
        val items = store.visibleItems(scope).first()
        val recipes = store.recipes(scope).first().associateBy { it.id }
        return plans.flatMapTo(HashSet()) { plan ->
            val server = MealPlanner.Server(engine.projectLinks.links.value[plan.id])
            MealPlanner
                .meals(items[plan.key].orEmpty())
                .filter { it.meal.date in week }
                .mapNotNull { (MealPlanner.source(plan, it.meal, server, recipes) as? MealPlanner.Source.Mine)?.recipe?.id }
        }
    }

    private companion object {
        const val SECONDS_A_DAY = 86_400L
        const val MAX_MINOR = 1_000_000_000.0
    }
}
