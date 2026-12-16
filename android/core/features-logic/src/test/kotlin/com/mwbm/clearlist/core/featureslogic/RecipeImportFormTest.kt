package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Import Recipe's rules (iOS `RecipeImportSheet`, ViewsRecipeImportSheet.swift; `CompanionInboxApplier.primaryWritableList`):
 * what is fetched for what was typed, choosing ingredients, and the items they become.
 */
class RecipeImportFormTest {
    private val now = Instant.parse("2026-10-30T09:41:00Z")

    private val pesto =
        ParsedRecipe(
            name = "Pesto pasta",
            imageUrl = null,
            servings = "4",
            prepTime = "10m",
            cookTime = "15m",
            ingredients = listOf("400g spaghetti", "2 garlic cloves", "50g pine nuts", "Milk"),
            instructions = emptyList(),
            sourceUrl = "https://example.com/pesto-pasta",
        )

    @Test
    fun `what was typed is fetched over https, trimmed of spaces and tabs`() {
        assertEquals("https://example.com/pasta", RecipeImport.fetchUrl("example.com/pasta"))
        assertEquals("https://example.com/pasta", RecipeImport.fetchUrl(" \texample.com/pasta  "))
        assertEquals("https://www.bbcgoodfood.com/recipes/x", RecipeImport.fetchUrl("https://www.bbcgoodfood.com/recipes/x"))
        // Anything starting "http" is left as it is: "http://…" is then refused as not https, as on iOS.
        assertEquals("http://example.com/pasta", RecipeImport.fetchUrl("http://example.com/pasta"))
        assertEquals("httpexample.com", RecipeImport.fetchUrl("httpexample.com"))
        // Swift's .whitespaces keeps line breaks.
        assertEquals("https://example.com\n", RecipeImport.fetchUrl("example.com\n"))
        assertEquals(
            "Could not fetch the page. Check your connection and try again.",
            RecipeImport.fetchFailed("Check your connection and try again."),
        )
    }

    @Test
    fun `Import Recipe is on with something typed and nothing under way, and a fetch clears the last failure`() {
        val empty = RecipeImportForm()
        assertFalse(empty.canImport)
        assertFalse(empty.typing(" \t ").canImport)
        val typed = empty.typing("example.com/pasta")
        assertTrue(typed.canImport)
        val failed = typed.loading().failed(RecipeImport.NO_RECIPE_FOUND)
        assertEquals(RecipeImport.NO_RECIPE_FOUND, failed.errorMessage)
        assertFalse(failed.isLoading)
        val again = failed.loading()
        assertTrue(again.isLoading)
        assertFalse(again.canImport)
        assertNull(again.errorMessage)
    }

    @Test
    fun `a recipe read has every ingredient chosen, and Select All or Deselect All toggles them`() {
        val found = RecipeImportForm(urlText = "x").loading().found(pesto)
        assertFalse(found.isLoading)
        assertEquals(setOf(0, 1, 2, 3), found.included)
        assertEquals(4, found.selectedCount)
        assertEquals(4, found.ingredientCount)
        assertTrue(found.allSelected)
        assertTrue(found.canAdd)

        val two = found.toggling(1).toggling(3)
        assertEquals(setOf(0, 2), two.included)
        assertFalse(two.allSelected)
        assertEquals(setOf(0, 1, 2, 3), two.togglingAll().included)
        val none = found.togglingAll()
        assertTrue(none.included.isEmpty())
        assertFalse(none.canAdd)
        assertEquals(setOf(2), none.toggling(2).included)
    }

    @Test
    fun `the chosen ingredients become items in the recipe's order after the list's last, from the recipe`() {
        val items =
            RecipeImport.ingredientItems(
                pesto,
                setOf(3, 0, 2, 9),
                nextSortOrder = 5,
                remembered = mapOf("50g pine nuts" to "🌰"),
                now,
            )
        assertEquals(listOf("400g spaghetti", "50g pine nuts", "Milk"), items.map { it.name })
        assertEquals(listOf(5, 6, 7), items.map { it.sortOrder })
        // Only an emoji the person chose for the name; the catalog's aisle.
        assertEquals(listOf("", "🌰", ""), items.map { it.emoji })
        assertEquals(AisleCategory.DAIRY, items[2].category)
        assertTrue(items.all { it.recipeSource == "Pesto pasta" && it.createdAt == now && it.quantity == 1.0 && it.unit == "each" })
        assertEquals(3, items.map { it.id }.toSet().size)

        val saved = RecipeImport.saved(pesto, now)
        assertEquals("Pesto pasta", saved.name)
        assertEquals("https://example.com/pesto-pasta", saved.sourceUrl)
        assertEquals(pesto.ingredients, saved.ingredients)
        assertEquals(now, saved.createdAt)
        assertEquals(now, saved.updatedAt)
    }

    @Test
    fun `a shared recipe goes to this device's Groceries, else the first writable grocery list, else the first writable list`() {
        fun list(
            name: String,
            type: ListType,
            role: ShareRole? = null,
        ) = ClearList(
            id = UUID.nameUUIDFromBytes(name.toByteArray()),
            name = name,
            listType = type,
            isSharedRemotely = role != null,
            sharedAccountScope = role?.let { "a" },
            shareRole = role,
        )
        val viewerGroceries = list("Their groceries", ListType.GROCERY, ShareRole.VIEWER)
        val party = list("Party", ListType.GROCERY)
        val mine = list("Groceries", ListType.GROCERY)
        val jobs = list("Jobs", ListType.TODO)

        // iOS writes upper-case ids.
        assertSame(mine, RecipeImport.primaryWritableList(listOf(viewerGroceries, party, mine, jobs), mine.id.toString().uppercase()))
        assertSame(party, RecipeImport.primaryWritableList(listOf(viewerGroceries, party, mine, jobs), ""))
        assertSame(party, RecipeImport.primaryWritableList(listOf(viewerGroceries, party, jobs), viewerGroceries.id.toString()))
        assertSame(jobs, RecipeImport.primaryWritableList(listOf(viewerGroceries, jobs), ""))
        assertNull(RecipeImport.primaryWritableList(listOf(viewerGroceries), viewerGroceries.id.toString()))
        assertNull(RecipeImport.primaryWritableList(emptyList(), ""))
    }
}
