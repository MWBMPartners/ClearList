package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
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

private val strings = ListSerializer(String.serializer())

/** [this] recipe, kept with the list stored as `(listAccountScope, listId)`; ingredients and instructions as JSON arrays. */
internal fun Recipe.toEntity(
    listAccountScope: String,
    listId: UUID,
): RecipeEntity =
    RecipeEntity(
        id = id,
        name = name,
        sourceURL = sourceUrl,
        imageURL = imageUrl,
        servings = servings,
        prepTime = prepTime,
        cookTime = cookTime,
        ingredientsJSON = Json.encodeToString(strings, ingredients),
        instructionsJSON = Json.encodeToString(strings, instructions),
        createdAt = createdAt,
        updatedAt = updatedAt,
        listAccountScope = listAccountScope,
        listId = listId,
    )

/** The recipe; a JSON column that doesn't hold a list of strings reads as none (iOS stores "[]" when encoding fails). */
internal fun RecipeEntity.toDomain(): Recipe =
    Recipe(
        id = id,
        name = name,
        sourceUrl = sourceURL,
        imageUrl = imageURL,
        servings = servings,
        prepTime = prepTime,
        cookTime = cookTime,
        ingredients = runCatching { Json.decodeFromString(strings, ingredientsJSON) }.getOrDefault(emptyList()),
        instructions = runCatching { Json.decodeFromString(strings, instructionsJSON) }.getOrDefault(emptyList()),
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
