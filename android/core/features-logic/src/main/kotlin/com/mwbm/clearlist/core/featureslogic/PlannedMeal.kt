package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.int
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.obj
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.string
import com.mwbm.clearlist.core.model.ListItem

// The two values ClearList V2 Phase 6 keeps on a list item, each one JSON text that merges whole
// (docs/clearlist-v2/ARCHITECTURE.md A6; docs/API_CONTRACT.md §16.1). Every member of the list can read both, so they hold a
// project link's id, never a recipe's or a list's: only the link's own rule says who may know what it points to. Fields a
// later version adds survive being saved here. A port of iOS UtilitiesPlannedMeal.swift; the shared vectors are in iOS's
// ClearlistTests/MealShoppingVectors.json (MealShoppingVectorsTest).

/** On an item of a meal plan: the day, the slot, the servings and which of the plan's links is its recipe. */
@ConsistentCopyVisibility
public data class PlannedMeal private constructor(
    /** The plan's local day, "2026-12-26". */
    public val date: String,
    /** As written: a later version's slot reads as [MealShopping.Slot.OTHER] and is written back unless it is changed. */
    private val slotId: String,
    /** Null: as the recipe is written. */
    public val servings: Int?,
    /** The project link to the recipe (lowercase). Null: a meal with no recipe, which the item's name says. */
    public val link: String?,
    private val extra: Map<String, RecipeJson>,
) {
    public constructor(date: String, slot: MealShopping.Slot, servings: Int? = null, link: String? = null) :
        this(date, slot.id, servings, link?.lowercase(), emptyMap())

    public val slot: MealShopping.Slot get() = MealShopping.Slot.entries.firstOrNull { it.id == slotId } ?: MealShopping.Slot.OTHER

    /** This meal with other choices; a field this version doesn't know is kept. */
    public fun changed(
        date: String = this.date,
        slot: MealShopping.Slot = this.slot,
        servings: Int? = this.servings,
        link: String? = this.link,
    ): PlannedMeal =
        copy(
            date = date,
            slotId = if (slot == this.slot) slotId else slot.id,
            servings = servings,
            link = link?.lowercase(),
        )

    /** The value to store, the same bytes on both platforms. Null when something is out of bounds. */
    public fun encoded(): String? {
        if (!isValid) return null
        val known = obj("date" to string(date), "slot" to string(slotId), "servings" to servings?.let(::int), "link" to string(link))
        return ServerBounds.stored(RecipeJson.Obj(extra + known.members).text, ServerBounds.MEAL_LENGTH)
    }

    private val isValid: Boolean
        get() =
            ServerBounds.dayDate(date) != null &&
                slotId.isNotEmpty() &&
                RecipeDocument.fits(slotId, MAX_SLOT) &&
                (servings == null || servings in 1..RecipeMath.MAX_SERVINGS.toInt()) &&
                (link == null || isId(link))

    public companion object {
        private const val MAX_SLOT = 40
        private val KNOWN = setOf("date", "slot", "servings", "link")

        /** Null for what this version can't read: the item is then shown by its name, and the text is left as it is. */
        public fun decode(text: String): PlannedMeal? {
            val root = storedObject(text, ServerBounds.MEAL_LENGTH) ?: return null
            val servings = root["servings"]?.let { it.longValue?.takeIf { n -> n in 1..RecipeMath.MAX_SERVINGS } ?: return null }
            return PlannedMeal(
                date = root["date"]?.stringValue ?: return null,
                slotId = root["slot"]?.stringValue ?: return null,
                servings = servings?.toInt(),
                link = root["link"]?.let { it.stringValue?.lowercase() ?: return null },
                extra = root.members - KNOWN,
            ).takeIf { it.isValid }
        }
    }
}

/**
 * On a shopping list's item: what a meal plan put there, so a changed plan can tell its own untouched line from one a person
 * edited. [key] is the entry's; the rest is what the item was given.
 */
