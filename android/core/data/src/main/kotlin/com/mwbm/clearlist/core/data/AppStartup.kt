package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountLease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/**
 * The work each start-up and foreground step does, one method per iOS step (ContentView.swift). [AppStartup]
 * decides when each runs and in which order; the app implements them over Room, the engine and the backend.
 */
public interface StartupSteps {
    /**
     * The first time this process is in the foreground, ends a shopping notification an earlier process left (iOS
     * `endStaleLiveActivitiesOnce`, ContentView.swift:105, :159, :260-268). Not at launch while in the background: a tap
     * on the notification can start the app just to take it.
     */
    public fun endStaleShoppingNotice()

    /** The shared-list engine: queues, realtime, then a reconcile and flush (ContentView.swift:115-117). */
    public suspend fun configureSync()

    /**
     * Seeds the starter Groceries into an empty store once per install, then removes it if an older grocery list
     * turns up (ContentView.swift:271-283). True once nothing more needs deciding.
     */
    public suspend fun seedOrSettleStarterList(): Boolean

    /** Finishes an item deletion the app died in the middle of (ServicesCompanionInbox.swift `deleteOrphanedItem`). */
    public suspend fun finishInterruptedItemDelete()

    /** Rebuilds stored product keys once per key version (ContentView.swift:120, `ReceiptMaintenance.runAtLaunch`). */
    public suspend fun runReceiptMaintenance()

    /** Archives and clears permanent lists shopped without pressing Finish, once the trip is over (ContentView.swift:302-311). */
    public suspend fun archiveEndedPermanentTrips()

    /** Sets or clears each list's completion date (ContentView.swift:445-469). */
    public suspend fun updateListCompletionDates()

    /**
     * Runs the recurring lists' resets that came due, then re-arms each list's reset and completion reminder and the due
     * items' reminders (iOS `NotificationService.reconcile`, ContentView.swift:171-173).
     */
    public suspend fun reconcileNotifications()

    /** Starts the personal backup, a no-op when signed out; it runs on its own (ContentView.swift:133-140, :178-182). */
    public fun startPersonalBackup()

    /** Shows an invite opened before signing in, for confirmation. It is not joined here. */
    public suspend fun redeemPendingInvite()

    /** Re-sends this device's push token without asking for permission (ContentView.swift:143-145). */
    public suspend fun refreshPushToken()

    /** Sends shared-list alert reports a closed app left behind, or now that the app is leaving (ContentView.swift:146, :190). */
    public fun reportListAlerts()

    /** Back in the foreground: shared lists catch up, then replay their queues (ContentView.swift:168). */
    public fun syncInForeground()

    /** Before the app is suspended: writes still waiting are saved (ContentView.swift:187). */
    public suspend fun saveBeforeSuspending()
}

/**
 * The start-up and foreground pipelines (iOS ContentView's `.task` and `.onChange(of: scenePhase)`,
 * ContentView.swift:103-192; inventory §1.4), in iOS's order. [launch] runs once per account when the app's main
 * screens appear for it, as iOS runs `.task` once per account generation; [foreground] and [background] follow the
 * app between foreground and background. Each pipeline runs only for the account it was launched for, and the
 * local steps never interleave: Room suspends where SwiftData doesn't, so two archive passes could otherwise
 * archive one trip twice.
 *
 * Ending stale Live Activities (the ongoing shopping notification) runs first, outside the pipelines, whenever the app
 * is active, as iOS's does. iOS steps with no Android counterpart are left out: reloading the remembered-emoji cache
 * (screens read Room), the debug style gallery,
 * account-data migration and the App Group inbox and its markers (pre-scope iOS data; Android's widget and share
 * target write in-process), the Keychain move of the old API key, and republishing widget and Watch snapshots (M13).
 * iOS's `NotificationService.reconcile` re-arms reminders in the foreground; [launch] does too, as alarms don't
 * survive the app being force-stopped.
 */
public class AppStartup(
    private val steps: StartupSteps,
    private val scope: CoroutineScope,
    /** A step that failed; the others still run, as iOS's steps each give up on their own (`try?`). */
    private val onStepFailed: (Exception) -> Unit = {},
    /** The account the app is working for now ([com.mwbm.clearlist.core.network.AuthClient.accountLease]). */
    private val currentLease: () -> AccountLease,
) {
    private val serial = Mutex()
    private var launchedFor: AccountLease? = null

    /** The starter list needs no further check this session (iOS `starterListSettled`, reset with the account). */
    private var starterSettled = false

    /**
     * The main screens appeared for [lease] (iOS `.task`, ContentView.swift:78-114). Runs once per account; null
     * when it already ran for [lease]. [isActive] is whether the app is in the foreground now: a launch that isn't
     * leaves the backup to the activation that follows.
     */
    public fun launch(
        lease: AccountLease,
        isActive: Boolean,
    ): Job? {
        if (isActive) steps.endStaleShoppingNotice()
        if (launchedFor == lease) return null
        launchedFor = lease
        starterSettled = false
        return scope.launch {
            val completed =
                serial.withLock {
                    runWhileCurrent(
                        lease,
                        steps::configureSync,
                        ::settleStarterList,
                        steps::finishInterruptedItemDelete,
                        steps::runReceiptMaintenance,
                        steps::archiveEndedPermanentTrips,
                        steps::reconcileNotifications,
                        steps::updateListCompletionDates,
                    )
                }
            if (!completed) return@launch
            runWhileCurrent(
                lease,
                { if (isActive) steps.startPersonalBackup() },
                steps::redeemPendingInvite,
                steps::refreshPushToken,
                steps::reportListAlerts,
            )
        }
    }

    /** The app came to the foreground (ContentView.swift:158-182). Null before the main screens have appeared. */
    public fun foreground(): Job? {
        val lease = launchedFor ?: return null
        steps.endStaleShoppingNotice()
        return scope.launch {
            val completed =
                serial.withLock {
                    runWhileCurrent(
                        lease,
                        steps::syncInForeground,
                        ::settleStarterList,
                        steps::archiveEndedPermanentTrips,
                        steps::reconcileNotifications,
                        steps::updateListCompletionDates,
                    )
                }
            if (completed) runWhileCurrent(lease, steps::startPersonalBackup)
        }
    }

    /** The app left the foreground (ContentView.swift:183-191). Null before the main screens have appeared. */
    public fun background(): Job? {
        val lease = launchedFor ?: return null
        return scope.launch { runWhileCurrent(lease, steps::saveBeforeSuspending, steps::reportListAlerts) }
    }

    private suspend fun settleStarterList() {
        if (!starterSettled) starterSettled = steps.seedOrSettleStarterList()
    }

    /** Runs [work] in order while [lease] is still the current account; false when it stopped early. */
    private suspend fun runWhileCurrent(
        lease: AccountLease,
        vararg work: suspend () -> Unit,
    ): Boolean {
        for (step in work) {
            if (currentLease() != lease) return false
            try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStepFailed(e)
            }
        }
        return true
    }
}
