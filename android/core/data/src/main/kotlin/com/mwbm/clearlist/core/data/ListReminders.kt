package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ListSchedule
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Each list's own notices (iOS `NotificationService.refresh` and `scheduleReminder`, ServicesNotificationService.swift:
 * 49-122): "Your list has reset — time to get everything ready." at each reset of a recurring list, and the completion
 * reminder ("Check you have everything on your list.", or for a one-time reminder how many are still unticked) while
 * something is left to tick, on the lists the account sees that aren't archived ([ListNotifications.reset],
 * [ListNotifications.reminder]). iOS's repeating calendar requests fire on their own for ever; Android's alarms fire
 * once, so each notice is armed at its next time ([ListSchedule]'s `RepeatingTime.nextAfter`, Apple's `.nextTime`),
 * and armed again for the time after once it has fired ([refresh] from the alarm's receiver).
 *
 * [refresh] re-arms them all (iOS `reconcile` on foreground, here also at launch, after a reboot, a time-zone or clock
 * change, an update, and when one fires). [follow] keeps them in step with the store in between, as iOS's Schedule
 * sheet re-arms a list's (`apply`) and its screen cancels a finished list's reminder (`cancelReminderIfComplete`): a
 * schedule set or changed, the last item ticked, one unticked, a list archived or deleted, another account signed in.
 * What's armed is recorded on this device (`clearlist.listReminders.armed`, never backed up), so a notice no longer
 * wanted is cancelled even after a restart. Use from one thread.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
public class ListReminders(
    /** The lists [scope] sees that recur or remind and aren't archived, each with its items ([ListStore.scheduledLists]). */
    private val scheduledLists: (scope: String) -> Flow<List<Pair<ClearList, List<ListItem>>>>,
    /** The account's scope now, then each change. */
    private val accountScope: Flow<String>,
    private val alarms: DueReminderAlarms,
    prefs: PreferenceStore,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    public companion object {
        /** The list notices armed now, by id (this device only: never backed up). */
        public const val KEY: String = "clearlist.listReminders.armed"
    }

    private val ledger = ArmedReminders(prefs, KEY, alarms)

    /** The notices armed now, soonest first, as recorded. */
    public val armed: List<ListNotifications.DueReminder> get() = ledger.armed

    /** Re-arms every list's notices for the account now: the ones no longer wanted go, the rest are armed afresh. */
    public suspend fun refresh() {
        val scope = accountScope.first()
        ledger.apply(plan(scheduledLists(scope).first()), rearmAll = true)
    }

    /** Follows the store and the account from now on, arming and cancelling what changed. */
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            accountScope
                .distinctUntilChanged()
                .flatMapLatest { account -> scheduledLists(account) }
                .debounce(DueReminders.SETTLE)
                .map { lists -> plan(lists) }
                .distinctUntilChanged()
                .collect { ledger.apply(it, rearmAll = false) }
        }

    private fun plan(lists: List<Pair<ClearList, List<ListItem>>>): List<ListNotifications.DueReminder> {
        val now = clock()
        val zone = zone()
        return lists
            .flatMap { (list, items) ->
                listOfNotNull(
                    ListNotifications.reset(list)?.let { (notice, trigger) ->
                        armed(ListNotifications.resetId(list.id), notice, trigger, now, zone)
                    },
                    ListNotifications.reminder(list, items, now)?.let { (notice, trigger) ->
                        armed(ListNotifications.reminderId(list.id), notice, trigger, now, zone)
                    },
                )
            }.sortedBy { it.at }
    }

    private fun armed(
        id: String,
        notice: ListNotifications.Notice,
        trigger: ListNotifications.Trigger,
        now: Instant,
        zone: ZoneId,
    ): ListNotifications.DueReminder? {
        val at =
            when (trigger) {
                // iOS's repeating trigger: in a month without its day of the month, the 1st after it at its time.
                is ListNotifications.Trigger.Repeating -> trigger.time.nextTriggerAfter(now, zone)
                // iOS's one-time trigger matches the date's year to minute: it fires as that minute starts, and not at
                // all once the minute has begun.
                is ListNotifications.Trigger.Once ->
                    trigger.at
                        .atZone(zone)
                        .truncatedTo(ChronoUnit.MINUTES)
                        .toInstant()
                        .takeIf { it > now }
            } ?: return null
        return ListNotifications.DueReminder(id, notice, at)
    }
}
