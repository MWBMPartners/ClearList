package com.mwbm.clearlist.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A shared recipe (a `recipes` row), opened from `clearlist://recipe?code=…`. */
@Serializable
public data class SharedRecipe(
    val id: String,
    val title: String,
    val description: String? = null,
    val emoji: String? = null,
    val cuisine: String? = null,
    val servings: Int,
    @SerialName("share_code") val shareCode: String,
    @SerialName("author_id") val authorId: String,
    @SerialName("save_count") val saveCount: Int,
    @SerialName("import_count") val importCount: Int,
)

/** A `recipe_ingredients` row. */
@Serializable
public data class SharedRecipeIngredient(
    val id: String,
    val name: String,
    @SerialName("normalized_name") val normalizedName: String,
    val emoji: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    @SerialName("grocery_category") val groceryCategory: String,
    @SerialName("is_optional") val isOptional: Boolean,
    @SerialName("sort_order") val sortOrder: Int,
)
