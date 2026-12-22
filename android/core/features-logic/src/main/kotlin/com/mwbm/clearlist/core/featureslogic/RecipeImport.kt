package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.UnicodeRegex
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant

/** A recipe read from a page's Schema.org JSON-LD (iOS `ParsedRecipe`). */
public data class ParsedRecipe(
    val name: String,
    val imageUrl: String?,
    val servings: String?,
    val prepTime: String?,
    val cookTime: String?,
    val ingredients: List<String>,
    val instructions: List<String>,
    val sourceUrl: String,
)

/**
 * The pure half of recipe import (iOS `RecipeImportService`): which hosts may
 * be fetched, finding JSON-LD blocks in a page, and reading a Recipe from them.
 * The fetch itself (https only, redirects re-checked, 5 MB cap) lives with the
 * network code.
 */
public object RecipeImport {
    public const val NOT_VALID_URL: String = "That link isn't valid."
    public const val NO_RECIPE_FOUND: String = "No recipe found on this page."
    public const val PARSING_FAILED: String = "Couldn't read the recipe on this page."

    /** iOS `RecipeImportError.fetchFailed`: [reason] is `ErrorText`'s plain sentence, never the request's own text. */
    public fun fetchFailed(reason: String): String = "Couldn't load the page. $reason"

    /**
     * What the sheet fetches for what was typed (iOS `fetchRecipe`): trimmed of spaces and tabs, with "https://" put
     * in front unless it starts "http" (so "http://…" stays, and is refused).
     */
    public fun fetchUrl(typed: String): String {
        val trimmed = SwiftText.trimmedOfSpaces(typed)
        return if (trimmed.startsWith("http")) trimmed else "https://$trimmed"
    }

    /**
     * The ingredients chosen ([chosen], indices into the recipe's in any order) as new items of a list whose next
     * sort order is [nextSortOrder] (iOS `addIngredientsToList`): in the recipe's order, each named as the page wrote
     * it, with the person's own emoji for the name and the catalog's aisle, "from" the recipe.
     */
    public fun ingredientItems(
        recipe: ParsedRecipe,
        chosen: Collection<Int>,
        nextSortOrder: Int,
        remembered: Map<String, String>,
        now: Instant,
    ): List<ListItem> =
        chosen.sorted().distinct().filter { it in recipe.ingredients.indices }.mapIndexed { offset, index ->
            val ingredient = recipe.ingredients[index]
            val (emoji, category) = EmojiMemory.listItemStyle(ingredient, remembered)
            ListItem(
                name = ingredient,
                emoji = emoji,
                category = category,
                recipeSource = recipe.name,
                sortOrder = nextSortOrder + offset,
                createdAt = now,
            )
        }

    /** The recipe the sheet keeps with the list (iOS `Recipe(name:sourceURL:…)`). */
    public fun saved(
        recipe: ParsedRecipe,
        now: Instant,
    ): Recipe =
        Recipe(
            name = recipe.name,
            sourceUrl = recipe.sourceUrl,
            imageUrl = recipe.imageUrl,
            servings = recipe.servings,
            prepTime = recipe.prepTime,
            cookTime = recipe.cookTime,
            ingredients = recipe.ingredients,
            instructions = recipe.instructions,
            createdAt = now,
            updatedAt = now,
        )

    /**
     * Where a shared recipe's ingredients go (iOS `CompanionInboxApplier.primaryWritableList`): this device's own Groceries
     * ([preferredId], `clearlist.nativeGroceryListID`) while it is writable, else the first writable grocery list,
     * else the first writable list, of [lists] in Home's order; null when there is none. A project is never picked:
     * things go into one only when the person chooses it.
     */
    public fun primaryWritableList(
        lists: List<ClearList>,
        preferredId: String,
    ): ClearList? {
        val writable = lists.filter { !it.isSharedViewer && !it.isProject }
        val groceries = writable.filter { it.listType == ListType.GROCERY }
        return groceries.firstOrNull { it.id.toString().equals(preferredId, ignoreCase = true) } ?: groceries.firstOrNull()
            ?: writable.firstOrNull()
    }

