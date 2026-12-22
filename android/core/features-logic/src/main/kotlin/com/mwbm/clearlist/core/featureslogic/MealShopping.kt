package com.mwbm.clearlist.core.featureslogic

/**
 * A week of meals to one shopping proposal (ClearList V2 Phase 6, BRIEF §2.7): scaled, combined where [RecipeMath] can do
 * it exactly, each line saying which meals it is for. Nothing is changed here: every entry is a suggestion, and what a
 * person wrote or edited is never proposed for change or removal. A port of iOS `MealShopping`
 * (UtilitiesMealShopping.swift); the shared vectors are iOS's ClearlistTests/MealShoppingVectors.json.
 */
public object MealShopping {
    public const val MAX_MEALS: Int = 100

    /** In the order of the day. */
    public enum class Slot(
        public val id: String,
    ) {
        BREAKFAST("breakfast"),
        LUNCH("lunch"),
        DINNER("dinner"),
        SNACK("snack"),
        OTHER("other"),
    }

    /** [date] is "2026-12-26"; null [servings]: as the recipe is written. */
    public data class Meal(
        public val id: String,
        public val date: String,
        public val slot: Slot,
        public val document: RecipeDocument,
        public val servings: Int? = null,
    )

    /** An item on the chosen list: [userEdited] the person typed or changed it, [done] ticked off. */
    public data class Item(
        public val id: String,
        public val name: String,
        public val amount: RecipeMath.Amount?,
        public val unit: RecipeMath.Unit?,
        public val pack: RecipeMath.PackSize? = null,
        public val userEdited: Boolean = false,
        public val done: Boolean = false,
    )

    /** What this feature put on the list, saved by the app when an entry is accepted; [key] is the entry's. */
    public data class Added(
        public val itemId: String,
        public val key: String,
        public val name: String,
        public val amount: RecipeMath.Amount?,
        public val unit: RecipeMath.Unit?,
        public val pack: RecipeMath.PackSize? = null,
    )

    public enum class Kind(
        public val id: String,
    ) {
        /** Not on the list. */
        ADD("add"),

        /** On the list with what is needed: nothing to do. */
        ON_LIST("onList"),

        /** An item this feature added, untouched since, now needs another amount. */
        CHANGE("change"),

        /** A person's item with another amount: it stays, and what the meals need is shown beside it. */
        KEEP_EDITED("keepEdited"),

        /** An item this feature added that no meal needs now. */
        REMOVE("remove"),
    }

    /**
     * [amount] is what the meals need, null for [Kind.REMOVE] or when the recipes give none; [was] what the item has now,
     * when that differs; [meals] ids in date order; [removedBefore] added before and since taken off the list by someone, so
     * offer it unticked. [approximate]: part of the total rests on an assumed cup, pint or spoon.
     */
    public data class Entry(
        public val kind: Kind,
        public val itemId: String?,
        public val key: String,
        public val name: String,
        public val amount: RecipeMath.Amount? = null,
        public val unit: RecipeMath.Unit? = null,
        public val pack: RecipeMath.PackSize? = null,
        public val optional: Boolean = false,
        public val approximate: Boolean = false,
        public val was: RecipeMath.Amount? = null,
        public val wasUnit: RecipeMath.Unit? = null,
        public val meals: List<String> = emptyList(),
        public val removedBefore: Boolean = false,
    )

    /**
     * [entries]: the meals' lines in the order first needed, then removals. [unscaled]: meals used as written because
     * servings couldn't be worked out.
     */
    public data class Result(
        public val entries: List<Entry>,
        public val unscaled: List<String>,
    )

