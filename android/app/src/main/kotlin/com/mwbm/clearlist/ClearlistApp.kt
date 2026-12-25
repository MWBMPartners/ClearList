package com.mwbm.clearlist

import android.app.Application
import android.content.res.Configuration
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.data.WatchLooks
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxCaptureTemp
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.designsystem.AppLocales
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.platform.InboxRefreshRuntime
import com.mwbm.clearlist.core.platform.InboxRefreshScheduler
import com.mwbm.clearlist.core.platform.InboxUploadRuntime
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.di.ApplicationScope
import com.mwbm.clearlist.feature.inbox.InboxOriginals
import com.mwbm.clearlist.feature.settings.removeStaleInboxExports
import com.mwbm.clearlist.shortcuts.LauncherShortcuts
import com.mwbm.clearlist.startup.CookingSurface
import com.mwbm.clearlist.widget.WidgetUpdates
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** The application (iOS `ClearlistApp`). Hilt's component graph starts here. */
@HiltAndroidApp
class ClearlistApp : Application() {
    @Inject lateinit var restoreAtLaunch: RestoreAtLaunch

    @Inject lateinit var dueReminders: DueReminders

    @Inject lateinit var listReminders: ListReminders

    @Inject lateinit var eventCountdown: EventCountdownNotices

    @Inject lateinit var nowNext: NowNextNotices

    @Inject lateinit var widgetUpdates: WidgetUpdates

    @Inject lateinit var location: LocationService

    @Inject lateinit var launcherShortcuts: LauncherShortcuts

    @Inject lateinit var watchCompanion: WatchCompanion

    @Inject lateinit var widgetLists: WidgetLists

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var preferences: PreferenceStore

    @Inject lateinit var nowNextFeed: NowNextFeed

    // Built when the first upload runs, not at launch.
    @Inject lateinit var inboxUploader: Lazy<InboxUploader>

    @Inject lateinit var inboxAccounts: InboxAccountLifecycle

    // Built when first used: the foreground poll and an upload's end read the state, and apply what is approved.
    @Inject lateinit var inboxStore: Lazy<InboxStore>

    @Inject lateinit var listAbout: Lazy<ListAboutReader>

    @Inject lateinit var inboxOriginals: Lazy<InboxOriginals>

    @Inject lateinit var listStore: Lazy<ListStore>

    @Inject lateinit var auth: AuthClient

    @Inject lateinit var v2Switch: V2Switch

    @Inject lateinit var cooking: Lazy<CookingEngine>

    @Inject lateinit var cookingLauncher: CookingLauncher

