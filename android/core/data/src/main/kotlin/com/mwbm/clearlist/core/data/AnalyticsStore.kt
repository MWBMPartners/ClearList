package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

/**
 * What the Analytics tab and the Receipts screens read (Room implements it in `:core:database`): this device's
 * receipts, loyalty cards, household members, tracked baskets and check-offs, each again after every change to its
 * own tables only (iOS `AnalyticsView`'s `@Query`s and its `touchesAnalyticsData` save filter). All are this
 * device's, whoever is signed in, as on iOS. Deleting a receipt is the only write (iOS `ReceiptDetailView`).
 */
public interface AnalyticsStore {
    /** Every receipt with its lines, the latest receipt date first. */
    public fun receipts(): Flow<List<Receipt>>

    /** One receipt with its lines; null once it has gone (deleted here or elsewhere). */
    public fun receipt(id: UUID): Flow<Receipt?>

    /** The loyalty cards, oldest first (iOS `@Query(sort: \LoyaltyCard.createdAt)`). */
    public fun loyaltyCards(): Flow<List<LoyaltyCard>>

    /** The household, oldest first (iOS `@Query(sort: \HouseholdMember.createdAt)`). */
    public fun householdMembers(): Flow<List<HouseholdMember>>

    /** How many baskets are tracked (the overview's Basket Tracker card). */
    public fun trackedBasketCount(): Flow<Int>

    /** Every purchase ticked off on this device, newest first. */
    public fun purchaseHistory(): Flow<List<PurchaseRecord>>

    /** Receipts dated in `[from, to)`, newest first. */
    public suspend fun receiptsBetween(
        from: Instant,
        to: Instant,
    ): List<Receipt>

    /** Deletes a receipt and its lines (iOS "Delete Receipt"); nothing if it has already gone. */
    public suspend fun deleteReceipt(id: UUID)
}

/**
 * The receipt review screen's price alert (iOS `AnalyticsService.recentMedianPrices`, ServicesAnalyticsService.swift:
 * 643-674): each product's median unit price over the six calendar months before now, from one read of those
 * receipts; only products with two prices or more.
 */
public class RecentMedianPrices(
    private val store: AnalyticsStore,
    private val calendar: AnalyticsCalendar = AnalyticsCalendar(),
) {
    public suspend fun medians(
        names: Set<String>,
        now: Instant,
    ): Map<String, Double> {
        if (names.isEmpty()) return emptyMap()
        return Analytics.medianUnitPrices(store.receiptsBetween(Analytics.medianWindowStart(now, calendar), now), names)
    }

    /** One product's median (iOS `recentMedianPrice(for:)`). */
    public suspend fun median(
        name: String,
        now: Instant,
    ): Double? = medians(setOf(name), now)[name]
}
