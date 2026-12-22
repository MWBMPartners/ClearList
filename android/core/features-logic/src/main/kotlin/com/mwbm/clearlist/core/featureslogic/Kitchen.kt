package com.mwbm.clearlist.core.featureslogic

// What recipes and the week's plan can tell from the person's own lists and receipts (ClearList V2 Phase 6, BRIEF §2.7): what is
// probably at home, which other recipes use more of something bought, what the ingredients cost last time, and which step a
// cooking control means (iOS `UtilitiesKitchen.swift`). All of it is a hint: nothing here changes a list.
// `ios/ClearlistTests/KitchenVectors.json` holds the cases both apps run (`KitchenVectorsTest`). Pure: no clock. Days are
// yyyy-MM-dd; money is in minor units. The sentences around these are the screens' strings.

public object Kitchen {
    /** Bought within this many days counts as recent. */
    public const val RECENT_DAYS: Int = 7

    /** A staple is bought on at least this many days, at a median gap no longer than [STAPLE_GAP]. */
    public const val STAPLE_TIMES: Int = 4
    public const val STAPLE_GAP: Int = 30
    public const val WINDOW_DAYS: Int = 180
    public const val REUSE_LIMIT: Int = 3
    private const val MAX_MINOR = 1_000_000_000L

    /** Never worth a price, a hint or a suggestion. */
    public val FREE: Set<String> = setOf("water")

    /** Too common to say one recipe uses up what another bought. */
    public val EVERYDAY: Set<String> =
        setOf("water", "salt", "pepper", "black pepper", "salt and pepper", "sugar", "oil", "olive oil", "vegetable oil", "sunflower oil")

    public fun key(name: String): String = RecipeMath.normalisedName(name)

    /** Each name once, as first written, by [key]. */
    private fun distinct(
        names: List<String>,
        without: Set<String>,
    ): List<Pair<String, String>> {
        val seen = HashSet<String>()
        return names.mapNotNull { name ->
            val key = key(name)
            if (key.isEmpty() || key in without || !seen.add(key)) null else key to name
        }
    }

    // Probably at home

    public data class Bought(
        val name: String,
        val day: String,
    )

    public data class Hint(
        val kind: Kind,
        /** Days since it was last bought. */
        val days: Int,
    ) {
        public enum class Kind { RECENT, STAPLE }
    }

    /** "today", "yesterday", "3 days ago". */
    public fun ago(days: Int): String =
        when {
            days < 1 -> "today"
            days == 1 -> "yesterday"
            else -> "$days days ago"
        }

    /** By ingredient key: the distinct days each was bought in the window, oldest first. */
    private fun days(
        bought: List<Bought>,
        today: String,
    ): Map<String, List<String>> {
        val result = HashMap<String, MutableSet<String>>()
        for (purchase in bought) {
            val age = HomeDays.between(purchase.day, today) ?: continue
            if (age !in 0..WINDOW_DAYS) continue
            result.getOrPut(key(purchase.name)) { HashSet() }.add(purchase.day)
        }
        return result.mapValues { it.value.sorted() }
    }

    /** By ingredient key. Recent wins; a staple is only said while the next shop for it isn't due. */
    public fun atHome(
        ingredients: List<String>,
        bought: List<Bought>,
        today: String,
    ): Map<String, Hint> {
        val history = days(bought, today)
        val result = LinkedHashMap<String, Hint>()
        for ((key, _) in distinct(ingredients, FREE)) {
            val days = history[key] ?: continue
            val since = HomeDays.between(days.last(), today) ?: continue
            if (since <= RECENT_DAYS) {
                result[key] = Hint(Hint.Kind.RECENT, since)
            } else if (days.size >= STAPLE_TIMES) {
                val gaps = days.zipWithNext().mapNotNull { (a, b) -> HomeDays.between(a, b) }.sorted()
                val middle = gaps[(gaps.size - 1) / 2]
                if (middle <= STAPLE_GAP && since < middle) result[key] = Hint(Hint.Kind.STAPLE, since)
            }
        }
        return result
    }

    // Using up what was bought

    public data class Dish(
        val id: String,
        val name: String,
        val ingredients: List<String>,
        /** On this week's plan. */
        val planned: Boolean = false,
    )

    public data class Reuse(
        val id: String,
        val name: String,
        val planned: Boolean,
        /** The shared ingredients, as the base writes them, the most recently bought first. */
        val shared: List<String>,
        /** Days since the first of [shared] was bought. */
        val days: Int,
    )

    /** "a", "a and b", "a, b and c" (iOS's en_GB list). */
    public fun andList(names: List<String>): String =
        if (names.size < 2) names.joinToString("") else names.dropLast(1).joinToString(", ") + " and " + names.last()

    private data class Recent(
        val key: String,
        val name: String,
        val days: Int,
    )

