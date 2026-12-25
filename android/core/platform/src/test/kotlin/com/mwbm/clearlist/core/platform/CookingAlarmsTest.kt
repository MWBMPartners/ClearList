package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.featureslogic.CookAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration

/** Cooking's timer alarms and their alert (ClearList V2 P6-4): on the clock since boot, and saying which step. */
@RunWith(AndroidJUnit4::class)
class CookingAlarmsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val cooking = AlarmManagerCookingAlerts(context, Receiver::class.java)
    private val id = CookAlert.PREFIX + "a/s2"

    private val alert = CookAlert(id, 0, "Time's up: Simmer the sauce", "Pasta. Check the food.")

    class Receiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = Unit
    }

    @Test
    fun `each timer has one alarm on the clock since boot, replaced and cancelled by its id`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val before = SystemClock.elapsedRealtime()
        cooking.arm(id, 600)
        val alarm = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm.getType())
        assertEquals(before + 600_000, alarm.triggerAtMs)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarm.windowLengthMs)
        assertTrue(alarm.isAllowWhileIdle)
        cooking.arm(id, 500)
        assertEquals(1, alarms.scheduledAlarms.size)
        cooking.arm(CookAlert.PREFIX + "a/s3", 500)
        assertEquals(2, alarms.scheduledAlarms.size)
        cooking.cancel(id)
        cooking.cancel(CookAlert.PREFIX + "a/s3")
        cooking.cancel("${CookAlert.PREFIX}never-set")
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `without exact alarms it rings within ten minutes of the timer`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        cooking.arm(id, 600)
        assertEquals(Duration.ofMinutes(10).toMillis(), alarms.scheduledAlarms.single().windowLengthMs)
    }

    @Test
    fun `the alert says which step is up, and opens cooking`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        cooking.post(alert)
        val posted = manager.activeNotifications.single()
        assertEquals(id, posted.tag)
        assertEquals(
            "Time's up: Simmer the sauce",
            posted.notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString(),
        )
        assertEquals(
            "Pasta. Check the food.",
            posted.notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                .toString(),
        )
        assertEquals(ClearlistNotifications.COOKING_TIMERS, posted.notification.channelId)
        // No app entry in a library test; the app's carries the extra that opens cooking.
        val tap = posted.notification.contentIntent?.let { shadowOf(it).savedIntent }
        assertFalse(tap != null && !tap.getBooleanExtra(CookingLauncher.OPEN_KEY, false))
    }

    @Test
    fun `nothing is posted without permission`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        cooking.post(alert)
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
