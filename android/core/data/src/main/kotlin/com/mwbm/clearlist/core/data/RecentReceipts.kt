package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Receipt

/**
 * The newest receipts on this device, whoever is signed in (Room implements it in `:core:database`): what New List's
 * suggested budget averages (iOS `AnalyticsService.suggestedBudget(in:)` fetches by receipt date, newest first).
 */
public fun interface RecentReceipts {
    /** At most [limit] receipts, the latest receipt date first. */
    public suspend fun newest(limit: Int): List<Receipt>
}