@ConsistentCopyVisibility
public data class MealShoppingRecord private constructor(
    public val key: String,
    public val name: String,
    public val amount: RecipeMath.Amount?,
    public val unit: RecipeMath.Unit?,
    public val pack: RecipeMath.PackSize?,
    /** The plan's link to this shopping list (lowercase): another plan's additions are not this one's to change. */
    public val link: String,
    private val extra: Map<String, RecipeJson>,
) {
    public constructor(
        key: String,
        name: String,
        amount: RecipeMath.Amount?,
        unit: RecipeMath.Unit?,
        pack: RecipeMath.PackSize? = null,
        link: String,
    ) : this(key, name, amount, unit, pack, link.lowercase(), emptyMap())

    /** The same record under another link id, or for the name the item was given; a field this version doesn't know is kept. */
    public fun changed(
        name: String = this.name,
        link: String = this.link,
    ): MealShoppingRecord = copy(name = name, link = link.lowercase())

    /** For [MealShopping.propose]. */
    public fun added(itemId: String): MealShopping.Added = MealShopping.Added(itemId, key, name, amount, unit, pack)

    /** The value to store, the same bytes on both platforms. Null when something is out of bounds. */
    public fun encoded(): String? {
        if (!isValid) return null
        val known =
            obj(
                "key" to string(key),
                "name" to string(name),
                "amount" to string(amount?.text),
                "unit" to string(unit?.id),
                "pack" to pack?.let { obj("amount" to string(it.amount.text), "unit" to string(it.unit.id)) },
                "link" to string(link),
            )
        return ServerBounds.stored(RecipeJson.Obj(extra + known.members).text, ServerBounds.MEAL_SHOPPING_LENGTH)
    }

    private val isValid: Boolean get() = key.isNotEmpty() && name.isNotEmpty() && isId(link)

    public companion object {
        private val KNOWN = setOf("key", "name", "amount", "unit", "pack", "link")

        /** Null for what this version can't read: the item is then a person's own, never proposed for change or removal. */
        public fun decode(text: String): MealShoppingRecord? {
            val root = storedObject(text, ServerBounds.MEAL_SHOPPING_LENGTH) ?: return null
            return MealShoppingRecord(
                key = root["key"]?.stringValue ?: return null,
                name = root["name"]?.stringValue ?: return null,
                amount = root["amount"]?.let { it.stringValue?.let(RecipeDocument::amount) ?: return null },
                unit = root["unit"]?.let { unit(it) ?: return null },
                pack = root["pack"]?.let { pack(it as? RecipeJson.Obj) ?: return null },
                link = root["link"]?.stringValue?.lowercase() ?: return null,
                extra = root.members - KNOWN,
            ).takeIf { it.isValid }
        }

        private fun unit(value: RecipeJson?): RecipeMath.Unit? = RecipeMath.Unit.entries.firstOrNull { it.id == value?.stringValue }

        private fun pack(value: RecipeJson.Obj?): RecipeMath.PackSize? {
            val amount = value?.get("amount")?.stringValue?.let(RecipeDocument::amount) ?: return null
            if (amount.low != amount.high) return null
            return RecipeMath.PackSize(amount.low, unit(value["unit"]) ?: return null)
        }
    }
}

/** The meal planned on this item. Null for none, or for one this version can't read (the item's name still says it). */
public val ListItem.meal: PlannedMeal? get() = mealJson?.let(PlannedMeal::decode)

/** This item with [meal], or with it taken away; null when it is out of bounds. */
public fun ListItem.withMeal(meal: PlannedMeal?): ListItem? {
    val text = if (meal == null) "" else meal.encoded() ?: return null
    return if (text == mealJson.orEmpty()) this else copy(mealJson = text)
}

/** What a meal plan put on this item, for [MealShopping.propose]. */
public val ListItem.mealShopping: MealShoppingRecord? get() = mealShoppingJson?.let(MealShoppingRecord::decode)

/** This item with [record], or with it forgotten; null when it is out of bounds. */
public fun ListItem.withMealShopping(record: MealShoppingRecord?): ListItem? {
    val text = if (record == null) "" else record.encoded() ?: return null
    return if (text == mealShoppingJson.orEmpty()) this else copy(mealShoppingJson = text)
}

private const val MAX_BYTES_PER_SCALAR = 4
private val ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** A lowercase uuid. */
private fun isId(text: String): Boolean = ID.matches(text)

private fun storedObject(
    text: String,
    limit: Int,
): RecipeJson.Obj? = ServerBounds.stored(text, limit)?.let { RecipeJson.parse(it, MAX_BYTES_PER_SCALAR * limit) } as? RecipeJson.Obj
