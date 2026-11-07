package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListSchedule
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

/**
 * Recurring lists' resets that came due while the app was away (iOS `NotificationService.reconcile`,
 * ServicesNotificationService.swift:186-205, run as the app comes to the foreground): each recurring list the account
 * sees, not archived, whose latest reset since its last one (else since it was made) has passed is reset
 * ([ListRepository.resetForNewCycle]): what was ticked before that reset is unticked, keeping the items and who's
 * doing them. A shared list resets only on its owner's devices, for everyone ([ListSchedule.resetsHere]); its members'
 * schedules there only remind. At most one reset per cycle, so the owner's two devices change nothing more.
 */
public class ListScheduleResets(
    /** The lists [scope] sees that recur or remind and aren't archived ([ListStore.scheduledLists]). */
    private val scheduledLists: (scope: String) -> Flow<List<Pair<ClearList, List<ListItem>>>>,
    /** The account's scope now. */
    private val accountScope: () -> String,
    private val repository: ListRepository,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Resets every list whose reset is due now; returns how many were reset. */
    public suspend fun reconcile(): Int {
        val now = clock()
        val zone = zone()
        var reset = 0
        for ((list, _) in scheduledLists(accountScope()).first()) {
            val due = ListSchedule.dueReset(list, now, zone) ?: continue
            if (repository.resetForNewCycle(list, due) != null) reset++
        }
        return reset
    }
}
