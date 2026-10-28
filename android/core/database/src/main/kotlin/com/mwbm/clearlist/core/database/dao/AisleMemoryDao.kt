package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.LearnedStoreLayoutEntity
import com.mwbm.clearlist.core.database.entity.ShoppingPathRecordEntity
import kotlinx.coroutines.flow.Flow

/** Trip paths and the routes learned from them (iOS `AisleMemoryService`), by lowercased store name. */
@Dao
public interface AisleMemoryDao {
    @Upsert
    public suspend fun upsertPath(path: ShoppingPathRecordEntity)

    /** A store's trips, newest first. */
    @Query("SELECT * FROM shopping_path_records WHERE storeName = :storeName ORDER BY recordedAt DESC")
    public suspend fun paths(storeName: String): List<ShoppingPathRecordEntity>

    /** Drops all but a store's [keep] newest trips (`AisleMemory.TRIPS_KEPT`). Returns the rows removed. */
    @Query(
        "DELETE FROM shopping_path_records WHERE storeName = :storeName AND id NOT IN " +
            "(SELECT id FROM shopping_path_records WHERE storeName = :storeName ORDER BY recordedAt DESC LIMIT :keep)",
    )
    public suspend fun prunePaths(
        storeName: String,
        keep: Int,
    ): Int

    @Upsert
    public suspend fun upsertLayout(layout: LearnedStoreLayoutEntity)

    @Query("SELECT * FROM learned_store_layouts WHERE storeName = :storeName ORDER BY lastUpdatedAt DESC LIMIT 1")
    public suspend fun layout(storeName: String): LearnedStoreLayoutEntity?

    @Query("SELECT * FROM learned_store_layouts WHERE storeName = :storeName ORDER BY lastUpdatedAt DESC LIMIT 1")
    public fun observeLayout(storeName: String): Flow<LearnedStoreLayoutEntity?>

    /** Every learned route, most recently updated first (iOS Settings). */
    @Query("SELECT * FROM learned_store_layouts ORDER BY lastUpdatedAt DESC")
    public fun observeLayouts(): Flow<List<LearnedStoreLayoutEntity>>

    /** Forgets a store's route and the trips behind it. */
    @Query("DELETE FROM learned_store_layouts WHERE storeName = :storeName")
    public suspend fun deleteLayout(storeName: String): Int

    @Query("DELETE FROM shopping_path_records WHERE storeName = :storeName")
    public suspend fun deletePaths(storeName: String): Int
}
