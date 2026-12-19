package com.mwbm.clearlist.di

import android.content.Context
import android.text.format.DateFormat
import androidx.lifecycle.Lifecycle
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AndroidNowNext
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.platform.NotificationAccess
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.startup.NowNextReceiver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.map
import java.time.Clock
import javax.inject.Singleton

/**
 * Now and next (holiday plan M9a §2): the feed of the account's live trips' timed plans and the notices that read it, the ongoing
 * "Next · ..." notification and the "Leave in 10 min for ..." reminders. Its alarms go to [NowNextReceiver]. One of each per process.
 */
@Module
@InstallIn(SingletonComponent::class)
object NowNextModule {
    @Provides
    @Singleton
    fun nowNextFeed(
        store: ListStore,
        auth: AuthClient,
        travel: TravelEtaStore,
        settings: AppSettings,
    ): NowNextFeed =
        NowNextFeed(
            trees = store::tripTrees,
            accountScope = auth.account.map { it.lease.scope },
            travel = travel,
            defaultMode = settings.flow(AppSetting.DEFAULT_TRAVEL_MODE),
            myUserId = { auth.currentUserId?.lowercase() },
        )

    @Provides
    @Singleton
    fun nowNextNotices(
        @ApplicationContext context: Context,
        feed: NowNextFeed,
        settings: AppSettings,
        prefs: PreferenceStore,
        travel: TravelEtaStore,
        clock: Clock,
        @ProcessLifecycle lifecycle: Lifecycle,
    ): NowNextNotices {
        val platform = AndroidNowNext(context, NowNextReceiver::class.java) { settings[AppSetting.APP_STYLE].raw }
        return NowNextNotices(
            feed = feed.data,
            surface = platform,
            leaveAlarms = platform,
            prefs = prefs,
            leaveReminders = settings.flow(AppSetting.LEAVE_REMINDERS),
            canPostOngoing = {
                ClearlistNotifications.access(context, true, ClearlistNotifications.TRIP_NOW_NEXT) ==
                    NotificationAccess.ALLOWED
            },
            canPostLeave = {
                ClearlistNotifications.access(
                    context,
                    true,
                    ClearlistNotifications.TRIP_LEAVE,
                ) == NotificationAccess.ALLOWED
            },
            isForeground = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
            travel = travel,
            clock = clock::instant,
            // The device's 24-hour setting, read each time.
            use24Hour = { DateFormat.is24HourFormat(context) },
        )
    }
}
