package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CompanionReviews
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SyncEngineReviewBackend
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxWidgetFeed
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.widget.ResourceReviewTexts
import com.mwbm.clearlist.widget.WidgetNotices
import com.mwbm.clearlist.widget.WidgetUpdates
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.plus
import java.time.Clock
import javax.inject.Provider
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
        inbox: InboxStore,
        reviews: CompanionReviews,
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ): WidgetLists =
        WidgetLists(
            store,
            emoji,
            settings,
            auth.account.map { it.lease.scope },
            sharing = scope + io,
            engine = engine,
            auth = auth,
            // The inbox's toolbar badge (W26) and the approvals the person made from the Chores widget that the server hasn't answered (W18).
            inbox = InboxWidgetFeed.flow(settings, inbox.state),
            approved = reviews.approved,
            drawing = { name, aisle, type -> ItemIcons.library(context).drawing(name, aisle, type) },
        )

    @Provides
    @Singleton
    fun widgetNotices(
        @ApplicationContext context: Context,
    ): WidgetNotices = WidgetNotices(context)

    /**
     * The app's half of a Chores approval (W17 to W19). It reads the lists for its admin check through a [Provider], because
     * [WidgetLists] lays [CompanionReviews.approved] over them.
     */
    @Provides
    @Singleton
    fun companionReviews(
        @ApplicationContext context: Context,
        prefs: PreferenceStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        notices: WidgetNotices,
        lists: Provider<WidgetLists>,
        clock: Clock,
    ): CompanionReviews =
        CompanionReviews(
            prefs,
            SyncEngineReviewBackend(engine, auth),
            notices,
            ResourceReviewTexts(context),
            {
                lists
                    .get()
                    .data
                    .first()
                    .lists
            },
            { auth.accountScope },
            clock::instant,
        )

    @Provides
    @Singleton
    fun widgetUpdates(
        @ApplicationContext context: Context,
        lists: WidgetLists,
        prefs: PreferenceStore,
        clock: Clock,
    ): WidgetUpdates = WidgetUpdates(context, lists, prefs, clock)
}
