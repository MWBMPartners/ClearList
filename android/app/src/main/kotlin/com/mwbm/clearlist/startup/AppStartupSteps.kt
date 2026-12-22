package com.mwbm.clearlist.startup

import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListScheduleResets
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.data.PersonalBackup
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.StartupSteps
import com.mwbm.clearlist.core.database.RoomStartupMaintenance
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** The start-up steps on the app's graph: the engine, Room, the personal backup, invites, list alerts and reminders. */
@Singleton
class AppStartupSteps
    @Inject
    constructor(
        private val engine: SharedListSyncEngine,
        private val maintenance: RoomStartupMaintenance,
        private val auth: AuthClient,
        private val store: SharedListStore,
        private val prefs: PreferenceStore,
        private val rest: SupabaseRest,
        private val router: AppLinkRouter,
        private val alerts: ListAlerts,
        private val dueReminders: DueReminders,
        private val scheduleResets: ListScheduleResets,
        private val listReminders: ListReminders,
        private val eventCountdown: EventCountdownNotices,
        private val nowNext: NowNextNotices,
        private val push: PushRegistration,
        private val shoppingActivities: ShoppingActivityService,
        @param:ApplicationScope private val scope: CoroutineScope,
    ) : StartupSteps {
        override fun endStaleShoppingNotice() = shoppingActivities.endStaleOnce()

        override suspend fun configureSync() = engine.configure()

        override suspend fun seedOrSettleStarterList(): Boolean = maintenance.seedOrSettleStarterList()

        override suspend fun finishInterruptedItemDelete() = maintenance.finishInterruptedItemDelete()

        override suspend fun runReceiptMaintenance() = maintenance.rebuildProductKeysIfNeeded()

        override suspend fun archiveEndedPermanentTrips() = maintenance.archiveEndedPermanentTrips()

        override suspend fun updateListCompletionDates() = maintenance.updateListCompletionDates()

        /** iOS `NotificationService.reconcile`: the resets that came due, each list's notices, then the due items'. */
        override suspend fun reconcileNotifications() {
            scheduleResets.reconcile()
            listReminders.refresh()
            dueReminders.refresh()
            eventCountdown.refresh()
            nowNext.refresh()
        }

        /** iOS `SupabaseSyncService.syncAll` in a plain `Task`, for the account that started it. */
        override fun startPersonalBackup() {
            val lease = auth.accountLease
            scope.launch(AccountOperation(lease)) {
                try {
                    PersonalBackup.syncAll(
                        auth,
                        store,
                        prefs,
                        PersonalBackup.Uploader(rest::upsertBackupListRows, rest::upsertListItemRows, rest::probeUniversalColumns),
                        PersonalBackup.Pruner(rest::backupPrune),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Offline or refused: the next foreground tries again.
                }
            }
        }

        override suspend fun redeemPendingInvite() = router.presentStoredInvite()

        /** iOS `ListAlerts.enable(prompting: false)`: with notifications allowed, FCM's token goes to the server again. */
        override suspend fun refreshPushToken() = push.enable()

        override fun reportListAlerts() {
            alerts.reportNow()
        }

        override fun syncInForeground() = engine.handleForeground()

        /** iOS saves the model context; here the preference writes still queued go to disk (Room writes already have). */
        override suspend fun saveBeforeSuspending() = prefs.flush()
    }