    /**
     * Other recipes that use something in [base] bought in the last [RECENT_DAYS]: planned ones first, then those sharing
     * the most, then by name. A candidate with the id in [excluding] is the base itself.
     */
    public fun reuse(
        base: List<String>,
        candidates: List<Dish>,
        excluding: Set<String>,
        bought: List<Bought>,
        today: String,
    ): List<Reuse> {
        val history = days(bought, today)
        val recent =
            distinct(base, EVERYDAY)
                .mapNotNull { (key, name) ->
                    val last = history[key]?.lastOrNull() ?: return@mapNotNull null
                    val since = HomeDays.between(last, today)?.takeIf { it <= RECENT_DAYS } ?: return@mapNotNull null
                    Recent(key, name, since)
                }.sortedWith(compareBy({ it.days }, { it.key }))
        val seen = HashSet(excluding)
        return candidates
            .mapNotNull { dish ->
                if (!seen.add(dish.id)) return@mapNotNull null
                val keys = dish.ingredients.mapTo(HashSet()) { key(it) }
                val shared = recent.filter { it.key in keys }
                val first = shared.firstOrNull() ?: return@mapNotNull null
                Reuse(dish.id, dish.name, dish.planned, shared.map { it.name }, first.days)
            }.sortedWith(compareByDescending<Reuse> { it.planned }.thenByDescending { it.shared.size }.thenBy { it.name }.thenBy { it.id })
            .take(REUSE_LIMIT)
    }

    // Price

    /** One receipt line: what one of it cost. */
    public data class Price(
        val name: String,
        val minor: Long,
        val currency: String,
        val day: String,
    )

    public data class Estimate(
        /** One of each priced ingredient, as last paid. */
        val minor: Long,
        val currency: String,
        val priced: Int,
        val of: Int,
        /** The age of the oldest price used. */
        val oldestDays: Int,
    )

    private data class Usable(
        val key: String,
        val price: Price,
        val age: Int,
    )

    /**
     * From the person's receipts only, in one currency: [preferred] when any ingredient has a price in it, else the currency
     * of the newest price. Null when no ingredient has a price: none is ever made up.
     */
    public fun estimate(
        ingredients: List<String>,
        prices: List<Price>,
        preferred: String,
        today: String,
    ): Estimate? {
        val wanted = distinct(ingredients, FREE)
        val keys = wanted.mapTo(HashSet()) { it.first }
        val usable =
            prices.mapNotNull { price ->
                val key = key(price.name)
                if (key !in keys || price.minor <= 0 || price.minor > MAX_MINOR) return@mapNotNull null
                val age = HomeDays.between(price.day, today)?.takeIf { it >= 0 } ?: return@mapNotNull null
                Usable(key, price, age)
            }
        val newest = usable.minWithOrNull(compareBy({ it.age }, { it.price.currency })) ?: return null
        val currency = if (usable.any { it.price.currency == preferred }) preferred else newest.price.currency
        // The newest of each; on one day, the cheaper.
        val latest =
            usable
                .filter { it.price.currency == currency }
                .groupBy { it.key }
                .map { entry -> entry.value.minWith(compareBy({ it.age }, { it.price.minor })) }
        return Estimate(latest.sumOf { it.price.minor }, currency, latest.size, wanted.size, latest.maxOfOrNull { it.age } ?: 0)
    }

    /** "today", "yesterday", "9 days ago", "3 weeks ago", "4 months ago". */
    public fun age(days: Int): String =
        when {
            days < 1 -> "today"
            days == 1 -> "yesterday"
            days < 14 -> "$days days ago"
            days < 60 -> "${days / 7} weeks ago"
            else -> "${days / 30} months ago"
        }
}

// Cooking controls

/** Which step "pause", "resume" or "done" means, from a notification's button. */
public object CookControl {
    public enum class Action(
        public val raw: String,
    ) {
        PAUSE("pause"),
        RESUME("resume"),
        DONE("done"),
        ;

        public val kind: CookPlan.EventKind
            get() =
                when (this) {
                    PAUSE -> CookPlan.EventKind.PAUSED
                    RESUME -> CookPlan.EventKind.RESUMED
                    DONE -> CookPlan.EventKind.FINISHED
                }

        public companion object {
            public fun fromRaw(raw: String?): Action? = entries.firstOrNull { it.raw == raw }
        }
    }

    /**
     * The [named] step when the action would change it; else the one in hand ([focus]); else the first it fits. A step not
     * yet started is only marked done when it is the one in hand. Null: nothing to do, and nothing is guessed.
     */
    public fun step(
        action: Action,
        statuses: List<Pair<String, CookPlan.Status>>,
        focus: String?,
        named: String? = null,
    ): String? {
        fun fits(
            status: CookPlan.Status,
            inHand: Boolean,
        ): Boolean =
            when (action) {
                Action.PAUSE -> status == CookPlan.Status.RUNNING
                Action.RESUME -> status == CookPlan.Status.PAUSED
                Action.DONE ->
                    status == CookPlan.Status.RUNNING || status == CookPlan.Status.PAUSED || (inHand && status == CookPlan.Status.READY)
            }
        // A named step is never swapped for another.
        if (named != null) return statuses.firstOrNull { it.first == named && fits(it.second, inHand = true) }?.first
        if (statuses.firstOrNull { it.first == focus }?.let { fits(it.second, inHand = true) } == true) return focus
        return statuses.firstOrNull { fits(it.second, inHand = false) }?.first
    }
}
