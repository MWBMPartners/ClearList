package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.testing.screenshot.MainLooper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Due reminders on Android: the channels with iOS's kinds of notice, an alarm per reminder (exact when the app may,
 * else within ten minutes), the notice posted when it goes off (on Robolectric's clock, its AlarmManager firing
 * opening the list when tapped, and nothing posted without permission. Robolectric's AlarmManager can fire alarms as
 * its clock passes them, but it counts every alarm on the elapsed-time clock, so these fire each due alarm themselves;
 * the reminders' timing is DueRemindersTest's (on virtual time).
 */
@RunWith(AndroidJUnit4::class)
class DueReminderNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = AlarmManagerDueReminderAlarms(context)
    private val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val cake = UUID.fromString("22222222-2222-4222-8222-222222222222")

    private fun reminder(
        item: UUID = cake,
        at: Instant = Instant.ofEpochMilli(System.currentTimeMillis()).plusSeconds(60),
        title: String = "⏰ 🎂 Cake",
    ) = ListNotifications.DueReminder(
        ListNotifications.dueId(item),
        ListNotifications.Notice(title, "Due now · 🎉 Party", list),
        at,
    )

    @Before
    fun allowed() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun reset() {
        ShadowAlarmManager.reset()
    }

    /** The next alarm goes off, as AlarmManager fires it at its time, and its broadcast is delivered. */
    private fun goesOff() {
        val shadow = shadowOf(alarmManager)
        shadow.fireAlarm(checkNotNull(shadow.peekNextScheduledAlarm()))
        MainLooper.idle()
    }

    @Test
    fun `the channels are iOS's kinds of notice, each shown as a banner with a sound, and the silent shopping one`() {
        ClearlistNotifications.createChannels(context)
        val channels = notifications.notificationChannels.associateBy { it.id }
        assertEquals(
            setOf(
                "reminders",
                "due_items",
                "shared_lists",
                "store_arrival",
                "shopping",
                "event_countdown",
                "trip_now_next",
                "trip_leave",
                "smart_inbox",
            ),
            channels.keys,
        )
        assertEquals("Reminders", channels.getValue("reminders").name)
        assertEquals("Due items", channels.getValue("due_items").name)
        assertEquals("Shared lists", channels.getValue("shared_lists").name)
        assertEquals("Store arrival", channels.getValue("store_arrival").name)
        assertTrue(
            (channels - "shopping" - "event_countdown" - "trip_now_next").values.all {
                it.importance ==
                    NotificationManager.IMPORTANCE_HIGH
            },
        )
        // A Live Activity makes no sound and never drops down as a banner.
        val shopping = channels.getValue("shopping")
        assertEquals("Shopping progress", shopping.name)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, shopping.importance)
        assertEquals(null, shopping.sound)
        assertFalse(shopping.shouldVibrate())
    }

    @Test
    fun `a reminder is an exact alarm that wakes the device at its minute, and arming it again replaces it`() {
        val at = Instant.parse("2030-01-01T18:00:00Z")
        alarms.arm(reminder(at = at))
        val alarm = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.getType())
        assertEquals(at.toEpochMilli(), alarm.triggerAtMs)
        assertTrue(alarm.isAllowWhileIdle)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarm.windowLengthMs)

        alarms.arm(reminder(at = at.plusSeconds(3_600), title = "⏰ 🎂 Birthday cake"))
        assertEquals(at.plusSeconds(3_600).toEpochMilli(), shadowOf(alarmManager).scheduledAlarms.single().triggerAtMs)
        // Another item's reminder is another alarm.
        alarms.arm(reminder(item = UUID.randomUUID(), at = at))
        assertEquals(2, shadowOf(alarmManager).scheduledAlarms.size)
    }

    @Test
    fun `without exact alarms a reminder fires within ten minutes of its minute`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(AlarmManagerDueReminderAlarms.canBeExact(context))
        val at = Instant.parse("2030-01-01T18:00:00Z")
        alarms.arm(reminder(at = at))
        val alarm = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.getType())
        assertEquals(at.toEpochMilli(), alarm.triggerAtMs)
        assertEquals(Duration.ofMinutes(10).toMillis(), alarm.windowLengthMs)
    }

    @Test
    fun `a cancelled reminder's alarm is gone, and cancelling one that isn't armed does nothing`() {
        val at = Instant.parse("2030-01-01T18:00:00Z")
        alarms.arm(reminder(at = at))
        alarms.arm(reminder(item = UUID.randomUUID(), at = at.plusSeconds(60)))
        alarms.cancel(ListNotifications.dueId(cake))
        alarms.cancel(ListNotifications.dueId(UUID.randomUUID()))
        val left = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(at.plusSeconds(60).toEpochMilli(), left.triggerAtMs)
    }

    @Test
    fun `when the alarm goes off the notice is posted on Due items, and a tap opens its list`() {
        alarms.arm(reminder())
        assertTrue(shadowOf(notifications).allNotifications.isEmpty())

        goesOff()
        val posted = notifications.activeNotifications.single()
        assertEquals(ListNotifications.dueId(cake), posted.tag)
        val notification = posted.notification
        assertEquals("due_items", notification.channelId)
        assertEquals("⏰ 🎂 Cake", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Due now · 🎉 Party", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertEquals(NotificationCompat.CATEGORY_REMINDER, notification.category)
        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)

        val tap = shadowOf(notification.contentIntent)
        assertTrue(tap.isActivity)
        val opens = tap.savedIntent
        assertEquals(Intent.ACTION_VIEW, opens.action)
        assertEquals("clearlist://list?id=${list.toString().uppercase()}", opens.dataString)
        assertEquals(context.packageName, opens.`package`)
        assertTrue(opens.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(opens.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test
    @Config(sdk = [36])
    fun `without permission to post, nothing shows when the alarm goes off`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(ClearlistNotifications.canPost(context))
        alarms.arm(reminder())
        goesOff()
        assertTrue(notifications.activeNotifications.isEmpty())
        // Allowed later, the next reminder shows.
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        alarms.arm(reminder(item = UUID.randomUUID()))
        goesOff()
        assertNotNull(notifications.activeNotifications.singleOrNull())
    }

    @Test
    fun `an intent that isn't a reminder's posts nothing`() {
        DueReminderReceiver().onReceive(context, Intent("something.else"))
        DueReminderReceiver().onReceive(context, Intent(AlarmManagerDueReminderAlarms.ACTION))
        assertTrue(notifications.activeNotifications.isEmpty())
    }
}
