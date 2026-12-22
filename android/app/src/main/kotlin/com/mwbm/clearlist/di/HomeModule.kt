package com.mwbm.clearlist.di

import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.HomeFactsFeed
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RunningLow
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.data.inbox.InboxStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.map
import java.time.Clock
import javax.inject.Singleton

/** ClearList V2's Home and its switch. */
@Module
@InstallIn(SingletonComponent::class)
object HomeModule {
    /** Offered in debug builds only until the owner approves V2 (iOS `V2Flags.isOffered`). */
    @Provides
    @Singleton
    fun v2Switch(settings: AppSettings): V2Switch = V2Switch(settings, isOffered = BuildConfig.DEBUG)

    @Provides
    @Singleton
    fun homeFeedStore(
        settings: AppSettings,
        v2: V2Switch,
        clock: Clock,
    ): HomeFeedStore = HomeFeedStore(settings, v2, clock)

    @Provides
    @Singleton
    fun homeFactsFeed(
        widgetLists: WidgetLists,
        nowNext: NowNextFeed,
        store: ListStore,
        inbox: InboxStore,
        purchases: PurchaseHistoryStore,
        settings: AppSettings,
        engine: SharedListSyncEngine,
    ): HomeFactsFeed =
        HomeFactsFeed(
            widgetData = widgetLists.scoped,
            nowNext = nowNext.data,
            trees = store::tripTrees,
            inboxToReview = inbox.state.map { it.unresolvedCount },
            purchases = purchases,
            smartSuggestions = settings.flow(AppSetting.SMART_SUGGESTIONS),
            meals = store::mealRows,
            projectLinks = engine.projectLinks.links,
        )

    @Provides
    @Singleton
    fun runningLow(
        widgetLists: WidgetLists,
        purchases: PurchaseHistoryStore,
        settings: AppSettings,
        store: HomeFeedStore,
        clock: Clock,
    ): RunningLow = RunningLow(widgetLists.scoped, purchases, settings.flow(AppSetting.SMART_SUGGESTIONS), store, clock)
}
