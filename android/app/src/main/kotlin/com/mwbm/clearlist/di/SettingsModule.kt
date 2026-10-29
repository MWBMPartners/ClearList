package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SupabaseListAlertPrefsStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.ListAlerts
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

/**
 * Settings (M12a): Account's display name and Sign Out run on the main-thread [ApplicationScope] the auth client and
 * the engine are confined to, so they finish even if Settings closes first (iOS starts them in a `Task`).
 */
@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {
    @Provides
    @Singleton
    fun settingsAccount(
        auth: AuthClient,
        engine: SharedListSyncEngine,
        alerts: ListAlerts,
        @ApplicationScope scope: CoroutineScope,
    ): SettingsAccount = SettingsAccount(auth, engine, alerts, scope)

    /** Shared List Alerts (M9g): the account's choices on the server, and registering once notifications are on. */
    @Provides
    @Singleton
    fun sharedListAlertsSettings(
        rpc: SupabaseRpc,
        push: PushRegistration,
        @ApplicationScope scope: CoroutineScope,
    ): SharedListAlertsSettings = SharedListAlertsSettings(SupabaseListAlertPrefsStore(rpc), push, scope)
}
