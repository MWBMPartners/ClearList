package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/**
 * A recipe imported into a list (iOS `Recipe`, `ModelsRecipe.swift`): what the page said, kept with the list it went
 * into and gone with it. Nothing reads it back yet, on iOS either; it stays on this device.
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
)
