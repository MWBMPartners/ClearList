package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Finish after a shop, solo or combined (iOS `ShoppingTrip.finish`, ViewsShoppingModeView.swift:93-110). Of the
 * trip's lists that are still here, the first (the primary) records the trip's aisle order for its store's route
 * when it's a grocery list and at least two aisles were collected ([ShoppingTrip.pathToRecord]; Android keeps no
 * manual store layouts, so the store is the list's name); then every permanent list this user can edit keeps a
 * dated copy of what was collected in the archive and is cleared ([ListRepository.archiveTripAndClear]).
 */
public class ShoppingTripFinisher(
    private val store: ListStore,
    private val repository: ListRepository,
    private val aisleMemory: AisleMemoryStore,
    private val clock: () -> Instant = Instant::now,
) {
    /** [checkOffSequence] is the aisles in the order they were collected; [itemCount] the trip's items. */
    public suspend fun finish(
        lists: List<ClearList>,
        checkOffSequence: List<AisleCategory>,
        itemCount: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ) {
        // Sync or another device can remove a list mid-shop (iOS `ListViewSafety.isAvailable`).
        val available = lists.mapNotNull { store.list(it.key) }
        ShoppingTrip.pathToRecord(available.firstOrNull(), null, checkOffSequence, itemCount, clock())?.let { aisleMemory.recordPath(it) }
        for (list in ShoppingTrip.listsToArchive(available)) repository.archiveTripAndClear(list, zone, locale)
    }
}