    /**
     * Rejects loopback, link-local (including the cloud metadata address) and
     * private IPv4/IPv6 hosts, so a pasted URL or a redirect can't reach the
     * device's network (SSRF).
     */
    public fun isPublicHost(host: String): Boolean {
        val h = host.lowercase()
        if (h.isEmpty() || h == "localhost" || h.endsWith(".local") || h.endsWith(".internal")) return false
        if (':' in h) {
            val blocked = h == "::1" || listOf("fe8", "fe9", "fea", "feb", "fc", "fd").any { h.startsWith(it) }
            return !blocked
        }
        val parts = h.split(".")
        if (parts.size == 4) {
            val octets = parts.mapNotNull { it.toIntOrNull() }
            if (octets.size == 4 && octets.all { it in 0..255 }) {
                val (a, b) = octets
                if (a == 10 ||
                    a == 127 ||
                    a == 0 ||
                    (a == 169 && b == 254) ||
                    (a == 192 && b == 168) ||
                    (a == 172 && b in 16..31)
                ) {
                    return false
                }
            }
        }
        return true
    }

    /** Whether [url] may be fetched: https to a public host. */
    public fun isFetchable(url: String): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() == "https" && uri.host?.let(::isPublicHost) == true
    }

    // ICU's classes, as iOS's NSRegularExpression reads them and Android's regex does (UnicodeRegex).
    private val jsonLd =
        UnicodeRegex.compile("""<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>([\s\S]*?)</script>""", ignoreCase = true)

    /** The page's JSON-LD blocks, trimmed, empty ones skipped. */
    public fun extractJsonLd(html: String): List<String> =
        jsonLd
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()

    /** The first Recipe on a page, or null. */
    public fun parsePage(
        html: String,
        sourceUrl: String,
    ): ParsedRecipe? = extractJsonLd(html).firstNotNullOfOrNull { parseRecipeFromJsonLd(it, sourceUrl) }

    /** The first Recipe in a JSON-LD block: a Recipe object, an array of objects, or either with the Recipe in `@graph`. */
    public fun parseRecipeFromJsonLd(
        json: String,
        sourceUrl: String,
    ): ParsedRecipe? {
        val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() ?: return null
        val objects =
            when (root) {
                is JsonObject -> listOf(root)
                is JsonArray -> root.objectsOrNull() ?: emptyList()
                else -> emptyList()
            }
        for (obj in objects) {
            val candidates = listOf(obj) + ((obj["@graph"] as? JsonArray)?.objectsOrNull() ?: emptyList())
            candidates.firstNotNullOfOrNull { recipe(it, sourceUrl) }?.let { return it }
        }
        return null
    }

    private fun recipe(
        obj: JsonObject,
        sourceUrl: String,
    ): ParsedRecipe? {
        val type = obj["@type"] ?: return null
        val isRecipe = type.string() == "Recipe" || (type as? JsonArray)?.stringsOrNull()?.contains("Recipe") == true
        if (!isRecipe) return null
        val name = obj["name"]?.string() ?: return null
        val ingredients = (obj["recipeIngredient"] as? JsonArray)?.stringsOrNull().orEmpty()
        if (ingredients.isEmpty()) return null
        return ParsedRecipe(
            name = name,
            imageUrl = image(obj["image"]),
            servings = servings(obj["recipeYield"]),
            prepTime = formatIsoDuration(obj["prepTime"]?.string()),
            cookTime = formatIsoDuration(obj["cookTime"]?.string()),
            ingredients = ingredients,
            instructions = instructions(obj["recipeInstructions"]),
            sourceUrl = sourceUrl,
        )
    }

    private fun image(value: JsonElement?): String? {
        value?.string()?.let { return it }
        (value as? JsonObject)?.let { return it["url"]?.string() }
        val first = (value as? JsonArray)?.firstOrNull() ?: return null
        return first.string() ?: (first as? JsonObject)?.get("url")?.string()
    }

    /** iOS reads a string, the first of a list of strings, or a whole number. */
    private fun servings(value: JsonElement?): String? {
        value?.string()?.let { return it }
        (value as? JsonArray)?.stringsOrNull()?.let { return it.firstOrNull() }
        val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
        return if (number % 1.0 == 0.0 && number >= Long.MIN_VALUE && number < Long.MAX_VALUE) number.toLong().toString() else null
    }

    private fun instructions(value: JsonElement?): List<String> {
        (value as? JsonArray)?.stringsOrNull()?.let { return it }
        value?.string()?.let { return listOf(it) }
        val steps = (value as? JsonArray)?.objectsOrNull() ?: return emptyList()
        return steps.mapNotNull { it["text"]?.string() ?: it["name"]?.string() }
    }

    private val hoursPart = UnicodeRegex.compile("""(\d+)H""")
    private val minutesPart = UnicodeRegex.compile("""(\d+)M""")

    /** Swift's `Int(_:)`: ASCII digits only, though ICU's `\d` also matches "٣" (Kotlin's `toInt` would read it). */
    private fun String.asciiInt(): Int? = takeIf { text -> text.all { it in '0'..'9' } }?.toIntOrNull()

    /** ISO 8601 times ("PT30M", "PT1H15M") as "30m", "1h 15m"; anything not starting "PT" unchanged; null for none. */
    public fun formatIsoDuration(iso: String?): String? {
        if (iso == null || !iso.startsWith("PT")) return iso
        val rest = iso.drop(2)
        val hours =
            hoursPart
                .find(rest)
                ?.groupValues
                ?.get(1)
                ?.asciiInt() ?: 0
        val minutes =
            minutesPart
                .find(rest)
                ?.groupValues
                ?.get(1)
                ?.asciiInt() ?: 0
        return when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
            hours > 0 -> "${hours}h"
            minutes > 0 -> "${minutes}m"
            else -> null
        }
    }

    private fun JsonElement.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Every element a string (Swift's `as? [String]`), else null. */
    private fun JsonArray.stringsOrNull(): List<String>? = map { it.string() ?: return null }

    /** Every element an object (Swift's `as? [[String: Any]]`), else null. */
    private fun JsonArray.objectsOrNull(): List<JsonObject>? = map { it as? JsonObject ?: return null }
}

