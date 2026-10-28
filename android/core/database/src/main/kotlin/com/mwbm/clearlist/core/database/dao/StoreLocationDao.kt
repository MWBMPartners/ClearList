package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.StoreLocationEntity
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

@Dao
public interface StoreLocationDao {
    @Upsert
    public suspend fun upsert(store: StoreLocationEntity)

    @Query("SELECT * FROM store_locations WHERE id = :id")
    public suspend fun store(id: UUID): StoreLocationEntity?

    /** Most recently visited first, never-visited last (iOS `StoreLocationsView`). */
    @Query("SELECT * FROM store_locations ORDER BY lastVisitedAt DESC")
    public suspend fun all(): List<StoreLocationEntity>

    @Query("SELECT * FROM store_locations ORDER BY lastVisitedAt DESC")
    public fun observeAll(): Flow<List<StoreLocationEntity>>

    @Query("UPDATE store_locations SET lastVisitedAt = :at WHERE id = :id")
    public suspend fun markVisited(
        id: UUID,
        at: Instant,
    ): Int

    @Query("DELETE FROM store_locations WHERE id = :id")
    public suspend fun delete(id: UUID): Int
}
