package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.CompanionReviews
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.data.StoreWatchAdds
import com.mwbm.clearlist.core.data.WatchAddApplier
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.data.WatchLink
import com.mwbm.clearlist.core.data.WatchOperationLog
import com.mwbm.clearlist.core.data.WatchReviewApplier
import com.mwbm.clearlist.core.data.WatchToggleApplier
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.wear.DataLayerWatchLink
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Clock
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The Wear OS companion's phone side (M13d; iOS `WatchConnectivityService.shared`): one per process. A watch's tick goes
 * through [CompanionToggles], as the widget's and the shopping notification's do, on the main thread where the sync
 * engine lives. The watches themselves come from [WearPlatformModule].
 */
@Module
@InstallIn(SingletonComponent::class)
object WearModule {
    @Provides
    @Singleton
    fun watchCompanion(
        link: WatchLink,
        prefs: PreferenceStore,
        toggles: Provider<CompanionToggles>,
        auth: Provider<AuthClient>,
        shares: Provider<ShareImports>,
        reviews: Provider<CompanionReviews>,
        lists: Provider<WidgetLists>,
        clock: Clock,
    ): WatchCompanion =
        WatchCompanion(
            link = link,
            log = WatchOperationLog(prefs),
            applier =
                WatchToggleApplier {
                    request,
                    scope,
                    ->
                    withContext(Dispatchers.Main.immediate) { toggles.get().toggle(request, scope) }
                },
            accountScope = { auth.get().accountScope },
            // An add goes through the share path after the List Rules (W32); a review through the Chores widget's (W33).
            adds =
                WatchAddApplier { listId, text, scope ->
                    withContext(Dispatchers.Main.immediate) {
                        StoreWatchAdds(shares.get()) {
                            lists
                                .get()
                                .data
                                .first()
                                .lists
                        }.add(listId, text, scope)
                    }
                },
            reviews =
                WatchReviewApplier { listId, itemIds, action, scope ->
                    reviews.get().perform(
                        listId.lowercase(),
                        itemIds.map { it.lowercase() },
                        scope,
                        if (action == WatchReviewAction.REJECT) ReviewAction.REJECT else ReviewAction.CONFIRM,
                    )
                },
            clock = clock::instant,
        )
}

/** Play services' Data Layer. Robolectric has no Play services: the app's tests replace this module. */
@Module
@InstallIn(SingletonComponent::class)
object WearPlatformModule {
    @Provides
    @Singleton
    fun watchLink(
        @ApplicationContext context: Context,
    ): WatchLink = DataLayerWatchLink(context)
}