    @Inject lateinit var cookingSurface: CookingSurface

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        // Dates, numbers and money in English with the person's region, as on iOS (M14b): the JVM modules format with
        // the default locale, which Android sets from the device's.
        AppLocales.setDefault(this)
        // An error shown as a plain sentence leaves its class name in the log, never its text, which can hold a host or a person's words
        // (iOS `ErrorText`, Logger category "Errors"; GDPR sweep DEV-09). `ErrorText` passes only the class, in every build.
        ErrorText.log = { Log.w("ClearlistErrors", it) }
        // The Smart Inbox's background upload (WorkManager makes its worker by class name) finds the uploader here.
        InboxUploadRuntime.install { inboxUploader.get() }
        InboxUploadRuntime.onDrained { inboxStore.get().afterUpload() }
        // Signed in: this device's capture key is registered (and again after a 401); an account that leaves takes its outbox and key.
        inboxAccounts.follow()
        // And the inbox is read about every four hours while the app is closed, while there is smart filing and an account.
        followInboxRefresh()
        // The items' pictures and kinds, read before a list or the inbox first asks (iOS `ItemIcons.load`).
        scope.launch(Dispatchers.IO) { ItemIcons.kinds(this@ClearlistApp) }
        // A Smart Inbox export left in the cache when the app was closed with the share sheet open (it holds the person's data).
        scope.launch(Dispatchers.IO) {
            removeStaleInboxExports(this@ClearlistApp)
            // P1-L4: a previewed original a closed app left in the cache.
            inboxOriginals.get().removeAll()
            // S2-22: at launch no capture is running, so every copy the in-app capture left (a crash, a kill) goes, and nothing else.
            InboxCaptureTemp.sweep(cacheDir)
            // A month-old photo position goes whether or not another photo is ever taken.
            CaptureLocationStore.prune(preferences)
        }
        // The app in front reads the inbox's state (iOS ContentView, scenePhase .active): register a key, send the outbox, poll.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    // Off, only the outbox is sent (iOS `foregroundIfEnabled`).
                    scope.launch {
                        inboxStore.get().foreground(smartFilingOn = InboxSmartFiling.isEnabled(settings))
                        // Nothing unless the person turned on Let the AI See My Lists.
                        listAbout.get().comeForward()
                    }
                    // A timer whose alarm Android held back is announced, and a day-old session goes.
                    cooking.get().restore()
                }
            },
        )
        // Before any screen or worker reads data restored from a backup or another phone.
        restoreAtLaunch.start()
        // Lists, their names and what is on them: the menu the server holds follows, once the person has let the AI see them.
        listAbout.get().follow(
            auth.account.map { it.lease.scope }.distinctUntilChanged().flatMapLatest { account ->
                combine(listStore.get().activeLists(account), listStore.get().visibleItems(account)) { _, _ -> }
            },
        )
        followCooking()
        // The step in hand away from the cooking screen, and what was cooked.
        cookingSurface.follow()
        // The kinds of notification, each with its own switch in Android's settings.
        ClearlistNotifications.createChannels(this)
        // Due reminders follow the lists from now on: a ticked, deleted or given-away item's goes.
        dueReminders.follow(scope)
        // And each list's own notices: a schedule set, the last item ticked, a list archived.
        listReminders.follow(scope)
        // And the final hour before a list's event: a countdown notification, posted by an alarm at T-60 or as lists change.
        eventCountdown.follow(scope)
        // And a trip's next plan: the ongoing notification in the hour before you must leave, and "Leave in 10 min for ..." reminders.
        nowNext.follow(scope)
        // Placed widgets redraw as the lists change (iOS reloads its widget timelines when the App Group's lists do).
        widgetUpdates.follow(scope)
        // The stores' geofences, set at every launch as iOS registers its regions when the location manager starts
        // (a store-arrival relaunch included): Android drops them with cleared data or Play services' own.
        scope.launch { location.register() }
        // The launcher's shortcuts follow AI & Automation (iOS's intents refuse while it's off).
        launcherShortcuts.follow(scope, widgetLists.scoped)
        // A paired watch gets the widget's lists as they change (iOS sends the Watch its App Group snapshot).
        watchCompanion.follow(widgetLists.scoped, scope, WatchLooks.flow(settings, nowNextFeed.data), cookingSurface.glance)
    }

    /** The background pull of inbox state (iOS `InboxBackgroundRefresh`): what it does, and when it is scheduled. */
    private fun followInboxRefresh() {
        InboxRefreshRuntime.install(
            enabled = { InboxSmartFiling.isEnabled(settings) },
            scope = { auth.accountScope.takeIf { auth.isAuthenticated } },
        ) { account ->
            // In the app's own scope, on the main thread as the foreground's: a stopped worker never cuts off an apply, or a
            // refresh the app in front has joined.
            scope
                .async {
                    // Waiting captures go first; a send that fails never holds up the read.
                    try {
                        withContext(Dispatchers.IO) { inboxUploader.get().drain(account) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Still saved on the device, for the upload worker.
                    }
                    inboxStore.get().refresh()
                }.await()
        }
        InboxRefreshScheduler.follow(
            this,
            combine(InboxSmartFiling.flow(settings), auth.account) { on, account -> on && account.isAuthenticated },
            scope,
        )
    }

    /**
     * Cooking's alarms follow the account and ClearList V2's switch: off, or for someone else, none stays set; and another
     * account's session leaves the screen.
     */
    private fun followCooking() {
        scope.launch {
            var account: String? = null
            combine(auth.account.map { it.lease.scope }, v2Switch.on, ::Pair).distinctUntilChanged().collect { (now, _) ->
                if (account != null && account != now) cookingLauncher.close()
                account = now
                cooking.get().restore()
            }
        }
    }

    /** Android sets the default locale from the device's again before telling the application of a new configuration. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocales.setDefault(this)
    }
}
