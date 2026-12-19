package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.LeaveAlarm
import com.mwbm.clearlist.core.data.NowNextPost
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.Instant

/**
 * Now and next as Android shows it (holiday plan M9a §2.4, §2.6): the ongoing "Next: ..." notification over a countdown, the alarms that
 * change it, and the "Leave in 10 min for ..." reminder at delivery (iOS's Live Activity and local notification).
 */
@RunWith(AndroidJUnit4::class)
class NowNextNotificationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val surface = AndroidNowNext(context, Receiver::class.java)
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val root = "11111111-2222-3333-4444-555555555555"
    private val stop = "66666666-7777-8888-9999-aaaaaaaaaaaa"

    class Receiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = Unit
    }

    private fun post(
        startIn: Long = 30 * 60_000L,
        countdownIn: Long = 20 * 60_000L,
    ): NowNextPost {
        val now = System.currentTimeMillis()
        return NowNextPost(
            planId = "p1",
            rootId = root,
            stopId = stop,
            day = "2026-06-02",
            title = "Next: Tower of London 11:00",
            text = "Leave by 10:42 · 14 min walking",
            countdownTo = Instant.ofEpochMilli(now + countdownIn),
            accentColorHex = "#2DD4BF",
            start = Instant.ofEpochMilli(now + startIn),
            directionsLink = directions,
        )
    }

    private val tripId = root
    private val directions: String? = "clearlist://directions?trip=$root&plan=p1"

    private fun leave(
        fireIn: Long = 600,
        leaveIn: Long = 1_200,
        startIn: Long = 2_100,
    ): LeaveAlarm {
        val now = Instant.now()
        return LeaveAlarm(
            id = "clearlist.leave.p1",
            fireAt = now.plusSeconds(fireIn),
            leaveBy = now.plusSeconds(leaveIn),
            start = now.plusSeconds(startIn),
            name = "Tower of London",
            body = "14 min walking · starts 11:00",
            rootId = root,
            stopId = stop,
            day = "2026-06-02",
        )
    }

    @Test
    fun `the ongoing notification counts down quietly in the trips accent and times out at the start`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val post = post()
        surface.post(post)
        val shown = manager.activeNotifications.single()
        assertEquals(AndroidNowNext.TAG, shown.tag)
        assertEquals(6, shown.id)
        val posted = shown.notification
        assertEquals(ClearlistNotifications.TRIP_NOW_NEXT, posted.channelId)
        assertEquals("Next: Tower of London 11:00", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Leave by 10:42 · 14 min walking", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(post.countdownTo.toEpochMilli(), posted.`when`)
        assertTrue(posted.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(posted.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        // The trip's colour as the app's style (Native here) draws it.
        assertEquals(ListColors.of("#2DD4BF", ClearlistStyle.NATIVE, darkMode = false).base.toArgb(), posted.color)
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(NotificationCompat.CATEGORY_EVENT, posted.category)
        assertTrue(posted.timeoutAfter in 1..(30 * 60_000L))
        // Quiet: no sound, no heads-up.
        assertTrue(posted.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        @Suppress("DEPRECATION")
        assertNull(posted.sound)
        // Its tap opens the plan's day: the trip's list with the stop and day named.
        assertEquals(
            "clearlist://list?id=$root&stop=$stop&day=2026-06-02",
            shadowOf(posted.contentIntent).savedIntent.dataString,
        )
        surface.cancel()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `the colour follows the app's style`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (style in ClearlistStyle.entries) {
            AndroidNowNext(context, Receiver::class.java) { style.raw }.post(post())
            val posted = manager.activeNotifications.single().notification
            assertEquals(style.raw, ListColors.of("#2DD4BF", style, darkMode = false).base.toArgb(), posted.color)
        }
        // Ledger draws every list in its own ink.
        assertTrue(
            ListColors.of("#2DD4BF", ClearlistStyle.LEDGER, false).base != ListColors.of("#2DD4BF", ClearlistStyle.NATIVE, false).base,
        )
    }

    @Test
    fun `a plan with a place offers Directions, which opens the app on the directions link`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(post())
        val action =
            manager.activeNotifications
                .single()
                .notification.actions
                .single()
        assertEquals("Directions", action.title.toString())
        val intent = shadowOf(action.actionIntent).savedIntent
        assertEquals("clearlist://directions?trip=$tripId&plan=p1", intent.dataString)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(context.packageName, intent.`package`)
        // The tap on the notice itself still opens the day, not the directions.
        assertEquals(
            "clearlist://list?id=$root&stop=$stop&day=2026-06-02",
            shadowOf(
                manager.activeNotifications
                    .single()
                    .notification.contentIntent,
            ).savedIntent.dataString,
        )
    }

    @Test
    fun `a plan with no place has no Directions action`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(post().copy(directionsLink = null))
        assertTrue(
            manager.activeNotifications
                .single()
                .notification.actions
                .isNullOrEmpty(),
        )
    }

    @Test
    @Config(sdk = [36])
    fun `on Android 16 the ongoing notification asks to be promoted with the countdown in its chip`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(post(countdownIn = 12 * 60_000L + 5_000))
        val posted = manager.activeNotifications.single().notification
        assertTrue(posted.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertEquals("13 min", posted.shortCriticalText)
    }

    @Test
    fun `nothing is posted without permission, and a plan already started posts nothing`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(post())
        assertTrue(manager.activeNotifications.isEmpty())
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface.post(post(startIn = -1_000))
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `the three alarms are exact when allowed, named, replaced and removed`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 3_600_000)
        surface.arm("open", at)
        surface.arm("leave", at.plusSeconds(60))
        surface.arm("start", at.plusSeconds(120))
        assertEquals(3, alarms.scheduledAlarms.size)
        assertTrue(alarms.scheduledAlarms.all { it.isAllowWhileIdle && it.windowLengthMs == ShadowAlarmManager.WINDOW_EXACT })
        surface.arm("open", at.plusSeconds(10))
        assertEquals(3, alarms.scheduledAlarms.size)
        assertTrue(alarms.scheduledAlarms.any { it.triggerAtMs == at.plusSeconds(10).toEpochMilli() })
        surface.disarm("leave")
        assertEquals(2, alarms.scheduledAlarms.size)
        surface.disarm("never armed")
        assertEquals(2, alarms.scheduledAlarms.size)
    }

    @Test
    fun `a leave alarm is exact when allowed and carries the reminder`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val alarm = leave()
        surface.arm(alarm)
        val scheduled = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.getType())
        assertEquals(alarm.fireAt.toEpochMilli(), scheduled.triggerAtMs)
        assertTrue(scheduled.isAllowWhileIdle)
        // The alarm's broadcast, found as the app finds it to cancel it.
        val operation =
            checkNotNull(
                PendingIntent.getBroadcast(
                    context,
                    0,
                    Intent(
                        context,
                        Receiver::class.java,
                    ).setAction(AndroidNowNext.LEAVE_ACTION).setData(Uri.fromParts("clearlist-leave", alarm.id, null)),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
                ),
            )
        val intent = shadowOf(operation).savedIntent
        assertEquals(AndroidNowNext.LEAVE_ACTION, intent.action)
        assertEquals(alarm.copy(fireAt = Instant.ofEpochSecond(alarm.fireAt.epochSecond)).id, AndroidNowNext.leaveAlarm(intent)?.id)
        val back = checkNotNull(AndroidNowNext.leaveAlarm(intent))
        assertEquals(
            listOf(alarm.fireAt.epochSecond, alarm.leaveBy.epochSecond, alarm.start.epochSecond),
            listOf(back.fireAt.epochSecond, back.leaveBy.epochSecond, back.start.epochSecond),
        )
        assertEquals(
            listOf("Tower of London", "14 min walking · starts 11:00", root, stop, "2026-06-02"),
            listOf(back.name, back.body, back.rootId, back.stopId, back.day),
        )
        // Arming it again replaces it; cancelling removes it.
        surface.arm(alarm)
        assertEquals(1, alarms.scheduledAlarms.size)
        surface.cancel(alarm.id)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `without exact alarms a leave reminder is a ten-minute window centred on its minute, never later than leave-by`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val alarm = leave(fireIn = 3_600, leaveIn = 4_200)
        surface.arm(alarm)
        val scheduled = alarms.scheduledAlarms.single()
        val window = Duration.ofMinutes(10).toMillis()
        assertEquals(window, scheduled.windowLengthMs)
        assertEquals(alarm.fireAt.toEpochMilli() - window / 2, scheduled.triggerAtMs)
        assertTrue("Its latest moment is before leave-by", scheduled.triggerAtMs + window <= alarm.leaveBy.toEpochMilli())
    }

    @Test
    fun `a leave reminder armed again inside its window still goes off by five minutes after its minute`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        // Two minutes before its minute (a refresh inside the window): the window starts now and still ends 5 min after the minute,
        // the most NowNextNotices allows for (LeaveNotices.INEXACT_LATE).
        val alarm = leave(fireIn = 120, leaveIn = 720, startIn = 1_620)
        surface.arm(alarm)
        val scheduled = alarms.scheduledAlarms.single()
        val half = Duration.ofMinutes(5).toMillis()
        assertEquals(alarm.fireAt.toEpochMilli() + half, scheduled.triggerAtMs + scheduled.windowLengthMs)
        assertEquals(AlarmManagerDueReminderAlarms.WINDOW / 2, half)
        assertTrue(scheduled.triggerAtMs <= alarm.fireAt.toEpochMilli())
    }

    @Test
    fun `an intent that is not a leave reminder is nothing`() {
        assertNull(AndroidNowNext.leaveAlarm(Intent(AndroidNowNext.LEAVE_ACTION)))
        assertNull(AndroidNowNext.leaveAlarm(Intent(AndroidNowNext.ACTION)))
    }

    @Test
    fun `the leave notice at delivery says how long is left and opens the day`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val alarm = leave()
        assertTrue(AndroidNowNext.postLeave(context, alarm, alarm.fireAt))
        val shown = manager.activeNotifications.single()
        assertEquals(alarm.id, shown.tag)
        assertEquals(7, shown.id)
        val posted = shown.notification
        assertEquals(ClearlistNotifications.TRIP_LEAVE, posted.channelId)
        assertEquals("Leave in 10 min for Tower of London", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("14 min walking · starts 11:00", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(NotificationCompat.CATEGORY_REMINDER, posted.category)
        assertTrue(posted.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals("clearlist://list?id=$root&stop=$stop&day=2026-06-02", shadowOf(posted.contentIntent).savedIntent.dataString)
        // Late by 4 minutes: 6 minutes left. Delivered again it replaces the first.
        assertTrue(AndroidNowNext.postLeave(context, alarm, alarm.fireAt.plusSeconds(240)))
        assertEquals(1, manager.activeNotifications.size)
        assertEquals(
            "Leave in 6 min for Tower of London",
            manager.activeNotifications
                .single()
                .notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString(),
        )
        // From leave-by on: time to go.
        AndroidNowNext.postLeave(context, alarm, alarm.leaveBy)
        assertEquals(
            "Time to leave for Tower of London",
            manager.activeNotifications
                .single()
                .notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString(),
        )
    }

    @Test
    fun `nothing is posted for a leave reminder once the plan has started or when the app may not post`() {
        val alarm = leave()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(AndroidNowNext.postLeave(context, alarm, alarm.start))
        assertFalse(AndroidNowNext.postLeave(context, alarm, alarm.start.plusSeconds(60)))
        assertTrue(manager.activeNotifications.isEmpty())
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(AndroidNowNext.postLeave(context, alarm, alarm.fireAt))
        assertTrue(manager.activeNotifications.isEmpty())
        assertNotNull(alarm)
    }
}
