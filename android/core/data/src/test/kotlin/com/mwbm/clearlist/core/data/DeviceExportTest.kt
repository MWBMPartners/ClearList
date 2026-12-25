package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** "Download My Data"'s on-device file (iOS `DeviceExportTests`, ClearList V2 G12). Everything here is made up. */
class DeviceExportTest {
    @Test
    fun `recipes, projects, meals, shopping and stays are all there`() =
        runTest {
            val lists = InMemoryStore()
            val recipe =
                Recipe(
                    name = "Pie",
                    ingredients = listOf("2 leeks"),
                    instructions = listOf("Bake."),
                    isFavourite = true,
                    tagsJson = "[\"british\"]",
                    notes = "Less salt",
                )
            val shop = ClearList(name = "Shop", createdAt = Instant.ofEpochSecond(1), purpose = "Lunches")
            lists.put(
                shop,
                ListItem(
                    name = "Leeks",
                    mealShoppingJson = """{"key":"leek","link":"l","name":"Leeks"}""",
                    factsJson = """{"v":1,"places":[{"id":"p1","role":"taken","lat":52.2,"lon":0.1}]}""",
                ),
            )
            val project =
                ClearList(
                    name = "Party",
                    createdAt = Instant.ofEpochSecond(2),
                    layout = ProjectLayout.PROJECT,
                    projectType = "dinner_party",
                    projectBudgetMinor = 4_000,
                    projectBudgetCurrency = "GBP",
                    projectLinks =
                        listOf(
                            LocalProjectLink(role = ProjectRole.SHOPPING, kind = LocalProjectLink.Kind.LIST, target = shop.id),
                            LocalProjectLink(role = ProjectRole.MENU, kind = LocalProjectLink.Kind.RECIPE, target = recipe.id),
                        ),
                )
            lists.put(
                project,
                ListItem(name = "Pie night", mealJson = """{"date":"2026-12-26","slot":"dinner"}""", assignedTo = "Someone Else"),
            )
            lists.put(
                ClearList(name = "Italy", createdAt = Instant.ofEpochSecond(3), layout = TripLayout.ITINERARY, stayDraftJson = "not json"),
            )
            val noted = Pantry.Entry("p1", "Rice", day = "2026-12-20", gone = true)
            val export = DeviceExport(lists, { listOf(noted) }) { flowOf(listOf(recipe)) }
            val text = export.json("user-a", Instant.EPOCH).toString(Charsets.UTF_8)
            val document = Json.parseToJsonElement(text).jsonObject

            fun first(key: String) =
                document
                    .getValue(key)
                    .jsonArray
                    .first()
                    .jsonObject

            fun JsonElement?.text() = this?.jsonPrimitive?.content

            assertEquals(
                setOf(
                    "v",
                    "generated_at",
                    "recipes",
                    "projects",
                    "planned_meals",
                    "shopping_records",
                    "stay_drafts",
                    "item_details",
                    "list_purposes",
                    "list_readings",
                    "item_places",
                    "pantry",
                ),
                document.keys,
            )
            // Where a photo was taken is only on the phone, so all of it goes out.
            assertEquals(
                "taken",
                first("item_details")
                    .getValue("facts")
                    .jsonObject
                    .getValue("places")
                    .jsonArray
                    .single()
                    .jsonObject["role"]
                    .text(),
            )
            assertEquals("true", first("pantry")["used_up"].text())
            assertEquals("Lunches", first("list_purposes")["purpose"].text())
            assertEquals("true", first("recipes")["favourite"].text())
            assertEquals(
                "british",
                first("recipes")
                    .getValue("tags")
                    .jsonArray
                    .single()
                    .text(),
            )
            assertEquals(
                "2 leeks",
                first("recipes")
                    .getValue("ingredients")
                    .jsonArray
                    .single()
                    .text(),
            )
            assertEquals("4000", first("projects")["budget_minor"].text())
            assertEquals(
                listOf("Shop", "Pie"),
                first("projects").getValue("links").jsonArray.map { it.jsonObject["target_name"].text() },
            )
            assertEquals("dinner", first("planned_meals").getValue("meal").jsonObject["slot"].text())
            assertEquals("leek", first("shopping_records").getValue("record").jsonObject["key"].text())
            // What can't be read goes out as it is.
            assertEquals("not json", first("stay_drafts")["draft"].text())
            assertFalse("Someone Else" in text)
        }
}
