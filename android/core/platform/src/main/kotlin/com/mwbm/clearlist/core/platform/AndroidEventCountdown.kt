package com.mwbm.clearlist.core.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.data.CountdownEvent
import com.mwbm.clearlist.core.data.EventCountdownSurface
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import java.time.Instant
import java.util.UUID

/**
 * The final hour before a list's event as an ongoing notification (iOS's Live Activity, ServicesEventCountdownActivity
 * .swift, EventCountdownActivityWidget.swift:56-69): "Starts soon · {name}" over a chronometer counting down to the
 * event (`setUsesChronometer` + `setChronometerCountDown` + `setWhen`), the list's emoji and accent colour, quiet, and
 * timed out when the event arrives. Named by the list's id, so it updates in place and one list's never replaces
 * another's. An alarm at T-60 min (exact when the app may set one, else a ten-minute window, as due reminders do) wakes [receiver] to post it, and one at the event's moment wakes it to hand over to the next event; the notification
 * permission being off plays the part of Live Activities being off, and nothing is posted.
 */
public class AndroidEventCountdown(
    private val context: Context,
    /** The receiver the T-60 alarm goes to: the app's own, which asks [com.mwbm.clearlist.core.data.EventCountdownNotices] to look again. */
    private val receiver: Class<out BroadcastReceiver>,
    /** The app's style (`AppStyle.raw`): the list's colour is the style's shade of it (docs/widgets/DESIGN.md §6.3). */
    private val styleRaw: () -> String = { ClearlistStyle.NATIVE.raw },
) : EventCountdownSurface {
    public companion object {
        public const val ACTION: String = "com.mwbm.clearlist.EVENT_COUNTDOWN"
        private const val NOTIFICATION_ID: Int = 5
    }

    private val alarms: AlarmManager = checkNotNull(context.getSystemService(AlarmManager::class.java))

    override fun post(event: CountdownEvent) {
        ClearlistNotifications.createChannels(context)
        if (!ClearlistNotifications.canPost(context)) return
        val remaining = event.date.toEpochMilli() - System.currentTimeMillis()
        if (remaining <= 0) return
        val tap = UUID.fromString(event.id).let { ClearlistNotifications.openListPending(context, it) }
        val notification =
            NotificationCompat
                .Builder(context, ClearlistNotifications.EVENT_COUNTDOWN)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(context.getString(R.string.event_countdown_title, event.name))
                .setContentText(event.emoji)
                .setColor(NoticeColors.accent(context, event.accentColorHex, styleRaw(), 0))
                .setWhen(event.date.toEpochMilli())
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setTimeoutAfter(remaining)
                .setContentIntent(tap)
                .build()
        try {
            NotificationManagerCompat.from(context).notify(event.id, NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    override fun cancel(id: String) {
        NotificationManagerCompat.from(context).cancel(id, NOTIFICATION_ID)
    }

    private fun intent(id: String): Intent =
        Intent(context, receiver).setAction(ACTION).setData(Uri.fromParts("clearlist-event-countdown", id, null))

    override fun arm(
        id: String,
        at: Instant,
    ) {
        val operation =
            PendingIntent.getBroadcast(
                context,
                0,
                intent(id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val millis = at.toEpochMilli()
        // The due-reminder policy (AlarmManagerDueReminderAlarms.arm): exact when allowed, else a window of ten minutes.
        // An allow-while-idle alarm may be deferred past the event, and then the notice never shows.
        try {
            if (AlarmManagerDueReminderAlarms.canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, operation)
            } else {
                alarms.setWindow(AlarmManager.RTC_WAKEUP, millis, AlarmManagerDueReminderAlarms.WINDOW, operation)
            }
        } catch (_: SecurityException) {
            // Exact alarms were refused between the check and the call.
            alarms.setWindow(AlarmManager.RTC_WAKEUP, millis, AlarmManagerDueReminderAlarms.WINDOW, operation)
        }
    }

    override fun disarm(id: String) {
        val operation =
            PendingIntent.getBroadcast(context, 0, intent(id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
        alarms.cancel(operation)
        operation.cancel()
    }
}
