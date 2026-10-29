package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.PurchaseHistoryEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface PurchaseHistoryDao {
    @Upsert
    public suspend fun upsert(record: PurchaseHistoryEntity)

    /** Every record, newest first (suggestions read them all; see `PurchaseHistory`). */
    @Query("SELECT * FROM purchase_history ORDER BY purchasedAt DESC")
    public suspend fun all(): List<PurchaseHistoryEntity>

    @Query("SELECT * FROM purchase_history ORDER BY purchasedAt DESC")
    public fun observeAll(): Flow<List<PurchaseHistoryEntity>>

    /** One item's records (by its lowercased, trimmed name), newest first. */
    @Query("SELECT * FROM purchase_history WHERE itemName = :itemName ORDER BY purchasedAt DESC")
    public suspend fun records(itemName: String): List<PurchaseHistoryEntity>

    @Query("DELETE FROM purchase_history WHERE id = :id")
    public suspend fun delete(id: UUID): Int

    /** The records list check-offs left (a list name); receipt lines from older iOS builds have none. */
    @Query("SELECT COUNT(*) FROM purchase_history WHERE listName IS NOT NULL")
    public fun observeCheckOffCount(): Flow<Int>

    @Query("DELETE FROM purchase_history")
    public suspend fun deleteAll(): Int
}
