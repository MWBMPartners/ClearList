package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.inbox.InboxMarkers
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.database.entity.AppliedInboxOperationEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** The Smart Inbox's applied-operation markers on Room (`applied_inbox_operations`, keyed by scope and operation). */
public class RoomInboxMarkers(
    db: ClearlistDatabase,
) : InboxMarkers {
    private val dao = db.appliedInboxOperationDao()

    override suspend fun has(
        accountScope: String,
        id: UUID,
    ): Boolean = dao.applied(accountScope, listOf(id)).isNotEmpty()

    override suspend fun add(
        accountScope: String,
        id: UUID,
    ) {
        dao.insert(AppliedInboxOperationEntity(operationID = id, accountScope = accountScope))
    }

    override suspend fun removeAll(accountScope: String) {
        dao.deleteScope(accountScope)
    }
}

/** Recipes on Room, with no list: the inbox's recipes belong to none (iOS `Recipe.list` is nil until the person adds its items). */
public class RoomRecipeStore(
    db: ClearlistDatabase,
) : RecipeStore {
    private val dao = db.recipeDao()
    private val strings = ListSerializer(String.serializer())

    override suspend fun all(): List<Recipe> = dao.all().map { it.toDomain() }

    override suspend fun recipe(id: UUID): Recipe? = dao.recipe(id)?.toDomain()

    override suspend fun save(recipe: Recipe) {
        dao.upsert(
            RecipeEntity(
                id = recipe.id,
                name = recipe.name,
                sourceURL = recipe.sourceUrl,
                imageURL = recipe.imageUrl,
                servings = recipe.servings,
                prepTime = recipe.prepTime,
                cookTime = recipe.cookTime,
                ingredientsJSON = Json.encodeToString(strings, recipe.ingredients),
                instructionsJSON = Json.encodeToString(strings, recipe.instructions),
                createdAt = recipe.createdAt,
                updatedAt = recipe.updatedAt,
            ),
        )
    }

    override suspend fun delete(id: UUID) {
        dao.delete(id)
    }
}
