package com.mwbm.clearlist.core.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import com.mwbm.clearlist.core.data.cooking.CookingAlerts
import com.mwbm.clearlist.core.featureslogic.CookClock

/**
 * The cooking timers as AlarmManager alarms on the clock since boot, so a change of the phone's time or zone moves none.
 * Exact when the app may set exact alarms, as due reminders are ([AlarmManagerDueReminderAlarms]); otherwise within its
 * ten-minute window, which Doze can stretch. The open cooking screen announces a timer itself when it runs out.
 */
public class AlarmManagerCookingAlerts(
    private val context: Context,
    /** The receiver an alarm goes to: the app's own, which asks the engine. */
    private val receiver: Class<out BroadcastReceiver>,
) : CookingAlerts {
    private val alarms: AlarmManager = checkNotNull(context.getSystemService(AlarmManager::class.java))

    private fun intent(id: String): Intent =
        Intent(context, receiver)
            .setAction(ACTION)
            .setData(Uri.fromParts("clearlist-cook", id, null))

    override fun arm(
        id: String,
        seconds: Long,
    ) {
        // Made now, so a person can set how it sounds before the first one.
        ClearlistNotifications.createCookingChannel(context)
        val operation =
            PendingIntent.getBroadcast(
                context,
                0,
                intent(id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val at = SystemClock.elapsedRealtime() + seconds * 1000
        val window = AlarmManagerDueReminderAlarms.WINDOW
        try {
            if (AlarmManagerDueReminderAlarms.canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, operation)
            } else {
                alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, window, operation)
            }
        } catch (_: SecurityException) {
            // Exact alarms were refused between the check and the call.
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, window, operation)
        }
    }

    override fun cancel(id: String) {
        val operation =
            PendingIntent.getBroadcast(context, 0, intent(id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
        alarms.cancel(operation)
        operation.cancel()
    }

    override fun post(id: String) {
        ClearlistNotifications.postCookingTimer(context, id)
    }

    public companion object {
        public const val ACTION: String = "com.mwbm.clearlist.COOKING_TIMER"
    }
}

/** The phone's clocks for cooking: its time, the time since it started (which goes on in sleep), and which start that was. */
public object AndroidCookClock {
    public fun read(context: Context): CookClock =
        CookClock(
            wall = System.currentTimeMillis() / 1000,
            mono = SystemClock.elapsedRealtime() / 1000,
            boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0).toString(),
        )
}
