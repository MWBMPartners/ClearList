package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseHistory
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.time.Instant

/** The purchases ticked off on this device (iOS `PurchaseHistory` rows; Room implements it). Device-only, never synced. */
public interface PurchaseHistoryStore {
    /** One item's records by its matching key ([PurchaseHistory.key]), newest first. */
    public suspend fun records(itemName: String): List<PurchaseRecord>

    /** Every record, newest first (suggestions read them all). */
    public suspend fun all(): List<PurchaseRecord>

    public suspend fun save(record: PurchaseRecord)

    public suspend fun delete(record: PurchaseRecord)
}

/**
 * Records purchases as items are ticked (iOS `PurchaseHistoryService.record` and `unrecord`): a tick saves one, and
 * unticking within 12 hours takes the newest back, so tick, untick, tick counts once. Callers decide which ticks
 * count: the list screen only on everyday grocery lists (`ListAdd.recordsPurchases`), shopping mode on any grocery
 * list, as iOS does.
 */
public class PurchaseHistoryRecorder(
    private val store: PurchaseHistoryStore,
    private val clock: () -> Instant = Instant::now,
) {
    /** After [item] on [list] was ticked or unticked; [item] is how it is now. */
    public suspend fun toggled(
        list: ClearList,
        item: ListItem,
    ) {
        val now = clock()
        if (item.isChecked) {
            store.save(PurchaseHistory.record(item, list.name, now))
        } else {
            PurchaseHistory.recordToUndo(item, store.records(PurchaseHistory.key(item.name)), now)?.let { store.delete(it) }
        }
    }
}

/** The store routes learned from shopping trips (iOS `AisleMemoryService`; Room implements it). Device-only. */
public interface AisleMemoryStore {
    /** The route learned for [storeName] (matched trimmed and lower-cased), if any (iOS `learnedLayout(for:)`). */
    public suspend fun learnedLayout(storeName: String): LearnedStoreLayout?

    /**
     * Keeps a finished trip's [path] (iOS `AisleMemoryService.recordPath`): the store keeps its newest
     * [AisleMemory.TRIPS_KEPT] trips, and from [AisleMemory.MINIMUM_TRIPS] on its route is learned again from them
     * ([AisleMemory.learn]), replacing the one it had.
     */
    public suspend fun recordPath(path: ShoppingPath)
}
