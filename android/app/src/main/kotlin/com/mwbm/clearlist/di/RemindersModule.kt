package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListScheduleResets
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AlarmManagerDueReminderAlarms
import com.mwbm.clearlist.core.platform.AndroidEventCountdown
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.startup.EventCountdownReceiver
import com.mwbm.clearlist.startup.ListReminderReceiver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZoneId
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Due-item reminders and each list's reset and completion reminder (iOS `NotificationService`'s requests) as
 * AlarmManager alarms, for the account signed in now; the resets that came due; and whether the app has asked to post
 * notifications. One of each per process, used from the main thread.
 */
@Module
@InstallIn(SingletonComponent::class)
object RemindersModule {
    @Provides
    @Singleton
    fun dueReminderAlarms(
        @ApplicationContext context: Context,
    ): DueReminderAlarms = AlarmManagerDueReminderAlarms(context)

    @Provides
    @Singleton
    fun dueReminders(
        store: ListStore,
        auth: AuthClient,
        alarms: DueReminderAlarms,
        prefs: PreferenceStore,
        clock: Clock,
    ): DueReminders =
        DueReminders(
            dueItems = store::dueItems,
            accountScope = auth.account.map { it.lease.scope },
            myUserId = { auth.currentUserId },
            alarms = alarms,
            prefs = prefs,
            clock = clock::instant,
            // Read each time: a time-zone change moves the reminders' minutes.
            zone = ZoneId::systemDefault,
        )

    /** A list's notices go to [ListReminderReceiver], which posts them on Reminders and arms the next. */
    @Provides
    @Singleton
    fun listReminders(
        @ApplicationContext context: Context,
        store: ListStore,
        auth: AuthClient,
        prefs: PreferenceStore,
        clock: Clock,
    ): ListReminders =
        ListReminders(
            scheduledLists = store::scheduledLists,
            accountScope = auth.account.map { it.lease.scope },
            alarms = AlarmManagerDueReminderAlarms(context, ListReminderReceiver::class.java),
            prefs = prefs,
            clock = clock::instant,
            // Read each time: a time-zone change moves the notices to their times there.
            zone = ZoneId::systemDefault,
        )

    /** The final-hour countdown notification; its T-60 alarm goes to [EventCountdownReceiver]. */
    @Provides
    @Singleton
    fun eventCountdownNotices(
        @ApplicationContext context: Context,
        store: ListStore,
        auth: AuthClient,
        prefs: PreferenceStore,
        settings: AppSettings,
        clock: Clock,
    ): EventCountdownNotices =
        EventCountdownNotices(
            activeLists = store::activeLists,
            accountScope = auth.account.map { it.lease.scope },
            surface = AndroidEventCountdown(context, EventCountdownReceiver::class.java) { settings[AppSetting.APP_STYLE].raw },
            prefs = prefs,
            clock = clock::instant,
        )

    @Provides
    @Singleton
    fun listScheduleResets(
        store: ListStore,
        auth: AuthClient,
        repository: ListRepository,
        clock: Clock,
    ): ListScheduleResets =
        ListScheduleResets(
            scheduledLists = store::scheduledLists,
            accountScope = { auth.account.value.lease.scope },
            repository = repository,
            clock = clock::instant,
            zone = ZoneId::systemDefault,
        )

    /** Once the person allows notifications, this device registers for shared-list alerts (iOS `enable(prompting: true)`). */
    @Provides
    @Singleton
    fun notificationPrompt(
        prefs: PreferenceStore,
        push: Provider<PushRegistration>,
        @ApplicationScope scope: CoroutineScope,
    ): NotificationPrompt = NotificationPrompt(prefs) { scope.launch { push.get().enable() } }
}
