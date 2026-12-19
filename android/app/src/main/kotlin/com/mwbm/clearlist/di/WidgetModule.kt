package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.widget.WidgetUpdates
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.plus
import java.time.Clock
import javax.inject.Singleton

/**
 * The home-screen widget (`:widget`): the lists it shows, for the account signed in now, read from the store the
 * screens write (iOS writes them to its App Group for the widget extension), and the follower that redraws placed
 * widgets as they change. A row's tick goes through the shopping notification's [com.mwbm.clearlist.core.data.CompanionToggles]
 * ([ShoppingModule]).
 *
 * One reading of the lists is shared by all that follow them (the widget's redraws and the watch from launch, Glance's
 * sessions, Select List, the intents), for the process's life ([ApplicationScope]) but off the main thread: each write
 * is read from Room and made into snapshots once, not once per follower, and a reader that blocks the main thread for
 * the lists (a test's) can't wait on itself.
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
        engine: SharedListSyncEngine,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ): WidgetLists =
        WidgetLists(store, emoji, settings, auth.account.map { it.lease.scope }, sharing = scope + io, engine = engine, auth = auth)

    @Provides
    @Singleton
    fun widgetUpdates(
        @ApplicationContext context: Context,
        lists: WidgetLists,
        prefs: PreferenceStore,
        clock: Clock,
    ): WidgetUpdates = WidgetUpdates(context, lists, prefs, clock)
}
