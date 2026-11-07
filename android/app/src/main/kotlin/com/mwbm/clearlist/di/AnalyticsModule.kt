package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.RecentMedianPrices
import com.mwbm.clearlist.core.data.TrackedBasketStore
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomTrackedBasketStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * The Analytics tab's reads (M11a): this device's receipts, loyalty cards, household and check-offs on Room, the
 * six-month median prices the receipt review screen's price alert compares against (M11), and the Basket Tracker's
 * baskets (M11f).
 */
@Module
@InstallIn(SingletonComponent::class)
object AnalyticsModule {
    @Provides
    @Singleton
    fun analyticsStore(db: ClearlistDatabase): AnalyticsStore = RoomAnalyticsStore(db)

    @Provides
    @Singleton
    fun recentMedianPrices(store: AnalyticsStore): RecentMedianPrices = RecentMedianPrices(store)

    @Provides
    @Singleton
    fun trackedBasketStore(db: ClearlistDatabase): TrackedBasketStore = RoomTrackedBasketStore(db)
}
