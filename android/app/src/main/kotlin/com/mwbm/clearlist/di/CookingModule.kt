package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.cooking.CookingStore
import com.mwbm.clearlist.core.data.cooking.SupabaseCookingTransport
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.platform.AlarmManagerCookingAlerts
import com.mwbm.clearlist.core.platform.AndroidCookClock
import com.mwbm.clearlist.core.platform.CookingNowNotice
import com.mwbm.clearlist.startup.CookingAlarmReceiver
import com.mwbm.clearlist.startup.CookingSurface
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.io.File
import javax.inject.Singleton

/** Cooking and Cooking together (ClearList V2 P6-4, P6-5). */
@Module
@InstallIn(SingletonComponent::class)
object CookingModule {
    @Provides
    @Singleton
    fun cookingLauncher(): CookingLauncher = CookingLauncher()

    @Provides
    @Singleton
    fun cookingSurface(
        @ApplicationContext context: Context,
        engine: Lazy<CookingEngine>,
        homeFeed: Lazy<HomeFeedStore>,
        @ApplicationScope scope: CoroutineScope,
    ): CookingSurface =
        CookingSurface(
            CookingNowNotice(context, CookingAlarmReceiver::class.java),
            engine,
            homeFeed,
            scope,
        )

    @Provides
    @Singleton
    fun cookingEngine(
        @ApplicationContext context: Context,
        auth: AuthClient,
        rest: SupabaseRest,
        v2: V2Switch,
        @ApplicationScope scope: CoroutineScope,
    ): CookingEngine =
        CookingEngine(
            // Not backed up: a session is this phone's, and its timers mean nothing on another.
            store = CookingStore(File(context.noBackupFilesDir, "Cooking")),
            clock = { AndroidCookClock.read(context) },
            alerts = AlarmManagerCookingAlerts(context, CookingAlarmReceiver::class.java),
            transport = SupabaseCookingTransport(rest),
            account = { auth.accountScope },
            enabled = { v2.isOn },
            work = scope,
        )
}
