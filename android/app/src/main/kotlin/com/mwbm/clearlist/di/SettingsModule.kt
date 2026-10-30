package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.AccountDeletion
import com.mwbm.clearlist.core.data.AiDataExport
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.data.SupabaseListAlertPrefsStore
import com.mwbm.clearlist.core.data.UnassignedListsBackup
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.startup.AppStartupSteps
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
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

    /**
     * Account ▸ Delete Account (M12e): Google accounts confirm with a fresh Credential Manager ID token; requests run on
     * the main-thread [ApplicationScope] the auth client is confined to, so they finish if the sheet closes.
     */
    @Provides
    @Singleton
    fun accountDeletion(
        auth: AuthClient,
        providers: SignInProviders,
        apple: AppleAccountDeletion,
        @ApplicationScope scope: CoroutineScope,
    ): AccountDeletion = AccountDeletion(auth, providers, apple, scope)

    /**
     * How an Apple account is deleted from Android: the owner/backend decision in STATUS M12e. Until it's made, the
     * sheet's stopgap (iOS's words, Android can't confirm an Apple ID yet, the support page).
     */
    @Provides
    fun appleAccountDeletion(): AppleAccountDeletion = AppleAccountDeletion.NotYet()

    /**
     * Account ▸ Back Up Unassigned Personal Lists (M12f): the lists made signed out become the account's, then the
     * start-up pipeline's personal backup runs for it.
     */
    @Provides
    @Singleton
    fun unassignedListsBackup(
        auth: AuthClient,
        lists: ListStore,
        steps: AppStartupSteps,
        @ApplicationScope scope: CoroutineScope,
    ): UnassignedListsBackup = UnassignedListsBackup(auth, lists, steps::startPersonalBackup, scope)

    /**
     * AI & Automation ▸ AI Shortcuts Pack's Share Data for AI (M12o): the AI export made when asked for, for the account
     * signed in now.
     */
    @Provides
    fun aiDataExport(
        ai: AiSettings,
        settings: AppSettings,
        lists: ListStore,
        receipts: AnalyticsStore,
        nutrition: NutritionRepository,
        auth: AuthClient,
        clock: Clock,
    ): AiDataExport = AiDataExport(ai, settings, lists, receipts, nutrition, { auth.accountScope }, clock::instant)

    /** Shared List Alerts (M9g): the account's choices on the server, and registering once notifications are on. */
    @Provides
    @Singleton
    fun sharedListAlertsSettings(
        rpc: SupabaseRpc,
        push: PushRegistration,
        @ApplicationScope scope: CoroutineScope,
    ): SharedListAlertsSettings = SharedListAlertsSettings(SupabaseListAlertPrefsStore(rpc), push, scope)
}
