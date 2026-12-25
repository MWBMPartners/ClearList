package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.data.inbox.ListsAbout
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The part of "Download My Data" that only this device holds (ClearList V2 G12; iOS `DeviceExport`, ServicesDeviceExport.swift):
 * the server's export has the rows it stores, but not the recipe library with its favourites, tags and notes, a personal
 * project's links, or anything on a list that was never uploaded. Recipes, projects with their tasks and links, planned meals,
 * what meal plans put on shopping lists, stay drafts, item details, what lists are for, what ClearList read them to be for and what was noted at home, under iOS's keys, and which rows show another item. No other person's name is in it.
 */
public class DeviceExport(
    private val lists: SharedListStore,
    /** What an account noted at home ([PantryStore.entries]). */
    private val pantry: (scope: String) -> List<Pantry.Entry> = { emptyList() },
    /** What an account's lists were read to be for ([FilingMemory.about]). */
    private val about: (scope: String) -> ListsAbout? = { null },
    /** The recipes an account sees ([ListStore.recipes]). */
    private val saved: (scope: String) -> Flow<List<Recipe>>,
) {
    /** The file for the account [scope], as UTF-8 JSON. */
    public suspend fun json(
        scope: String,
        now: Instant = Instant.now(),
    ): ByteArray {
        val visible = lists.allLists().filter { it.isVisible(scope) }.sortedWith(compareBy({ it.createdAt }, { it.id.toString() }))
        val recipes = saved(scope).first().sortedBy { it.createdAt }
        val names = visible.associate { it.id to it.name }
        val recipeNames = recipes.associate { it.id to it.name }
        val projects = ArrayList<JsonElement>()
        val meals = ArrayList<JsonElement>()
        val shopping = ArrayList<JsonElement>()
        val stays = ArrayList<JsonElement>()
        val details = ArrayList<JsonElement>()
        val purposes = ArrayList<JsonElement>()
        val readings = ArrayList<JsonElement>()
        val places = ArrayList<JsonElement>()
        val about = about(scope)
        for (list in visible) {
            val items = lists.items(list.id, scope).sortedWith(compareBy({ it.sortOrder }, { it.id.toString() }))
            if (list.isProject || list.wasProject) {
                projects +=
                    project(list, items.map { it.name to it.isChecked }) { link ->
                        if (link.kind == LocalProjectLink.Kind.LIST) names[link.target] else recipeNames[link.target]
                    }
            }
            for (item in items) {
                fun row(
                    key: String,
                    stored: String,
                ) = buildJsonObject {
                    put("list_id", id(list.id))
                    put("list", list.name)
                    put("item_id", id(item.id))
                    put("name", item.name)
                    put(key, value(stored))
                }
                // "" is one taken away, which the next backup clears.
                item.mealJson?.takeIf { it.isNotEmpty() }?.let { meals += row("meal", it) }
                item.mealShoppingJson?.takeIf { it.isNotEmpty() }?.let { shopping += row("record", it) }
                // All of them: where a photo was taken is only here.
                item.factsJson?.takeIf { it.isNotEmpty() }?.let { details += row("facts", it) }
                // A plain row that shows another item: the link is only here.
                item.sameItemId?.let { places += row("same_item_id", id(it)) }
            }
            list.purpose?.takeIf { it.isNotEmpty() }?.let { purpose ->
                purposes +=
                    buildJsonObject {
                        put("list_id", id(list.id))
                        put("list", list.name)
                        put("purpose", purpose)
                    }
            }
            about?.lists?.get(id(list.id))?.let { entry ->
                readings +=
                    buildJsonObject {
                        put("list_id", id(list.id))
                        put("list", list.name)
                        put("read_as", entry.name)
                        put("words", buildJsonArray { entry.words.forEach { add(it) } })
                    }
            }
            list.stayDraftJson?.takeIf { it.isNotEmpty() }?.let { draft ->
                stays +=
                    buildJsonObject {
                        put("trip_id", id(list.id))
                        put("trip", list.name)
                        put("draft", value(draft))
                    }
            }
        }
        val document =
            buildJsonObject {
                put("v", 1)
                put("generated_at", time(now))
                put("recipes", JsonArray(recipes.map(::recipe)))
                put("projects", JsonArray(projects))
                put("planned_meals", JsonArray(meals))
                put("shopping_records", JsonArray(shopping))
                put("stay_drafts", JsonArray(stays))
                put("item_details", JsonArray(details))
                put("list_purposes", JsonArray(purposes))
                put("list_readings", JsonArray(readings))
                put("item_places", JsonArray(places))
                put(
                    "pantry",
                    buildJsonArray {
                        for (entry in pantry(scope)) {
                            add(
                                buildJsonObject {
                                    put("name", entry.name)
                                    put("quantity", entry.quantity)
                                    put("noted_on", entry.day)
                                    put("used_up", entry.gone)
                                },
                            )
                        }
                    },
                )
            }
        return PRETTY.encodeToString(JsonObject.serializer(), document).toByteArray(Charsets.UTF_8)
    }

    private fun project(
        list: ClearList,
        tasks: List<Pair<String, Boolean>>,
        target: (LocalProjectLink) -> String?,
    ): JsonObject =
        buildJsonObject {
            put("id", id(list.id))
            put("name", list.name)
            put("type", list.projectType ?: ProjectType.GENERAL.raw)
            put("created_at", time(list.createdAt))
            put("archived", list.isArchived)
            list.eventDate?.let { put("date", time(it)) }
            list.projectBudgetMinor?.let { put("budget_minor", it) }
            list.projectBudgetCurrency?.let { put("budget_currency", it) }
            put(
                "tasks",
                buildJsonArray {
                    for ((name, done) in tasks) {
                        add(
                            buildJsonObject {
                                put("name", name)
                                put("done", done)
                            },
                        )
                    }
                },
            )
            put(
                "links",
                buildJsonArray {
                    for (link in list.projectLinks) {
                        add(
                            buildJsonObject {
                                put("role", link.role.raw)
                                put("kind", link.kind.raw)
                                put("target_id", id(link.target))
                                target(link)?.let { put("target_name", it) }
                            },
                        )
                    }
                },
            )
        }

    private fun recipe(recipe: Recipe): JsonObject =
        buildJsonObject {
            put("id", id(recipe.id))
            put("name", recipe.name)
            put("favourite", recipe.isFavourite)
            put("tags", JsonArray(recipe.tags.map(::JsonPrimitive)))
            put("ingredients", JsonArray(recipe.ingredients.map(::JsonPrimitive)))
            put("instructions", JsonArray(recipe.instructions.map(::JsonPrimitive)))
            put("created_at", time(recipe.createdAt))
            put("updated_at", time(recipe.updatedAt))
            recipe.notes?.let { put("notes", it) }
            recipe.sourceUrl?.let { put("source_url", it) }
            recipe.imageUrl?.let { put("image_url", it) }
            recipe.servings?.let { put("servings", it) }
            recipe.prepTime?.let { put("prep_time", it) }
            recipe.cookTime?.let { put("cook_time", it) }
            recipe.documentJson?.let { put("document", value(it)) }
        }

    /** Stored JSON text as JSON; what can't be read goes out as the text it is, so nothing is left behind. */
    private fun value(text: String): JsonElement =
        runCatching { Json.parseToJsonElement(text) }
            .getOrNull()
            // The parser reads bare words as literals; only real JSON is passed through.
            ?.takeUnless { it is JsonPrimitive && !it.isString && it.content.toDoubleOrNull() == null && it.content !in LITERALS }
            ?: JsonPrimitive(text)

    private fun id(id: UUID): String = id.toString().lowercase()

    private fun time(instant: Instant): String = instant.truncatedTo(ChronoUnit.SECONDS).toString()

    private companion object {
        val PRETTY = Json { prettyPrint = true }
        val LITERALS = setOf("true", "false", "null")
    }
}
