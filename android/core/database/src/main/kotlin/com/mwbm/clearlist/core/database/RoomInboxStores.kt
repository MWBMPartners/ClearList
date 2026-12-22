package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.inbox.InboxMarkers
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.database.entity.AppliedInboxOperationEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.Recipe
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

/** Recipes on Room, with no list: the inbox's recipes and V2's library belong to none (iOS `Recipe.list` is nil). */
public class RoomRecipeStore(
    db: ClearlistDatabase,
) : RecipeStore {
    private val dao = db.recipeDao()

    override suspend fun all(): List<Recipe> = dao.all().map { it.toDomain() }

    override suspend fun recipe(id: UUID): Recipe? = dao.recipe(id)?.toDomain()

    override suspend fun adopt(accountScope: String): Int = dao.adoptAll(accountScope)

    override suspend fun save(recipe: Recipe) {
        dao.upsert(recipe.toEntity())
    }

    override suspend fun delete(id: UUID) {
        dao.delete(id)
    }
}
