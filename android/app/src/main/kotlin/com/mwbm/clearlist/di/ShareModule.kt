package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.network.AuthClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import java.time.ZoneId
import javax.inject.Singleton

/**
 * The share target (`:feature:share`, iOS ClearlistShare): a share's items and travel bookings written through the
 * one [ListRepository] in the app's process, where iOS's extension queues them for the app (PLAN §6.3).
 */
@Module
@InstallIn(SingletonComponent::class)
object ShareModule {
    @Provides
    @Singleton
    fun shareImports(
        store: ListStore,
        repository: ListRepository,
        cards: HomeCardsStore,
        auth: AuthClient,
        settings: AppSettings,
        emoji: RememberedEmoji,
        history: PurchaseHistoryStore,
        clock: Clock,
    ): ShareImports =
        ShareImports(store, repository, cards, auth, settings, emoji, history, clock::instant) {
            // Read each time: the trip's days are counted where the phone is.
            ZoneId.systemDefault()
        }
}
