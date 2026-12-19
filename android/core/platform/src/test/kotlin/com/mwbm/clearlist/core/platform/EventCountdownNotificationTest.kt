package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.CountdownEvent
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.Instant

/** The final-hour notification as Android shows it (iOS's event Live Activity): a chronometer counting down to the event. */
@RunWith(AndroidJUnit4::class)
class EventCountdownNotificationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val surface = AndroidEventCountdown(context, Receiver::class.java)
    private val id = "11111111-1111-4111-8111-111111111111"

    class Receiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = Unit
    }

    private fun event(inMillis: Long) =
        CountdownEvent(id, "Date night", "❤️", "#FF2D55", Instant.ofEpochMilli(System.currentTimeMillis() + inMillis))

    @Test
    fun `it counts down to the event in the list's accent, quietly, and times out at the event`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val event = event(20 * 60_000L)
        surface.post(event)
        val posted = manager.activeNotifications.single().notification
        assertEquals("Starts soon · Date night", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("❤️", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(event.date.toEpochMilli(), posted.`when`)
        assertTrue(posted.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(posted.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(ListColors.of("#FF2D55", ClearlistStyle.NATIVE, darkMode = false).base.toArgb(), posted.color)
        assertEquals(ClearlistNotifications.EVENT_COUNTDOWN, posted.channelId)
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertNotNull(posted.contentIntent)
        assertTrue(posted.timeoutAfter in 1..(20 * 60_000L))
        surface.cancel(id)
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `the colour follows the app's style, the words stay as they were`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (style in ClearlistStyle.entries) {
            AndroidEventCountdown(context, Receiver::class.java) { style.raw }.post(event(20 * 60_000L))
            val posted = manager.activeNotifications.single().notification
            assertEquals(style.raw, ListColors.of("#FF2D55", style, darkMode = false).base.toArgb(), posted.color)
            assertEquals("Starts soon · Date night", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        }
    }

    @Test
    fun `nothing is posted without permission, and a moment already past posts nothing`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(event(60_000))
        assertTrue(manager.activeNotifications.isEmpty())
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(event(-1_000))
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `the T-60 alarm is exact when the app may set one, named by the list, and replaced or removed with it`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 3_600_000)
        surface.arm(id, at)
        val scheduled = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.getType())
        assertEquals(at.toEpochMilli(), scheduled.triggerAtMs)
        assertTrue(scheduled.isAllowWhileIdle)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, scheduled.windowLengthMs)
        surface.arm(id, Instant.ofEpochMilli(System.currentTimeMillis() + 7_200_000))
        assertEquals(1, alarms.scheduledAlarms.size)
        surface.disarm(id)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `without exact alarms the T-60 alarm is a ten-minute window starting at T-60, never later`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 3_600_000)
        surface.arm(id, at)
        val scheduled = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.getType())
        assertEquals(at.toEpochMilli(), scheduled.triggerAtMs)
        assertEquals(Duration.ofMinutes(10).toMillis(), scheduled.windowLengthMs)
    }
}
