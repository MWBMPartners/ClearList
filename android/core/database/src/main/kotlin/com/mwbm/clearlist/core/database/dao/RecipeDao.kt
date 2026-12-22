package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface RecipeDao {
    @Upsert
    public suspend fun upsert(recipe: RecipeEntity)

    @Query("SELECT * FROM recipes WHERE id = :id")
    public suspend fun recipe(id: UUID): RecipeEntity?

    /** The recipes imported into one list, oldest first. */
    @Query("SELECT * FROM recipes WHERE listAccountScope = :accountScope AND listId = :listId ORDER BY createdAt")
    public fun observeRecipes(
        accountScope: String,
        listId: UUID,
    ): Flow<List<RecipeEntity>>

    /**
     * Hands one list's recipes to another: Stop Sharing replaces a list with a
     * re-keyed copy, and deleting the old row would otherwise take them along.
     */
    @Query(
        "UPDATE recipes SET listAccountScope = :toScope, listId = :toListId " +
            "WHERE listAccountScope = :fromScope AND listId = :fromListId",
    )
    public suspend fun moveRecipes(
        fromScope: String,
        fromListId: UUID,
        toScope: String,
        toListId: UUID,
    ): Int

    /** Every recipe this account can see (a project's links and its Add Link sheet). */
    @Query("SELECT * FROM recipes WHERE listAccountScope IS NULL OR listAccountScope IN ('', :accountScope) ORDER BY name")
    public fun observeAll(accountScope: String): Flow<List<RecipeEntity>>

    /**
     * Takes every recipe off its list, changing nothing else, so no list takes one with it when it is deleted: V2's library.
     * The foreign key stays for V1. Another account's shared list keeps its recipes, as [observeAll] keeps them from this
     * one. Returns how many moved.
     */
    @Query(
        "UPDATE recipes SET listAccountScope = NULL, listId = NULL " +
            "WHERE listId IS NOT NULL AND listAccountScope IN ('', :accountScope)",
    )
    public suspend fun adoptAll(accountScope: String): Int

    /** Every recipe, those kept with a list and those with none. */
    @Query("SELECT * FROM recipes")
    public suspend fun all(): List<RecipeEntity>

    @Query("DELETE FROM recipes WHERE id = :id")
    public suspend fun delete(id: UUID): Int
}
