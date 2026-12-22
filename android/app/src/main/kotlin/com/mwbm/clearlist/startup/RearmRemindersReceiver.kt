package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

/**
 * Re-arms the due reminders and the lists' own notices when Android loses or moves them: after a reboot (alarms don't survive one), a change of
 * time zone or of the clock (a reminder fires at its minute where the phone is now, as iOS's calendar trigger does),
 * the app being updated, and exact alarms being allowed (they can now fire on the minute). iOS's system keeps its
 * pending requests through all of these.
 */
@AndroidEntryPoint
class RearmRemindersReceiver : BroadcastReceiver() {
    @Inject lateinit var reminders: DueReminders

    @Inject lateinit var listReminders: ListReminders

    @Inject lateinit var eventCountdown: EventCountdownNotices

    @Inject lateinit var nowNext: NowNextNotices

    @Inject lateinit var cooking: CookingEngine

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action !in ACTIONS) return
        finishAsync(scope) {
            reminders.refresh()
            listReminders.refresh()
            eventCountdown.refresh()
            nowNext.refresh()
            // A restart clears its alarms, and starts the clock they run on again.
            cooking.restore()
        }
    }

    companion object {
        val ACTIONS: Set<String> =
            setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                // AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED (Android 12).
                "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            )
    }
}
