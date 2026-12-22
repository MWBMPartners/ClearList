package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.data.ItemDateReminders
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListScheduleResets
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.remindingOnce
import com.mwbm.clearlist.core.designsystem.component.dateReminderWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AlarmManagerDueReminderAlarms
import com.mwbm.clearlist.core.platform.AndroidEventCountdown
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.trip.tripCancelByWords
import com.mwbm.clearlist.startup.EventCountdownReceiver
import com.mwbm.clearlist.startup.ListReminderReceiver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
        v2: V2Switch,
        @ApplicationContext context: Context,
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
            cancelByPlans = { scope -> cancelByPlans(store, v2, scope) },
            cancelByWords = { stored, at -> tripCancelByWords(context.resources, stored, at) },
            datedItems = { scope -> datedItems(store, v2, scope) },
            dated = ItemDateReminders(prefs) { role, day -> dateReminderWords(context, role, day) },
        )

    /** The items with details on the lists on Home and inside its trips and projects; nothing is read while V2 is off. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun datedItems(
        store: ListStore,
        v2: V2Switch,
        scope: String,
    ): Flow<List<Pair<ListItem, ClearList>>> =
        v2.on.distinctUntilChanged().flatMapLatest { on ->
            if (!on) return@flatMapLatest flowOf(emptyList())
            store
                .activeLists(scope)
                .map { lists -> lists.filterNot { it.isTemplate }.map { it.id } }
                .distinctUntilChanged()
                .flatMapLatest { roots ->
                    val trees =
                        roots.map { root ->
                            combine(store.observeTree(root, scope), store.observeTreeItems(root, scope)) { lists, items ->
                                lists.flatMap { list ->
                                    items[list.id].orEmpty().filter { !it.factsJson.isNullOrEmpty() }.map { it to list }
                                }
                            }
                        }
                    if (trees.isEmpty()) flowOf(emptyList()) else combine(trees) { it.toList().flatten() }
                }.combine(store.visibleItems(scope)) { dated, all ->
                    dated.remindingOnce(all.values.flatMapTo(HashSet()) { rows -> rows.map { it.id } })
                }
        }

    /** The plans with a cancel-by date on the trips on Home; nothing is read while V2 is off. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun cancelByPlans(
        store: ListStore,
        v2: V2Switch,
        scope: String,
    ): Flow<List<Pair<ListItem, ClearList>>> =
        v2.on.distinctUntilChanged().flatMapLatest { on ->
            if (!on) return@flatMapLatest flowOf(emptyList())
            store
                .activeLists(scope)
                .map { lists -> lists.filter { it.isItinerary }.map { it.id } }
                .distinctUntilChanged()
                .flatMapLatest { roots ->
                    val trips =
                        roots.map { root ->
                            combine(store.observeTree(root, scope), store.observeTreeItems(root, scope)) { lists, items ->
                                lists.flatMap { list ->
                                    items[list.id].orEmpty().filter { !it.cancelByText.isNullOrEmpty() }.map { it to list }
                                }
                            }
                        }
                    if (trips.isEmpty()) flowOf(emptyList()) else combine(trips) { it.toList().flatten() }
                }
        }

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
