package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.UserCustomItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
public interface UserCustomItemDao {
    @Upsert
    public suspend fun upsert(item: UserCustomItemEntity)

    @Query("SELECT * FROM user_custom_items")
    public suspend fun all(): List<UserCustomItemEntity>

    /** One list type's learned items, most used first (iOS `UserCustomItem.forListType`). */
    @Query("SELECT * FROM user_custom_items WHERE listTypeRaw = :listTypeRaw ORDER BY useCount DESC")
    public fun observeForListType(listTypeRaw: String): Flow<List<UserCustomItemEntity>>

    /** The same, read once (the chip pool, and learning a typed item). */
    @Query("SELECT * FROM user_custom_items WHERE listTypeRaw = :listTypeRaw ORDER BY useCount DESC")
    public suspend fun forListType(listTypeRaw: String): List<UserCustomItemEntity>

    @Query("DELETE FROM user_custom_items WHERE id = :id")
    public suspend fun delete(id: String): Int
}
