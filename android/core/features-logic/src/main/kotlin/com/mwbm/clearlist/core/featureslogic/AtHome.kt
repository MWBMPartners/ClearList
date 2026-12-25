package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId

/**
 * What a person probably still has at home, worked out from how often they tick things off their grocery lists (iOS
 * `AtHome`, UtilitiesAtHome.swift). It uses the same habit as "may be running low" ([StockEstimate]). An estimate, never a
 * count: it shows only once enough things have a habit, says why, and what the person notes themselves comes first. The
 * shared cases are iOS's ClearlistTests/AtHomeVectors.json. Pure: no clock.
 */
public object AtHome {
    /** This many things need a habit before anything is said. */
    public const val MIN_THINGS: Int = 5

    public data class Thing(
        /** As last bought, lowercased. */
        val name: String,
        val emoji: String = "",
        val level: Level,
        val elapsedDays: Int,
        val typicalDays: Int,
        /** yyyy-MM-dd of the last time. */
        val lastDay: String,
    ) {
        public enum class Level { ENOUGH, LOW }

        val id: String get() = Kitchen.key(name)

        /** How much of the usual gap is still to come, 0 to 100. */
        val left: Int get() = maxOf(0, 100 - elapsedDays * 100 / typicalDays)

        val text: String get() = "Bought ${Kitchen.ago(elapsedDays)}, usually lasts $typicalDays days"
    }

    /** What the page shows. Nothing is in both lists. */
    public data class Page(
        val things: List<Thing> = emptyList(),
        val noted: List<Pantry.Entry> = emptyList(),
        /** Enough habits to say anything about what is at home. */
        val isReady: Boolean = false,
    ) {
        val enough: List<Thing> get() = things.filter { it.level == Thing.Level.ENOUGH }
        val low: List<Thing> get() = things.filter { it.level == Thing.Level.LOW }

        /** Whether there is a page to open at all. */
        val isShown: Boolean get() = isReady || noted.isNotEmpty()
    }

    /** [stock] is every name ticked off, with its times; names that mean one ingredient ("egg", "eggs") count together. */
    public fun page(
        stock: List<HomeStockFact>,
        entries: List<Pantry.Entry>,
        now: Instant,
        zone: ZoneId,
    ): Page {
        val habits = LinkedHashMap<String, Thing>()
        for ((key, facts) in stock.groupBy { Kitchen.key(it.name) }) {
            if (key.isEmpty() || key in Kitchen.FREE) continue
            val estimate = StockEstimate.make(facts.flatMap { it.purchases }, now, zone) ?: continue
            if (!estimate.isSteady || estimate.typicalDays !in StockEstimate.TYPICAL_RANGE) continue
            if (estimate.elapsedDays > estimate.typicalDays * 3) continue
            val latest =
                facts.maxWith(
                    compareBy<HomeStockFact> { it.purchases.maxOrNull() ?: Instant.MIN }.thenByDescending { it.name },
                )
            // The last quarter of the usual gap is running low.
            val level = if (estimate.elapsedDays * 4 < estimate.typicalDays * 3) Thing.Level.ENOUGH else Thing.Level.LOW
            habits[key] = Thing(latest.name, latest.emoji, level, estimate.elapsedDays, estimate.typicalDays, estimate.lastDay)
        }
        val isReady = habits.size >= MIN_THINGS
        // What the person last said about something holds until they next buy it.
        val said = entries.groupBy({ Kitchen.key(it.name) }, { it.day }).mapValues { it.value.max() }
        val things =
            if (!isReady) {
                emptyList()
            } else {
                habits
                    .filter { (key, thing) -> said[key]?.let { it < thing.lastDay } ?: true }
                    .values
                    .sortedWith(
                        Comparator { a, b -> if (a.left != b.left) b.left - a.left else Pantry.utf8Order(a.name, b.name) },
                    )
            }
        val shown = things.mapTo(HashSet()) { it.id }
        val noted = Pantry.sorted(entries).filter { !it.gone && Kitchen.key(it.name) !in shown }
        return Page(things, noted, isReady)
    }

    // Shopping for a recipe

    /**
     * By ingredient key, why the person likely has enough of each of [names]: what they noted lately, else the habit.
     * Empty until the estimate is ready, except for what they noted.
     */
    public fun enough(
        names: List<String>,
        page: Page,
        today: String,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val things = page.enough.associateBy { it.id }
        val noted = Pantry.have(names, page.noted, today)
        for (key in names.map(Kitchen::key).filter { it.isNotEmpty() }) {
            val entry = noted[key]
            if (entry != null) {
                if (!Pantry.isOld(entry, today)) result[key] = Pantry.detail(entry, today)
            } else {
                things[key]?.let { result[key] = it.text }
            }
        }
        return result
    }

    /** How many of a recipe's ingredients there are to buy; null until the estimate is ready. */
    public fun toBuy(
        names: List<String>,
        page: Page,
        today: String,
    ): Int? {
        if (!page.isReady) return null
        val keys = names.mapTo(HashSet()) { Kitchen.key(it) } - Kitchen.FREE - ""
        return if (keys.isEmpty()) null else (keys - enough(names, page, today).keys).size
    }

    /** Beside a recipe. */
    public fun summary(toBuy: Int): String =
        when (toBuy) {
            0 -> "You likely have everything"
            1 -> "1 thing to buy"
            else -> "$toBuy things to buy"
        }
}