/**
 * The Import Recipe sheet's state (iOS `RecipeImportSheet`'s `@State`): the URL typed, a fetch under way, the last
 * failure, then the recipe read and which of its ingredients are chosen (all, to begin with).
 */
public data class RecipeImportForm(
    val urlText: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val recipe: ParsedRecipe? = null,
    /** Indices into the recipe's ingredients. */
    val included: Set<Int> = emptySet(),
) {
    /** "Import Recipe" is on with something more than spaces typed, and not while a fetch is under way. */
    val canImport: Boolean get() = SwiftText.trimmedOfSpaces(urlText).isNotEmpty() && !isLoading

    /** "{n} of {total} selected". */
    val selectedCount: Int get() = included.size

    val ingredientCount: Int get() = recipe?.ingredients?.size ?: 0

    /** Every ingredient is chosen: the button says "Deselect All", else "Select All". */
    val allSelected: Boolean get() = included.size == ingredientCount

    /** "Add {n} Items to {list}" is on once anything is chosen. */
    val canAdd: Boolean get() = included.isNotEmpty()

    public fun typing(text: String): RecipeImportForm = copy(urlText = text)

    /** The fetch starts: the last failure goes (iOS `fetchRecipe`). */
    public fun loading(): RecipeImportForm = copy(isLoading = true, errorMessage = null)

    /** Read: every ingredient chosen. */
    public fun found(recipe: ParsedRecipe): RecipeImportForm =
        copy(isLoading = false, recipe = recipe, included = recipe.ingredients.indices.toSet())

    public fun failed(message: String): RecipeImportForm = copy(isLoading = false, errorMessage = message)

    /** An ingredient's row: chosen or not. */
    public fun toggling(index: Int): RecipeImportForm = copy(included = if (index in included) included - index else included + index)

    /** "Select All" or "Deselect All". */
    public fun togglingAll(): RecipeImportForm = copy(included = if (allSelected) emptySet() else (0 until ingredientCount).toSet())
}
