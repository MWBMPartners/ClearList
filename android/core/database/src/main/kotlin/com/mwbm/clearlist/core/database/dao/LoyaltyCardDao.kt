package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.LoyaltyCardEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface LoyaltyCardDao {
    @Upsert
    public suspend fun upsert(card: LoyaltyCardEntity)

    @Query("SELECT * FROM loyalty_cards WHERE id = :id")
    public suspend fun card(id: UUID): LoyaltyCardEntity?

    /** Newest first (iOS `LoyaltyCardsView`). */
    @Query("SELECT * FROM loyalty_cards ORDER BY createdAt DESC")
    public fun observeAll(): Flow<List<LoyaltyCardEntity>>

    /** Oldest first (iOS `AnalyticsView` and `ReceiptDetailView`'s `@Query(sort: \LoyaltyCard.createdAt)`). */
    @Query("SELECT * FROM loyalty_cards ORDER BY createdAt, id")
    public fun observeOldestFirst(): Flow<List<LoyaltyCardEntity>>

    @Query("DELETE FROM loyalty_cards WHERE id = :id")
    public suspend fun delete(id: UUID): Int
}
