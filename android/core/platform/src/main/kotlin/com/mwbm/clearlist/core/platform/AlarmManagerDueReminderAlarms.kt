package com.mwbm.clearlist.core.platform

import com.mwbm.clearlist.core.featureslogic.ReminderAct
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import java.util.UUID

/**
 * Due reminders as AlarmManager alarms that wake the device ([DueReminderReceiver] posts the notice). An exact alarm
 * at the reminder's minute when the app may set one, as iOS fires its calendar trigger then (PLAN §9: exact alarms
 * for reminders): always before Android 12, with `SCHEDULE_EXACT_ALARM` on 12 and 13, and on 14 and later once the
 * person has allowed "Alarms & reminders". Otherwise an inexact alarm within [WINDOW] of the minute, the tightest
 * Android keeps without that permission. A reminder is named by its id, so arming it again replaces it.
 */
public class AlarmManagerDueReminderAlarms(
    private val context: Context,
    /** The receiver an alarm goes to: [DueReminderReceiver] for due items; a list's notices go to the app's own. */
    private val receiver: Class<out BroadcastReceiver> = DueReminderReceiver::class.java,
) : DueReminderAlarms {
    public companion object {
        /** An inexact reminder fires within ten minutes of its minute (Android 12's shortest alarm window). */
        public const val WINDOW: Long = 10 * 60 * 1000L

        internal const val ACTION: String = "com.mwbm.clearlist.DUE_REMINDER"
        internal const val EXTRA_ID: String = "id"
        internal const val EXTRA_TITLE: String = "title"
        internal const val EXTRA_BODY: String = "body"
        internal const val EXTRA_LIST: String = "listId"
        internal const val EXTRA_ACT: String = "act"

        /** A date reminder's buttons' data, or null for any other alarm. */
        public fun act(intent: Intent): ReminderAct? = ReminderAct.read(intent.getStringExtra(EXTRA_ACT))

        /** Whether reminders can fire on their minute now. */
        public fun canBeExact(context: Context): Boolean {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        }

        /** The notice an alarm's intent carries, or null for an intent that isn't one. */
        public fun notice(intent: Intent): Pair<String, ListNotifications.Notice>? {
            if (intent.action != ACTION) return null
            val id = intent.getStringExtra(EXTRA_ID) ?: return null
            val title = intent.getStringExtra(EXTRA_TITLE) ?: return null
            val body = intent.getStringExtra(EXTRA_BODY) ?: return null
            val list = intent.getStringExtra(EXTRA_LIST)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
            return id to ListNotifications.Notice(title, body, list)
        }
    }

    private val alarms: AlarmManager = checkNotNull(context.getSystemService(AlarmManager::class.java))

    /** One intent per reminder, told apart by its data: arming, replacing and cancelling all find it. */
    private fun intent(id: String): Intent =
        Intent(context, receiver)
            .setAction(ACTION)
            .setData(Uri.fromParts("clearlist-reminder", id, null))

    override fun arm(reminder: ListNotifications.DueReminder) {
        val intent =
            intent(reminder.id)
                .putExtra(EXTRA_ID, reminder.id)
                .putExtra(EXTRA_TITLE, reminder.notice.title)
                .putExtra(EXTRA_BODY, reminder.notice.body)
                .putExtra(EXTRA_LIST, reminder.notice.listId.toString())
                .putExtra(EXTRA_ACT, reminder.act?.encoded())
        val operation =
            PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val at = reminder.at.toEpochMilli()
        try {
            if (canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
            } else {
                alarms.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW, operation)
            }
        } catch (_: SecurityException) {
            // Exact alarms were refused between the check and the call.
            alarms.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW, operation)
        }
    }

    override fun cancel(id: String) {
        val operation =
            PendingIntent.getBroadcast(context, 0, intent(id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
        alarms.cancel(operation)
        operation.cancel()
    }
}
