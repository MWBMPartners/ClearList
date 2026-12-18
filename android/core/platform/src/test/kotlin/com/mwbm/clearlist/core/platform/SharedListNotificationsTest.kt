package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListPush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.UUID

/**
 * Shared-list alerts that arrive while the app is open (iOS presents them as banners too, `willPresent`): posted on
 * the `shared_lists` channel with the push's title and body, a tap opening the list (or the app), each alert its own,
 * none without permission; and where notifications stand for Settings ▸ Shared List Alerts.
 */
@RunWith(AndroidJUnit4::class)
class SharedListNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val list = UUID.fromString("11111111-1111-4111-8111-111111111111")

    @Test
    fun `an alert is posted on Shared lists with its words, and a tap opens its list`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ClearlistNotifications.postSharedList(context, SharedListPush("🛒 Groceries", "Jo collected 3 items", list), "0:1")
        ClearlistNotifications.postSharedList(context, SharedListPush("🛒 Groceries", "Jo gave you Milk", list), "0:2")
        val posted = notifications.activeNotifications.sortedBy { it.tag }
        assertEquals(listOf("0:1", "0:2"), posted.map { it.tag })
        val notification = posted.first().notification
        assertEquals("shared_lists", notification.channelId)
        assertEquals("🛒 Groceries", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Jo collected 3 items", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
        val opens = shadowOf(notification.contentIntent).savedIntent
        assertEquals(Intent.ACTION_VIEW, opens.action)
        assertEquals("clearlist://list?id=${list.toString().uppercase()}", opens.dataString)
    }

    @Test
    fun `without permission nothing is posted, and an alert about no list still shows`() {
        ClearlistNotifications.postSharedList(context, SharedListPush("Clearlist", "Hello", null), "0:3")
        assertTrue(notifications.activeNotifications.isEmpty())
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ClearlistNotifications.postSharedList(context, SharedListPush("Clearlist", "Hello", null), "0:3")
        // Its tap opens the app as its launcher icon does (the app's flow test; a library has no launcher Activity).
        assertEquals(
            "shared_lists",
            notifications.activeNotifications
                .single()
                .notification.channelId,
        )
    }

    @Test
    fun `notifications stand allowed, not asked yet, or refused, and refused ones open Android's settings for the app`() {
        assertEquals(NotificationAccess.NOT_ASKED, ClearlistNotifications.access(context, hasAsked = false))
        assertEquals(NotificationAccess.REFUSED, ClearlistNotifications.access(context, hasAsked = true))
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(NotificationAccess.ALLOWED, ClearlistNotifications.access(context, hasAsked = true))
        // Allowed, then turned off in Android's settings: refused.
        shadowOf(notifications).setNotificationsEnabled(false)
        assertEquals(NotificationAccess.REFUSED, ClearlistNotifications.access(context, hasAsked = false))
        val settings = ClearlistNotifications.settingsIntent(context)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, settings.action)
        assertEquals(context.packageName, settings.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `an inbox alert shows only a count on Smart Inbox, and a tap carries its route`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val route =
            com.mwbm.clearlist.core.data.inbox
                .InboxNotifyRoute("urgent", list.toString())
        ClearlistNotifications.postSmartInbox(context, route, 3, "0:9")
        val notification = notifications.activeNotifications.single().notification
        assertEquals("smart_inbox", notification.channelId)
        assertEquals("Smart Inbox", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("3 items need a look", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        val opens = shadowOf(notification.contentIntent).savedIntent
        assertEquals("urgent", opens.getStringExtra("inbox"))
        assertEquals(list.toString(), opens.getStringExtra("importID"))
        notifications.cancelAll()
        ClearlistNotifications.postSmartInbox(context, route.copy(importId = null), null, "0:10")
        assertEquals(
            "Items need a look",
            notifications.activeNotifications
                .single()
                .notification.extras
                .getString(NotificationCompat.EXTRA_TEXT),
        )
    }
}
