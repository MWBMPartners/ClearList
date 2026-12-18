package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.UUID

/**
 * M13e: every channel the app makes, against iOS's kinds of notification (inventory §5.31; ServicesNotificationService,
 * ServicesListAlerts, ServicesLocationService, the Live Activity). iOS presents each alert as a banner with the default
 * sound, the app open or not (`willPresent`: banner, list, sound); a Live Activity makes no sound, never drops down and
 * isn't counted on the app's icon. Each channel says what it's for in Android's settings (Android wording, for the
 * owner), and Settings ▸ Shared List Alerts counts its channel turned off as notifications turned off.
 */
@RunWith(AndroidJUnit4::class)
class NotificationChannelsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun channels(): Map<String, NotificationChannel> {
        ClearlistNotifications.createChannels(context)
        return manager.notificationChannels.associateBy { it.id }
    }

    @Test
    fun `each kind of iOS notification has its channel, named as the inventory names them, saying what it's for`() {
        val channels = channels()
        assertEquals(
            listOf(
                "reminders",
                "due_items",
                "store_arrival",
                "shared_lists",
                "shopping",
                "event_countdown",
                "trip_now_next",
                "trip_leave",
                "smart_inbox",
            ).toSet(),
            channels.keys,
        )
        assertEquals(
            mapOf(
                "reminders" to "Reminders",
                "due_items" to "Due items",
                "store_arrival" to "Store arrival",
                "shared_lists" to "Shared lists",
                "shopping" to "Shopping progress",
                "event_countdown" to "Event countdown",
                "trip_now_next" to "Now and next",
                "trip_leave" to "Leave reminders",
                "smart_inbox" to "Smart Inbox",
            ),
            channels.mapValues { it.value.name.toString() },
        )
        assertEquals(
            mapOf(
                "reminders" to "When a list resets on its schedule, and its completion reminder while items are still to collect.",
                "due_items" to "When an item's due date comes: on your lists, and on shared lists the items given to you or to no one.",
                "store_arrival" to "When you arrive at a store you saved, to start shopping for its list.",
                "shared_lists" to "When someone on a list you share gives you items, collects items, is at the shop or leaves notes.",
                "shopping" to "Your progress while you're shopping, and a receipt while it's being scanned.",
                "event_countdown" to "A countdown on the lock screen in the last hour before a list's event.",
                "trip_now_next" to "Your trip's next plan and when to leave, while a trip is on.",
                "trip_leave" to "A reminder 10 minutes before you need to set off for your next plan.",
                "smart_inbox" to "A count when items in your Smart Inbox need a look: a daily digest and urgent changes to a booking.",
            ),
            channels.mapValues { it.value.description },
        )
    }

    @Test
    fun `alerts drop down with a sound, and the shopping notification stays quiet and off the app's icon`() {
        val channels = channels()
        for (id in listOf("reminders", "due_items", "store_arrival", "shared_lists", "trip_leave", "smart_inbox")) {
            val channel = channels.getValue(id)
            assertEquals(id, NotificationManager.IMPORTANCE_HIGH, channel.importance)
            assertEquals(id, Settings.System.DEFAULT_NOTIFICATION_URI, channel.sound)
            assertEquals(id, AudioAttributes.USAGE_NOTIFICATION, channel.audioAttributes.usage)
            // Android's dot on the icon while one is unread.
            assertTrue(id, channel.canShowBadge())
        }
        val shopping = channels.getValue("shopping")
        // Default importance, which a Live Update can be promoted from; silent, still and no badge.
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, shopping.importance)
        assertNull(shopping.sound)
        assertFalse(shopping.shouldVibrate())
        assertFalse(shopping.canShowBadge())
    }

    @Test
    fun `making the channels again keeps a person's choices and updates the words`() {
        channels()
        val turnedOff = manager.getNotificationChannel("shared_lists").apply { importance = NotificationManager.IMPORTANCE_NONE }
        manager.createNotificationChannel(turnedOff)
        val again = channels()
        assertEquals(NotificationManager.IMPORTANCE_NONE, again.getValue("shared_lists").importance)
        assertEquals("Shared lists", again.getValue("shared_lists").name)
    }

    @Test
    fun `a due item's notice wraps its words, as iOS's banner does`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val body = "Due now for Sam · 🎉 A party with a very long name that will not fit on one line of a notification"
        ClearlistNotifications.postDue(context, "clearlist.due.X", ListNotifications.Notice("⏰ 🎂 Cake", body, list))
        val posted = manager.activeNotifications.single().notification
        assertEquals(body, posted.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString())
        assertEquals(NotificationCompat.CATEGORY_REMINDER, posted.category)
    }

    @Test
    fun `Shared List Alerts counts its channel turned off as notifications turned off, and opens that channel's page`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        channels()
        assertEquals(
            NotificationAccess.ALLOWED,
            ClearlistNotifications.access(context, hasAsked = true, ClearlistNotifications.SHARED_LISTS),
        )
        manager.createNotificationChannel(
            manager.getNotificationChannel("shared_lists").apply {
                importance =
                    NotificationManager.IMPORTANCE_NONE
            },
        )
        assertEquals(
            NotificationAccess.REFUSED,
            ClearlistNotifications.access(context, hasAsked = true, ClearlistNotifications.SHARED_LISTS),
        )
        // Other kinds don't count, and the app's own access is unchanged.
        assertEquals(NotificationAccess.ALLOWED, ClearlistNotifications.access(context, hasAsked = true))
        val page = ClearlistNotifications.settingsIntent(context, ClearlistNotifications.SHARED_LISTS)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, page.action)
        assertEquals(context.packageName, page.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("shared_lists", page.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        // With the app's notifications off, the app's page, where they're turned on first.
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals(
            NotificationAccess.REFUSED,
            ClearlistNotifications.access(context, hasAsked = true, ClearlistNotifications.SHARED_LISTS),
        )
        assertEquals(
            Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            ClearlistNotifications.settingsIntent(context, ClearlistNotifications.SHARED_LISTS).action,
        )
    }
}
