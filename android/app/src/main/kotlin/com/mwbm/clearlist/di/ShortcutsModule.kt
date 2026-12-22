package com.mwbm.clearlist.di

import android.content.Context
import android.icu.text.ListFormatter
import com.mwbm.clearlist.core.data.AiDataExport
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ClearlistIntents
import com.mwbm.clearlist.core.data.ClearlistLocalApi
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.IntentData
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.data.ShortcutLinks
import com.mwbm.clearlist.core.data.ShortcutRunner
import com.mwbm.clearlist.core.data.StoreClearlistLocalApi
import com.mwbm.clearlist.core.data.StoreIntentData
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.shortcuts.LauncherShortcuts
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import java.time.Clock
import java.time.ZoneId
import javax.inject.Singleton

/**
 * Launcher shortcuts and App Actions (M13c; iOS's App Shortcuts and App Intents): the intents run in the app's process
 * over the lists the widget reads and the AI export, and change the lists through the share target's and the widget's
 * paths ([StoreClearlistLocalApi]); a shortcut link runs through [ShortcutRunner], whose reply the shell shows.
 */
@Module
@InstallIn(SingletonComponent::class)
object ShortcutsModule {
    @Provides
    @Singleton
    fun intentData(
        widgetLists: WidgetLists,
        export: AiDataExport,
    ): IntentData = StoreIntentData(widgetLists, export)

    @Provides
    @Singleton
    fun clearlistLocalApi(
        shares: ShareImports,
        toggles: CompanionToggles,
        repository: ListRepository,
        emoji: RememberedEmoji,
        settings: AppSettings,
        auth: AuthClient,
        clock: Clock,
    ): ClearlistLocalApi = StoreClearlistLocalApi(shares, toggles, repository, emoji, settings, auth, clock::instant)

    /** Names are joined in the phone's language (iOS `ListFormatter`; Android's ICU has the same CLDR patterns). */
    @Provides
    @Singleton
    fun clearlistIntents(
        ai: AiSettings,
        data: IntentData,
        api: ClearlistLocalApi,
        settings: AppSettings,
        clock: Clock,
    ): ClearlistIntents =
        ClearlistIntents(
            ai,
            data,
            api,
            currency = { settings[AppSetting.CURRENCY_CODE] },
            joinNames = { ListFormatter.getInstance().format(it) },
            clock = clock::instant,
            // Read each time: a trip's days are counted where the phone is.
            zone = { ZoneId.systemDefault() },
        )

    @Provides
    @Singleton
    fun shortcutRunner(intents: ClearlistIntents): ShortcutRunner = ShortcutRunner(intents)

    @Provides
    fun shortcutLinks(runner: ShortcutRunner): ShortcutLinks = runner

    @Provides
    @Singleton
    fun launcherShortcuts(
        @ApplicationContext context: Context,
        ai: AiSettings,
        @IoDispatcher io: CoroutineDispatcher,
        v2: V2Switch,
    ): LauncherShortcuts = LauncherShortcuts(context, ai, io, v2.on)
}
