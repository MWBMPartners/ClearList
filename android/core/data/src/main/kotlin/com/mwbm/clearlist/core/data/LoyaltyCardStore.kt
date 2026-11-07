package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * The loyalty cards Settings ▸ Loyalty Cards lists, adds and deletes (iOS `LoyaltyCardsView`'s `@Query` and model
 * context; Room implements it). Device-only, as on iOS. Analytics' Loyalty Points and the receipt review's Card picker
 * read the same cards ([AnalyticsStore.loyaltyCards]).
 */
public interface LoyaltyCardStore {
    /** Newest first, now and after each change (iOS `@Query(sort: \LoyaltyCard.createdAt, order: .reverse)`). */
    public fun cards(): Flow<List<LoyaltyCard>>

    /** Adds [card], or replaces the card with its id. */
    public suspend fun save(card: LoyaltyCard)

    /** Deletes the card with [id], if it's still there (a dialog may outlive it); false when it had gone. */
    public suspend fun delete(id: UUID): Boolean
}
