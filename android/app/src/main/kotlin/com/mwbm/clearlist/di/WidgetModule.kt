package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.widget.WidgetUpdates
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.map
import java.time.Clock
import javax.inject.Singleton

/**
 * The home-screen widget (`:widget`): the lists it shows, for the account signed in now, read from the store the
 * screens write (iOS writes them to its App Group for the widget extension), and the follower that redraws placed
 * widgets as they change. A row's tick goes through the shopping notification's [com.mwbm.clearlist.core.data.CompanionToggles]
 * ([ShoppingModule]).
 */
@Module
@InstallIn(SingletonComponent::class)
object WidgetModule {
    @Provides
    @Singleton
    fun widgetLists(
        store: ListStore,
        emoji: RememberedEmoji,
        settings: AppSettings,
        auth: AuthClient,
    ): WidgetLists = WidgetLists(store, emoji, settings, auth.account.map { it.lease.scope })

    @Provides
    @Singleton
    fun widgetUpdates(
        @ApplicationContext context: Context,
        lists: WidgetLists,
        prefs: PreferenceStore,
        clock: Clock,
    ): WidgetUpdates = WidgetUpdates(context, lists, prefs, clock)
}
