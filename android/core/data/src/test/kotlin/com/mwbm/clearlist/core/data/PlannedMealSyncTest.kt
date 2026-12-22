package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealShoppingRecord
import com.mwbm.clearlist.core.featureslogic.PermanentListCycle
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.meal
import com.mwbm.clearlist.core.featureslogic.mealShopping
import com.mwbm.clearlist.core.featureslogic.withMeal
import com.mwbm.clearlist.core.featureslogic.withMealShopping
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `list_items.meal` and `meal_shopping` (20261226100000; docs/API_CONTRACT.md §16.1): V1's rows and patches are the same
 * requests as before, so a server without the columns takes them; a meal is sent, merged and cleared whole; and an older app's
 * write leaves it. Ports of iOS `PlannedMealSyncTests`.
 */
class PlannedMealSyncTest {
    private val listId = UUID.randomUUID()
    private val pie = PlannedMeal("2026-12-26", MealShopping.Slot.DINNER, servings = 4, link = LINK)
    private val pasta = MealShoppingRecord("pasta|mass|", "pasta", RecipeDocument.amount("400"), RecipeMath.Unit.G, link = LINK)

    private fun row(
        item: ListItem,
        soleWriter: Boolean = false,
    ) = SupabaseRows.item(item, listId, "u", soleWriter)

    private fun remote(row: Map<String, JsonElement>): RemoteListItem =
        SyncJson.decodeFromString(JsonObject(row + ("updated_at" to JsonPrimitive("2026-12-22T10:00:00Z"))).toString())

    @Test
    fun `without a meal every row and patch is V1's`() {
        val item = ListItem(name = "Milk")
        val v1 =
            setOf("id", "list_id", "user_id", "source", "added_by", "name", "emoji", "quantity", "unit", "category", "is_checked") +
                setOf("sort_order", "notes", "price", "recipe_source", "checked_by", "checked_at")
        assertEquals(v1, row(item).keys)
        assertEquals(v1 + SyncedItemFields.OPTIONAL_COLUMNS, row(item, soleWriter = true).keys)
        assertTrue(COLUMNS.none { it in SyncedItemFields.OPTIONAL_COLUMNS })
        val changes = SyncedItemFields.from(item.copy(name = "Oat milk")).changes(SyncedItemFields.from(item))
        assertEquals(setOf("name"), changes.keys)
        // Taking away a meal it never had marks nothing.
        assertEquals(item, item.withMeal(null)?.withMealShopping(null))
    }

    @Test
    fun `a meal is sent whole and cleared with a null`() {
        val item = ListItem(name = "Pie")
        val planned = item.withMeal(pie)!!.withMealShopping(pasta)!!
        val patch = SyncedItemFields.from(planned).changes(SyncedItemFields.from(item))
        assertEquals(COLUMNS, patch.keys)
        assertEquals(JsonPrimitive("""{"date":"2026-12-26","link":"$LINK","servings":4,"slot":"dinner"}"""), patch["meal"])
        for (sole in listOf(false, true)) {
            assertEquals(JsonPrimitive(planned.mealJson), row(planned, sole)["meal"])
            assertEquals(JsonPrimitive(planned.mealShoppingJson), row(planned, sole)["meal_shopping"])
        }
        // Another member's phone reads the same meal, and nothing is left to send back.
        val received = SyncedItemFields.from(remote(row(planned)), item)
        val theirs = received.applyTo(item)
        assertEquals(pie, theirs.meal)
        assertEquals(pasta, theirs.mealShopping)
        assertTrue(SyncedItemFields.from(theirs).changes(received).isEmpty())

        // Taken away: a null for the shared list's PATCH, and on the owner's own row until it is gone for good.
        val cleared = planned.withMeal(null)!!.withMealShopping(null)!!
        assertNull(cleared.meal)
        assertEquals(COLUMNS.associateWith { JsonNull }, SyncedItemFields.from(cleared).changes(SyncedItemFields.from(planned)).toMap())
        assertTrue(COLUMNS.all { row(cleared, soleWriter = true)[it] == JsonNull })
        // A shared list's full row can land on another member's: no nulls.
        assertTrue(COLUMNS.none { it in row(cleared) })
        // The next pull doesn't undo the mark.
        assertEquals("", SyncedItemFields.from(cleared).applyTo(cleared).mealJson)
    }

    @Test
    fun `an older app's write keeps the meal and two people's edits merge`() {
        val item = ListItem(name = "Pie").withMeal(pie)!!
        val base = SyncedItemFields.from(item)
        // An older app renames it: its PATCH, or its whole row upserted over ours, names no meal column.
        val server = row(item) + row(ListItem(id = item.id, name = "Leek pie"))
        // Meanwhile this person made it for eight.
        val mine = item.withMeal(pie.changed(servings = 8))!!
        val merged = SyncedItemFields.from(remote(server), mine).merging(SyncedItemFields.from(mine), base).applyTo(mine)
        assertEquals("Leek pie", merged.name)
        assertEquals(8, merged.meal?.servings)
        // With no local edit, the other person's meal wins, whole.
        val lunch = PlannedMeal("2026-12-27", MealShopping.Slot.LUNCH)
        val theirs = SyncedItemFields.from(remote(server + ("meal" to JsonPrimitive(lunch.encoded()))), merged)
        val now = SyncedItemFields.from(merged)
        assertEquals(lunch, theirs.merging(now, now).applyTo(merged).meal)
    }

    @Test
    fun `a server or a journal without the columns reads as no meal`() {
        val item = ListItem(name = "Milk")
        val fields = SyncedItemFields.from(remote(row(item)), item)
        assertNull(fields.meal)
        assertNull(fields.mealShopping)
        // A journal written before them.
        val journal = SyncJson.encodeToJsonElement(SyncedItemFields.serializer(), fields) as JsonObject
        val before = JsonObject(journal - setOf("meal", "mealShopping"))
        assertEquals(fields, SyncJson.decodeFromJsonElement(SyncedItemFields.serializer(), before))
    }

    @Test
    fun `what this version can't read is kept and what the server can't hold is never sent`() {
        val item = ListItem(name = "Pie")
        val unknown = """{"when":"soon"}"""
        val read = SyncedItemFields.from(remote(row(item) + ("meal" to JsonPrimitive(unknown))), item).applyTo(item)
        assertNull(read.meal)
        assertEquals(JsonPrimitive(unknown), row(read)["meal"])
        // Too long for the CHECK: not sent, not cut, not lost.
        val long = item.copy(mealJson = "x".repeat(ServerBounds.MEAL_LENGTH + 1))
        assertNull(SyncedItemFields.from(long).meal)
        assertEquals(long.mealJson, SyncedItemFields.from(long).applyTo(long).mealJson)
    }

    @Test
    fun `a copy keeps the meal`() {
        val copy = PermanentListCycle.copyOf(assertNotNull(ListItem(name = "Pie").withMeal(pie)?.withMealShopping(pasta)))
        assertEquals(pie, copy.meal)
        assertEquals(pasta, copy.mealShopping)
    }

    private companion object {
        const val LINK = "0a1b2c3d-0000-4000-8000-00000000000f"
        val COLUMNS = setOf("meal", "meal_shopping")
    }
}
