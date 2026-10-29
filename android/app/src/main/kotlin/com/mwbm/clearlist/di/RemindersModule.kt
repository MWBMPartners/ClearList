package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AlarmManagerDueReminderAlarms
import com.mwbm.clearlist.core.sync.PreferenceStore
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
 * Due-item reminders (iOS `NotificationService`'s due requests) as AlarmManager alarms, for the account signed in now,
 * and whether the app has asked to post notifications. One of each per process, used from the main thread.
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

    /** Once the person allows notifications, this device registers for shared-list alerts (iOS `enable(prompting: true)`). */
    @Provides
    @Singleton
    fun notificationPrompt(
        prefs: PreferenceStore,
        push: Provider<PushRegistration>,
        @ApplicationScope scope: CoroutineScope,
    ): NotificationPrompt = NotificationPrompt(prefs) { scope.launch { push.get().enable() } }
}
