package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * The Basket Tracker's baskets (iOS `TrackedBasket` and `TrackedBasketItem`, ModelsTrackedBasket.swift; Room implements
 * it in `:core:database`). They're this device's, whoever is signed in, as iOS's are (iOS also carries them through
 * iCloud, which Android has no counterpart for). The receipts they're priced from are [AnalyticsStore]'s.
 */
public interface TrackedBasketStore {
    /** Every basket with its items in the order they were added, newest basket first, again after every change. */
    public fun baskets(): Flow<List<TrackedBasket>>

    /** One basket with its items; null once it has gone (deleted here or by another screen). */
    public fun basket(id: UUID): Flow<TrackedBasket?>

    /** Stores [basket] with exactly its items (Create Basket's Save). */
    public suspend fun save(basket: TrackedBasket)

    /** Deletes a basket and its items (the swipe's Delete, confirmed); nothing if it has already gone. */
    public suspend fun delete(id: UUID)
}
