package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * The items a person typed that the suggestion bank doesn't know, learned per list type for the Quick Add chips and
 * the More sheet's "Your Items" (iOS `UserCustomItem`; Room implements it). Device-only, never synced.
 */
public interface UserCustomItemStore {
    /** [listType]'s learned items, most used first (iOS `UserCustomItem.descriptor(for:)`). */
    public suspend fun forListType(listType: ListType): List<UserCustomItem>

    /** The same, then again after every change (the More sheet's `@Query`). */
    public fun observeForListType(listType: ListType): Flow<List<UserCustomItem>>

    /**
     * Remembers a typed item (iOS `UserCustomItem.learn`): the entry with this name (ignoring case) for [listType]
     * counts one more use, else a new one starts at one. Nothing for a blank name or one the bank already has.
     */
    public suspend fun learn(
        name: String,
        emoji: String,
        category: AisleCategory,
        listType: ListType,
        now: Instant,
    )
}

/** What the add panel reads from the receipts on this device (Room implements it). */
public interface ReceiptSuggestionStore {
    /**
     * Up to [limit] receipt lines whose product key contains [key] (iOS `normalizedName.contains`, unsorted), for
     * "From receipts:".
     */
    public suspend fun linesContaining(
        key: String,
        limit: Int,
    ): List<ReceiptItem>

    /** Receipts dated in `[from, to)`, newest first, for frequently bought together. */
    public suspend fun receiptsBetween(
        from: Instant,
        to: Instant,
    ): List<Receipt>
}