    /** Null for more than [MAX_MEALS]. */
    public fun propose(
        meals: List<Meal>,
        items: List<Item>,
        added: List<Added>,
        assumed: RecipeMath.Convention,
    ): Result? {
        if (meals.size > MAX_MEALS) return null
        val ordered =
            meals.sortedWith { a, b ->
                var order = RecipeJson.compareCodePoints(a.date, b.date)
                if (order == 0) order = a.slot.compareTo(b.slot)
                if (order == 0) order = RecipeJson.compareCodePoints(a.id, b.id)
                order
            }
        val sources = mutableListOf<RecipeMath.Source>()
        val unscaled = mutableListOf<String>()
        for (meal in ordered) {
            var short = false
            for (ingredient in meal.document.ingredients) {
                if (ingredient.name.isEmpty()) continue
                var read = ingredient.read
                val wanted = meal.servings
                if (wanted != null && meal.document.servings != wanted) {
                    val from = meal.document.servings
                    val scaled = from?.let { RecipeMath.scale(read, it.toLong(), wanted.toLong()) }
                    if (scaled != null) read = scaled else short = true
                }
                sources.add(RecipeMath.Source(meal.id, read))
            }
            if (short) unscaled.add(meal.id)
        }

        val records = added.sortedWith { a, b -> RecipeJson.compareCodePoints(a.itemId, b.itemId) }
        val byId = items.asReversed().associateBy { it.id }
        val featureItems = records.map { it.itemId }.toSet()
        val used = mutableSetOf<String>()
        val entries = mutableListOf<Entry>()

        fun untouched(
            item: Item,
            record: Added,
        ): Boolean =
            !item.userEdited &&
                !item.done &&
                item.name == record.name &&
                item.amount == record.amount &&
                item.unit == record.unit &&
                item.pack == record.pack

        for (line in RecipeMath.combine(sources, assumed)) {
            val mealIds = line.sources.map { it.recipe }.distinct()

            fun entry(
                kind: Kind,
                item: Item?,
                removedBefore: Boolean = false,
            ): Entry {
                val differs = item != null && (item.amount != line.amount || item.unit != line.unit)
                return Entry(
                    kind,
                    item?.id,
                    line.key,
                    line.name,
                    line.amount,
                    line.unit,
                    line.pack,
                    line.optional,
                    line.approximate,
                    was = if (differs) item.amount else null,
                    wasUnit = if (differs) item.unit else null,
                    meals = mealIds,
                    removedBefore = removedBefore,
                )
            }

            fun covers(item: Item) = item.amount == line.amount && item.unit == line.unit
            val mine = records.filter { it.key == line.key && it.itemId !in used }
            val record = mine.firstOrNull { it.itemId in byId }
            val recorded = record?.let { byId[it.itemId] }
            if (record != null && recorded != null) {
                used.add(recorded.id)
                val kind =
                    if (covers(recorded)) {
                        Kind.ON_LIST
                    } else if (untouched(recorded, record)) {
                        Kind.CHANGE
                    } else {
                        Kind.KEEP_EDITED
                    }
                entries.add(entry(kind, recorded))
                continue
            }
            // A person's own item of the same thing.
            val wanted = RecipeMath.itemKey(line.name, line.unit, line.amount != null, line.pack)
            val free = items.filter { it.id !in used && it.id !in featureItems }
            val name = RecipeMath.normalisedName(line.name)
            // Else the same name measured another way ("Rice" for 200 g of rice): it is on the list all the same.
            val own =
                free.firstOrNull { RecipeMath.itemKey(it.name, it.unit, it.amount != null, it.pack) == wanted }
                    ?: free.firstOrNull { RecipeMath.normalisedName(it.name) == name }
            if (own != null) {
                used.add(own.id)
                entries.add(entry(if (covers(own)) Kind.ON_LIST else Kind.KEEP_EDITED, own))
                continue
            }
            entries.add(entry(Kind.ADD, null, removedBefore = mine.isNotEmpty()))
        }

        for (record in records) {
            if (record.itemId in used) continue
            val item = byId[record.itemId] ?: continue
            if (!untouched(item, record)) continue
            used.add(item.id)
            entries.add(Entry(Kind.REMOVE, item.id, record.key, item.name, was = item.amount, wasUnit = item.unit))
        }
        return Result(entries, unscaled)
    }
}
