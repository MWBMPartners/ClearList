package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** iOS's `RecipeScreenLogicTests` (ClearlistTests/RecipeScreensTests.swift), with the same RecipeTextVectors.json. */
class RecipeScreensTest {
    private fun carbonara(): RecipeDocument =
        RecipeDocument(
            title = "Carbonara",
            servings = 2,
            seq = 4,
            ingredients =
                listOf("200 g spaghetti", "2 eggs", "a little pepper").mapIndexed { index, line ->
                    RecipeDocument.Ingredient.reading(line, "i${index + 1}")
                },
            steps = listOf(RecipeDocument.Step("s4", "Boil the pasta")),
            dietary = listOf(RecipeDocument.DietaryNote("Contains egg", true), RecipeDocument.DietaryNote("No good for Sam", false)),
        )

    @Test
    fun `pasted text reads as the vectors say`() {
        val root = RecipeVectorFile(IosSources.read("ClearlistTests/RecipeTextVectors.json"))
        for (c in root.cases("cases", 3)) {
            val name = c.text("name")
            val draft = RecipeTextDraft.read(c.text("text")!!)
            assertEquals(c.text("title"), draft.title, name)
            assertEquals(c.number("servings"), draft.servings, name)
            assertEquals(c.strings("ingredients"), draft.ingredients, name)
            assertEquals(c.strings("steps"), draft.steps, name)
        }
    }

    @Test
    fun `servings scale what is shown and keep unclear amounts`() {
        val lines = carbonara().ingredients.map { RecipeLineText.line(it, 2, 3) }
        assertEquals(RecipeLineText.Line("300 g spaghetti", "200 g spaghetti"), lines[0])
        assertEquals("3 eggs", lines[1].text)
        assertEquals(RecipeLineText.Line("a little pepper"), lines[2])
        assertNull(RecipeLineText.line(carbonara().ingredients[0], null, 3).asWritten)
        assertEquals("200 g spaghetti", RecipeLineText.line(carbonara().ingredients[0], 2, 2).text)
    }

    @Test
    fun `an item the plan added stays its own until someone changes it`() {
        val amount = assertNotNull(RecipeDocument.amount("2..3"))
        val record = MealShoppingRecord(key = "k", name = "eggs", amount = amount, unit = null, link = UUID.randomUUID().toString())
        val given = MealQuantity.item(amount, null, null)
        assertEquals(MealQuantity.Quantity(3.0, "each"), given)
        val same = MealQuantity.shopping("a", "eggs", 3.0, "each", false, record)
        assertFalse(same.userEdited)
        assertEquals(amount, same.amount)
        val edited = MealQuantity.shopping("a", "eggs", 6.0, "each", false, record)
        assertTrue(edited.userEdited)
        val typed = MealQuantity.shopping("b", "milk", 1.0, "each", false, null)
        assertTrue(typed.userEdited)
        assertNull(typed.amount)
        assertEquals(RecipeMath.Unit.L, MealQuantity.shopping("c", "milk", 1.5, "L", false, null).unit)
    }

    @Test
    fun `editing keeps what was not changed`() {
        val carbonara = carbonara()
        val base =
            carbonara.copy(
                source = RecipeDocument.Source("https://example.com/c", "example.com", typed = false),
                ingredients = listOf(carbonara.ingredients[0].copy(section = "Pasta")) + carbonara.ingredients.drop(1),
            )
        val form = RecipeForm.of(base, listOf("Italian"), "Good")
        assertEquals("No good for Sam", form.dietary)
        assertEquals("Italian", form.tags)
        assertEquals(base, form.document(base))
        val changed =
            form.copy(
                ingredients =
                    form.ingredients.mapIndexed { i, line -> if (i == 1) line.copy(text = "3 eggs") else line } +
                        RecipeForm.Line("50 g parmesan"),
                steps = form.steps + RecipeForm.Step("Stir", minutes = "5", handsOn = true, equipment = "hob, Hob"),
            )
        val new = assertNotNull(changed.document(base))
        assertEquals(listOf("i1", "i2", "i3", "i5"), new.ingredients.map { it.id })
        assertEquals("Pasta", new.ingredients[0].section)
        assertEquals("3", new.ingredients[1].amount?.text)
        assertEquals(5, new.steps[1].minutes)
        assertEquals(listOf("hob"), new.steps[1].equipment)
        assertEquals(base.dietary, new.dietary)
        assertEquals(base.source, new.source)
        assertEquals(RecipeFormProblem.SERVINGS, changed.copy(servings = "none").problem)
        assertNull(changed.copy(servings = "none").document(base))
        assertEquals(RecipeFormProblem.TITLE, changed.copy(servings = "4", title = "  ").problem)
    }

