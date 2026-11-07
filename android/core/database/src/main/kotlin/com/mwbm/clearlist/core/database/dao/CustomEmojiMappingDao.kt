package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import kotlinx.coroutines.flow.Flow

@Dao
public interface CustomEmojiMappingDao {
    @Upsert
    public suspend fun upsert(mapping: CustomEmojiMappingEntity)

    /** Every mapping, most recently chosen first (`EmojiMemory.remembered` keeps the first per name). */
    @Query("SELECT * FROM custom_emoji_mappings ORDER BY updatedAt DESC")
    public suspend fun all(): List<CustomEmojiMappingEntity>

    @Query("SELECT * FROM custom_emoji_mappings ORDER BY updatedAt DESC")
    public fun observeAll(): Flow<List<CustomEmojiMappingEntity>>

    /** Forgets every emoji chosen for a (lowercased, trimmed) name. */
    @Query("DELETE FROM custom_emoji_mappings WHERE itemName = :itemName")
    public suspend fun deleteForItemName(itemName: String): Int
}
