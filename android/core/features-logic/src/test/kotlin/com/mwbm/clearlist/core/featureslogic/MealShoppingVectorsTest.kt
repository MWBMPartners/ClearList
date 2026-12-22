package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.obj
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.string
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlin.test.Test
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

    @Test
    fun `too many meals are refused`() {
        val meal = MealShopping.Meal("m", "d", MealShopping.Slot.DINNER, RecipeDocument())
        val week = List(MealShopping.MAX_MEALS + 1) { meal }
        assertNull(MealShopping.propose(week, emptyList(), emptyList(), RecipeMath.Convention.UK))
    }
}
