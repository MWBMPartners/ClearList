package com.mwbm.clearlist.di

import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.HomeFactsFeed
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.KitchenSource
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.RunningLow
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.data.ask.AskActions
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseAskTransport
import com.mwbm.clearlist.core.network.SupabaseRest
import dagger.Lazy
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
    /**
     * Offered in debug builds and internal-testing builds only until the owner approves V2 (iOS `V2Flags.isOffered`).
     */
    @Provides
    @Singleton
    fun v2Switch(settings: AppSettings): V2Switch = V2Switch(settings, isOffered = BuildConfig.DEBUG || BuildConfig.V2_OFFERED)

    @Provides
    @Singleton
    fun homeFeedStore(
        settings: AppSettings,
        clock: Clock,
    ): HomeFeedStore = HomeFeedStore(settings, clock)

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
        homeStore: HomeFeedStore,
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
            recipes = store::recipes,
            cooked = homeStore.prefs.map { it.cooked },
        )

    /** What the kitchen hints are worked out from (ClearList V2 G3). */
    @Provides
    @Singleton
    fun kitchenSource(
        purchases: PurchaseHistoryStore,
        receipts: AnalyticsStore,
        store: ListStore,
        engine: SharedListSyncEngine,
        settings: AppSettings,
        clock: Clock,
    ): KitchenSource = KitchenSource(purchases, receipts, store, engine, { settings[AppSetting.CURRENCY_CODE] }, clock)

    /** Ask ClearList's reads and writes on this device. */
    @Provides
    @Singleton
    fun askActions(
        store: ListStore,
        repository: ListRepository,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        settings: AppSettings,
        rememberedEmoji: RememberedEmoji,
        customItems: UserCustomItemStore,
        purchases: PurchaseHistoryStore,
        clock: Clock,
        lists: Lazy<ListAboutReader>,
        receipts: AnalyticsStore,
    ): AskActions =
        AskActions(
            store,
            repository,
            engine,
            auth,
            settings,
            rememberedEmoji,
            customItems,
            purchases,
            clock,
            listAbout = lists::get,
            receiptStore = receipts,
        )

    /** The assistant for whoever is signed in; none when nobody is. */
    @Provides
    @Singleton
    fun askClients(
        rest: SupabaseRest,
        auth: AuthClient,
    ): AskClients = AskClients { if (auth.isAuthenticated) AskClient(SupabaseAskTransport(rest)) else null }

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
