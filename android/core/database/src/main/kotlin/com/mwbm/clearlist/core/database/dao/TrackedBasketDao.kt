package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.TrackedBasketEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketItemEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketWithItems
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface TrackedBasketDao {
    @Upsert
    public suspend fun upsertBasket(basket: TrackedBasketEntity)

    @Upsert
    public suspend fun upsertItems(items: List<TrackedBasketItemEntity>)

    /** Every tracked item (the launch's product-key rebuild). */
    @Query("SELECT * FROM tracked_basket_items")
    public suspend fun allItems(): List<TrackedBasketItemEntity>

    @Query("DELETE FROM tracked_basket_items WHERE basketId = :basketId")
    public suspend fun deleteItems(basketId: UUID): Int

    /** Saves a basket with exactly these items. */
    @Transaction
    public suspend fun save(
        basket: TrackedBasketEntity,
        items: List<TrackedBasketItemEntity>,
    ) {
        upsertBasket(basket)
        deleteItems(basket.id)
        upsertItems(items)
    }

    /** Every basket, newest first (iOS `BasketTrackerView`). */
    @Transaction
    @Query("SELECT * FROM tracked_baskets ORDER BY createdAt DESC")
    public fun observeBaskets(): Flow<List<TrackedBasketWithItems>>

    /** How many baskets are tracked, again after every change (Analytics' Basket Tracker card). */
    @Query("SELECT COUNT(*) FROM tracked_baskets")
    public fun observeCount(): Flow<Int>

    @Transaction
    @Query("SELECT * FROM tracked_baskets WHERE id = :id")
    public suspend fun basket(id: UUID): TrackedBasketWithItems?

    /** One basket with its items, again after every change; null once it has gone (iOS `BasketDetailView`). */
    @Transaction
    @Query("SELECT * FROM tracked_baskets WHERE id = :id")
    public fun observeBasket(id: UUID): Flow<TrackedBasketWithItems?>

    /** Deletes a basket and its items. */
    @Query("DELETE FROM tracked_baskets WHERE id = :id")
    public suspend fun delete(id: UUID): Int

    @Query("DELETE FROM tracked_basket_items WHERE id = :id")
    public suspend fun deleteItem(id: UUID): Int
}
