package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.NutritionCacheEntity
import java.util.UUID

/** The Open Food Facts cache behind `NutritionCacheStore`: at most one row per product key once [replace] runs. */
@Dao
public interface NutritionCacheDao {
    /** The newest row for a product key. */
    @Query("SELECT * FROM nutrition_cache WHERE normalizedItemName = :name ORDER BY fetchedAt DESC LIMIT 1")
    public suspend fun row(name: String): NutritionCacheEntity?

    /** Rows for several keys, newest first. Keep [names] within SQLite's 999 parameters. */
    @Query("SELECT * FROM nutrition_cache WHERE normalizedItemName IN (:names) ORDER BY fetchedAt DESC")
    public suspend fun rows(names: Collection<String>): List<NutritionCacheEntity>

    @Upsert
    public suspend fun upsert(row: NutritionCacheEntity)

    @Query("DELETE FROM nutrition_cache WHERE normalizedItemName = :name")
    public suspend fun deleteRows(name: String): Int

    /** Swaps every row for [name] (an expired one, any a concurrent lookup wrote) for [fresh]. */
    @Transaction
    public suspend fun replace(
        name: String,
        fresh: NutritionCacheEntity,
    ) {
        deleteRows(name)
        upsert(fresh)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM nutrition_cache WHERE id = :id)")
    public suspend fun contains(id: UUID): Boolean

    /** Every cached row (the launch's product-key rebuild). */
    @Query("SELECT * FROM nutrition_cache")
    public suspend fun allRows(): List<NutritionCacheEntity>

    @Query("DELETE FROM nutrition_cache")
    public suspend fun deleteAll()
}
