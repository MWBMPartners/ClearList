package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.obj
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.string
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Every case of iOS's ClearlistTests/MealShoppingVectors.json, which iOS runs in `check-recipe-document.sh`. */
class MealShoppingVectorsTest {
    private val root = RecipeVectorFile(IosSources.read("ClearlistTests/MealShoppingVectors.json"))

    private fun amount(v: RecipeJson) = v.text("amount")?.let(RecipeDocument::amount)

    private fun unit(v: RecipeJson) = RecipeMath.Unit.entries.firstOrNull { it.id == v.text("unit") }

    private fun pack(v: RecipeJson): RecipeMath.PackSize? {
        val (a, u) = v.text("pack")?.split(" ") ?: return null
        val unit = RecipeMath.Unit.entries.firstOrNull { it.id == u } ?: return null
        return RecipeDocument.amount(a)?.let { RecipeMath.PackSize(it.low, unit) }
    }

    @Test
    fun shopping() {
        for (c in root.cases("shopping", 11)) {
            val meals =
                c.items("meals").map { m ->
                    MealShopping.Meal(
                        id = m.text("id")!!,
                        date = m.text("date")!!,
                        slot = MealShopping.Slot.entries.first { it.id == m.text("slot") },
                        document = document(m["doc"]),
                        servings = m.number("servings"),
                    )
                }
            val items =
                c.items("items").map { v ->
                    MealShopping.Item(
                        v.text("id")!!,
                        v.text("name")!!,
                        amount(v),
                        unit(v),
                        pack(v),
                        userEdited = v.flag("userEdited") ?: false,
                        done = v.flag("done") ?: false,
                    )
                }
            val added =
                c.items("added").map { v ->
                    MealShopping.Added(v.text("id")!!, v.text("key")!!, v.text("name")!!, amount(v), unit(v), pack(v))
                }
            val result = assertNotNull(MealShopping.propose(meals, items, added, RecipeMath.Convention.UK))

            fun strings(values: List<String>) = RecipeJson.Arr(values.map { RecipeJson.Str(it) })
            val entries =
                result.entries.map { e ->
                    obj(
                        "kind" to string(e.kind.id),
                        "item" to string(e.itemId),
                        "key" to string(e.key),
                        "name" to string(e.name),
                        "amount" to string(e.amount?.text),
                        "unit" to string(e.unit?.id),
                        "pack" to string(e.pack?.text),
                        "optional" to if (e.optional) RecipeJson.Bool(true) else null,
                        "approximate" to if (e.approximate) RecipeJson.Bool(true) else null,
                        "was" to string(e.was?.text),
                        "wasUnit" to string(e.wasUnit?.id),
                        "meals" to e.meals.takeIf { it.isNotEmpty() }?.let(::strings),
                        "removedBefore" to if (e.removedBefore) RecipeJson.Bool(true) else null,
                    )
                }
            assertSame(c["expect"], obj("entries" to RecipeJson.Arr(entries), "unscaled" to strings(result.unscaled)), c.text("case"))
        }
    }

    /** The value read, and what is written back: `written`, else the same text. */
    private fun assertStored(
        c: RecipeJson,
        value: RecipeJson?,
        written: String?,
    ) {
        assertSame(c["expect"], value ?: RecipeJson.Null, c.text("case"))
        if (value != null) assertEquals(c.text("written") ?: c.text("text"), written, c.text("case"))
    }

    @Test
    fun `planned meals`() {
        for (c in root.cases("planned", 22)) {
            val meal = PlannedMeal.decode(c.text("text")!!)
            val value =
                meal?.let {
                    obj(
                        "date" to string(it.date),
                        "slot" to string(it.slot.id),
                        "servings" to it.servings?.let(RecipeJson::int),
                        "link" to string(it.link),
                    )
                }
            val slot = MealShopping.Slot.entries.firstOrNull { it.id == c.text("setSlot") }
            assertStored(c, value, (if (slot == null) meal else meal?.changed(slot = slot))?.encoded())
        }
        assertNull(PlannedMeal("2026-12-26", MealShopping.Slot.LUNCH, link = "Pie").encoded())
    }

    @Test
    fun `records of what shopping added`() {
        for (c in root.cases("records", 10)) {
            val record = MealShoppingRecord.decode(c.text("text")!!)
            val value =
                record?.let {
                    obj(
                        "key" to string(it.key),
                        "name" to string(it.name),
                        "amount" to string(it.amount?.text),
                        "unit" to string(it.unit?.id),
                        "pack" to string(it.pack?.text),
                        "link" to string(it.link),
                    )
                }
            assertStored(c, value, record?.encoded())
        }
        assertNull(MealShoppingRecord("k".repeat(10_000), "n", null, null, link = "0a1b2c3d-0000-4000-8000-00000000000f").encoded())
    }

    @Test
    fun `an item keeps a meal until it is taken away, and one out of bounds changes nothing`() {
        val item = ListItem(name = "Pie")
        assertEquals(item, item.withMeal(null))
        val meal = PlannedMeal("2026-12-26", MealShopping.Slot.DINNER, servings = 6)
        val planned = assertNotNull(item.withMeal(meal))
        assertEquals(meal, planned.meal)
        assertNull(planned.withMeal(meal.changed(date = "2026-02-30")))
        assertEquals("", planned.withMeal(null)?.mealJson)
        val record = MealShoppingRecord("k", "n", null, null, link = "0a1b2c3d-0000-4000-8000-00000000000f")
        assertEquals(record, item.withMealShopping(record)?.mealShopping)
    }

    @Test
    fun `too many meals are refused`() {
        val meal = MealShopping.Meal("m", "d", MealShopping.Slot.DINNER, RecipeDocument())
        val week = List(MealShopping.MAX_MEALS + 1) { meal }
        assertNull(MealShopping.propose(week, emptyList(), emptyList(), RecipeMath.Convention.UK))
    }
}