    @Test
    fun `search finds titles, ingredients and tags`() {
        fun finds(query: String) = RecipeSearch.matches(query, "Crème brûlée", listOf("4 egg yolks"), listOf("French"))
        assertTrue(finds("creme"))
        assertTrue(finds("yolk"))
        assertTrue(finds("french egg"))
        assertFalse(finds("french beef"))
    }

    @Test
    fun `the week starts on the calendar's day`() {
        val date = LocalDate.of(2026, 12, 23)
        assertEquals("2026-12-21", MealWeek.days(date, DayOfWeek.MONDAY).first())
        assertEquals("2026-12-20", MealWeek.days(date, DayOfWeek.SUNDAY).first())
        assertEquals("2026-12-27", MealWeek.days(date, DayOfWeek.MONDAY).last())
    }

    @Test
    fun `a moved link is rewritten in meals and shopping only`() {
        val old = UUID.randomUUID()
        val new = UUID.randomUUID()
        val ids = mapOf(old to new)
        val meal =
            assertNotNull(PlannedMeal(date = "2026-12-26", slot = MealShopping.Slot.DINNER, servings = 4, link = old.toString()).encoded())
        val moved = assertNotNull(PlannedMeal.decode(assertNotNull(MealLinks.movedMeal(meal, ids))))
        assertEquals(new.toString(), moved.link)
        assertEquals(4, moved.servings)
        assertNull(MealLinks.movedMeal(meal, mapOf(UUID.randomUUID() to new)))
        assertNull(MealLinks.movedMeal(null, ids))
        val record = assertNotNull(MealShoppingRecord("k", "eggs", null, null, link = old.toString()).encoded())
        assertEquals(new.toString(), MealShoppingRecord.decode(assertNotNull(MealLinks.movedShopping(record, ids)))?.link)
    }

    @Test
    fun `an amount stands apart only where the words begin with it`() {
        fun columns(
            line: String,
            wanted: Int = 2,
        ) = RecipeLineText.columns(RecipeDocument.Ingredient.reading(line, "i1"), 2, wanted)
        assertEquals(RecipeLineText.Columns("200 g", "spaghetti"), columns("200 g spaghetti"))
        assertEquals(RecipeLineText.Columns("400 g", "spaghetti"), columns("200 g spaghetti", 4))
        assertEquals(RecipeLineText.Columns("2", "lemons"), columns("2 lemons"))
        assertEquals(RecipeLineText.Columns(null, "a little pepper"), columns("a little pepper"))
        assertEquals(RecipeLineText.Columns(null, "salt"), columns("salt"))
    }

    @Test
    fun `times read short and long`() {
        assertEquals(listOf("5 min", "1 h", "1 h 30"), listOf(5, 60, 90).map { RecipeLineText.time(it) })
        assertNull(RecipeLineText.time(RecipeDocument(title = "Toast")))
        assertEquals("25 min", RecipeLineText.time(RecipeDocument(title = "Toast", prepMinutes = 5, cookMinutes = 20)))
    }

    @Test
    fun `a recipe's colour comes from its name`() {
        assertEquals("#FF2D55", RecipeHue.hex("Tomato Pasta"))
        assertEquals("#FF2D55", RecipeHue.hex("tomato pasta"))
        assertEquals("#5856D6", RecipeHue.hex("Green Curry"))
        assertEquals("#FF9500", RecipeHue.hex("Crème brûlée"))
        assertEquals("#30B0C7", RecipeHue.hex(""))
    }
}
