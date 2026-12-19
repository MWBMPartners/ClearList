package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AndroidShoppingNotices
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.startup.ShoppingTapReceiver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The shopping notification (iOS `ShoppingActivityService.shared`, a Live Activity there) and its rows' taps, one of
 * each per process, used from the main thread. The account the notice is for is read through a [Provider]: the auth
 * client's account transitions end the notice ([SyncModule.accountTransitions]).
 */
@Module
@InstallIn(SingletonComponent::class)
object ShoppingModule {
    @Provides
    @Singleton
    fun shoppingActivities(
        @ApplicationContext context: Context,
        settings: AppSettings,
        auth: Provider<AuthClient>,
        alerts: ListAlerts,
    ): ShoppingActivityService =
        ShoppingActivityService(
            AndroidShoppingNotices(
                context,
                { settings[AppSetting.CURRENCY_CODE] },
                ShoppingTapReceiver::class.java,
                { settings[AppSetting.APP_STYLE].raw },
            ),
            alerts,
        ) { auth.get().accountScope }

    @Provides
    @Singleton
    fun companionToggles(
        store: ListStore,
        repository: ListRepository,
        recorder: PurchaseHistoryRecorder,
        auth: AuthClient,
        activities: ShoppingActivityService,
        clock: Clock,
    ): CompanionToggles = CompanionToggles(store, repository, recorder, auth, activities, clock::instant)
}
