package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.model.NutritionCache
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.network.OpenFoodFacts
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.time.Instant
import java.util.UUID

/** Where nutrition rows live (Room on the device): at most one row per product key. */
public interface NutritionCacheStore {
    public suspend fun row(name: String): NutritionCache?

    public suspend fun rows(names: Set<String>): Map<String, NutritionCache>

    /** Swaps every row for [name] (an expired one, any a concurrent lookup wrote) for [fresh]. */
    public suspend fun replace(
        name: String,
        fresh: NutritionCache,
    )

    public suspend fun contains(id: UUID): Boolean

    public suspend fun deleteAll()
}

/**
 * Nutrition for a product key, from the cache when fresh (30 days) and Open
 * Food Facts otherwise (iOS `NutritionService`). An expired row stays until a
 * refetch succeeds: offline, stale figures beat none. A server error or an
 * unreadable reply is never cached as "no data".
 */
public class NutritionRepository(
    private val search: suspend (String) -> OffSearchResult,
    private val store: NutritionCacheStore,
    private val prefs: PreferenceStore,
    private val clock: () -> Instant = Instant::now,
) {
    public companion object {
        /** Bumped when cached rows must go. Version 2 drops rows from the v2 endpoint, which cached one product for every item. */
        public const val CACHE_VERSION: Int = 2
        public const val CACHE_VERSION_KEY: String = "clearlist.nutritionCacheVersion"

        /** Grams assumed per unit bought, for a receipt's calorie estimate. */
        public const val SERVING_GRAMS: Double = 200.0
    }

    /** The figures for [itemName], or null when there are none (or none could be fetched). */
    public suspend fun nutrition(itemName: String): NutritionCache? {
        val name = itemName.lowercase().trim()
        if (name.isEmpty()) return null
        purgeStaleCacheIfNeeded()
        val cached = store.row(name)
        if (cached != null && !cached.isExpired(clock())) return cached.takeUnless { it.isEmptyResult }

        suspend fun fallback(): NutritionCache? = cached?.takeIf { !it.isEmptyResult && store.contains(it.id) }

        // Open Food Facts gets the generic product name ("semi skimmed milk"), never the printed line ("TESCO FINEST SEMI SKIM 2L"),
        // as iOS does (GDPR sweep DEV-08). The cache stays keyed by the item name.
        return when (val result = search(ProductName.canonical(name).ifEmpty { name })) {
            OffSearchResult.Failed -> fallback()
            is OffSearchResult.Found -> {
                val fresh = OpenFoodFacts.cacheRow(result.products, name, clock())
                store.replace(name, fresh)
                fresh.takeUnless { it.isEmptyResult }
            }
        }
    }

    /** Cached rows for [names], for the analytics screen. */
    public suspend fun cachedEntries(names: Set<String>): Map<String, NutritionCache> {
        if (names.isEmpty()) return emptyMap()
        purgeStaleCacheIfNeeded()
        return store.rows(names)
    }

    /**
     * A receipt's estimated calories from its purchase lines (product key and
     * quantity): 200 g a unit. Null when no line has calorie figures.
     */
    public suspend fun receiptCalories(lines: List<Pair<String, Int>>): Double? {
        var total = 0.0
        var any = false
        for ((name, quantity) in lines) {
            if (name.isEmpty()) continue
            val entry = nutrition(name) ?: continue
            if (entry.caloriesPer100g == null) continue
            total += entry.plausibleCalories * SERVING_GRAMS / 100 * quantity
            any = true
        }
        return total.takeIf { any }
    }

    /** Deletes every cached row once per device when [CACHE_VERSION] changes. */
    public suspend fun purgeStaleCacheIfNeeded() {
        val stored = prefs.getString(CACHE_VERSION_KEY)?.toIntOrNull() ?: 0
        if (stored >= CACHE_VERSION) return
        store.deleteAll()
        prefs.putString(CACHE_VERSION_KEY, CACHE_VERSION.toString())
    }
}
