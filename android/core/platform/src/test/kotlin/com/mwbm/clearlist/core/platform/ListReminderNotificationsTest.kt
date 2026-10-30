package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant
import java.util.UUID

/**
 * A list's reset and completion reminder on Android: an alarm to the receiver the app names (its own, which arms the
 * next one), and the notice posted on Reminders in iOS's words, opening the list when tapped; nothing without
 * permission.
 */
@RunWith(AndroidJUnit4::class)
class ListReminderNotificationsTest {
    /** A stand-in for the app's receiver. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = Unit
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val reset =
        ListNotifications.DueReminder(
            ListNotifications.resetId(list),
            ListNotifications.Notice("🧳 Packing", "Your list has reset — time to get everything ready.", list),
            Instant.parse("2030-01-07T08:00:00Z"),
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

    /** The alarm's broadcast for [id] to [receiver], if one is armed. */
    private fun armed(
        receiver: Class<out BroadcastReceiver>,
        id: String,
    ): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(
                context,
                receiver,
            ).setAction(AlarmManagerDueReminderAlarms.ACTION).setData(Uri.fromParts("clearlist-reminder", id, null)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    @Test
    fun `a list's notice is an exact alarm to the receiver the app names, carrying its notice`() {
        AlarmManagerDueReminderAlarms(context, Receiver::class.java).arm(reset)
        val alarm = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(reset.at.toEpochMilli(), alarm.triggerAtMs)
        val operation = checkNotNull(armed(Receiver::class.java, reset.id))
        assertNull(armed(DueReminderReceiver::class.java, reset.id))
        assertEquals(reset.id to reset.notice, AlarmManagerDueReminderAlarms.notice(shadowOf(operation).savedIntent))
        // The due items' alarms still go to their own receiver.
        val due = ListNotifications.dueId(UUID.randomUUID())
        AlarmManagerDueReminderAlarms(context).arm(reset.copy(id = due))
        assertNotNull(armed(DueReminderReceiver::class.java, due))
        assertEquals(2, shadowOf(alarmManager).scheduledAlarms.size)
    }

    @Test
    fun `its notice is posted on Reminders in iOS's words, and a tap opens its list`() {
        ClearlistNotifications.postReminder(context, reset.id, reset.notice)
        val posted = notifications.activeNotifications.single()
        assertEquals(reset.id, posted.tag)
        val notification = posted.notification
        assertEquals("reminders", notification.channelId)
        assertEquals("🧳 Packing", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Your list has reset — time to get everything ready.", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertEquals(NotificationCompat.CATEGORY_REMINDER, notification.category)
        assertEquals("clearlist://list?id=${list.toString().uppercase()}", shadowOf(notification.contentIntent).savedIntent.dataString)

        // The reminder beside it is a notification of its own.
        ClearlistNotifications.postReminder(
            context,
            ListNotifications.reminderId(list),
            ListNotifications.Notice("🧳 Packing", "Check you have everything on your list.", list),
        )
        assertEquals(2, notifications.activeNotifications.size)
    }

    @Test
    @Config(sdk = [36])
    fun `without permission to post, nothing shows`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ClearlistNotifications.postReminder(context, reset.id, reset.notice)
        assertTrue(notifications.activeNotifications.isEmpty())
    }
}
