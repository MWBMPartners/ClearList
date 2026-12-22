package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/**
 * A recipe imported into a list (iOS `Recipe`, `ModelsRecipe.swift`): what the page said, kept with the list it went
 * into and gone with it. In V2 it is in the library, on no list (`RecipeStore.adopt`). It stays on this device until its
 * author puts it on a shared project.
 */
public data class Recipe(
    val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val sourceUrl: String? = null,
    val imageUrl: String? = null,
    val servings: String? = null,
    val prepTime: String? = null,
    val cookTime: String? = null,
    val ingredients: List<String> = emptyList(),
    val instructions: List<String> = emptyList(),
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
    /**
     * ClearList V2: the structured recipe (`RecipeDocument.encoded()`), beside the fields above, which V1 goes on reading. Null
     * until V2 reads or saves the recipe (iOS `documentJSON`).
     */
    val documentJson: String? = null,
    /**
     * The revision of the author's copy on the server this device last saw (`clearlist_save_recipe`, API_CONTRACT §16.3). Null:
     * never put on a shared project (iOS `sharedRevision`).
     */
    val sharedRevision: Int? = null,
    /**
     * ClearList V2's library, on this device only and never sent to a plan's members: a favourite, the person's tags (a JSON
     * array) and their notes (iOS `isFavourite`, `tagsJSON`, `notes`).
     */
    val isFavourite: Boolean = false,
    val tagsJson: String? = null,
    val notes: String? = null,
)
