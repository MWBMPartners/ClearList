package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.time.Instant
import java.util.UUID

/**
 * An imported recipe (iOS `Recipe`, `ModelsRecipe.swift`). It belongs to the
 * list it was imported into, by that list's `(accountScope, id)`, and goes
 * when the list does (iOS cascade); both are null for a standalone recipe.
 * Ingredients and instructions stay JSON arrays of strings, as on iOS.
 */
@Entity(
    tableName = "recipes",
    foreignKeys = [
        ForeignKey(
            entity = ClearListEntity::class,
            parentColumns = ["accountScope", "id"],
            childColumns = ["listAccountScope", "listId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("listAccountScope", "listId")],
)
public data class RecipeEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val sourceURL: String? = null,
    val imageURL: String? = null,
    val servings: String? = null,
    val prepTime: String? = null,
    val cookTime: String? = null,
    val ingredientsJSON: String = "[]",
    val instructionsJSON: String = "[]",
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    val listAccountScope: String? = null,
    val listId: UUID? = null,
)
