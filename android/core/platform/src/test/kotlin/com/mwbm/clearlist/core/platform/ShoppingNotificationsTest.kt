package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The shopping notification as Android shows it (iOS's Live Activity, PLAN §6.3): an Android 16 Live Update asking to
 * be promoted, with a ProgressStyle bar and the count in its chip, and a standard ongoing notification with a
 * progress bar before 16; "Next: …" first, rows to tick as actions carrying the item and account, the last state for
 * five seconds after Done, a receipt scan's notice beside it, and nothing without permission.
 */
@RunWith(AndroidJUnit4::class)
class ShoppingNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notices = AndroidShoppingNotices(context, { "GBP" }, TapReceiver::class.java)
    private val activities = ShoppingActivityService(notices) { "user-a" }

    /** Stands in for the app's receiver. */
    class TapReceiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = Unit
    }

    private val list = "11111111-1111-4111-8111-111111111111".uppercase()
    private val start = ShoppingLiveStart(list, "Groceries", "🛒", 4, "#34C759", ShoppingMode.SOLO)

    private fun row(
        name: String,
        emoji: String,
        checked: Boolean = false,
    ) = LiveItem(name.uppercase(), list, name, emoji, checked)

    private val state =
        ShoppingLiveState(
            checkedCount = 1,
            currentAisle = "🍎 Produce",
            estimatedTotal = 2.95,
            aisleProgress = 0,
            totalAisles = 3,
            currentAisleItems = listOf(row("Apples", "🍎", checked = true), row("Bananas", "🍌"), row("Mango", "🥭")),
            totalItems = 4,
        )

    @Before
    fun allow() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun shown(id: Int = AndroidShoppingNotices.SHOPPING_NOTIFICATION): Notification? =
        manager.activeNotifications.firstOrNull { it.id == id }?.notification

    private fun Notification.text(key: String) = extras.getCharSequence(key)?.toString()

    @Test
    @Config(sdk = [36])
    fun `on Android 16 it's a Live Update, ongoing and asking to be promoted, a bar in the list's colour and the count in its chip`() {
        activities.start(start, state)
        val notification = checkNotNull(shown())
        assertEquals(ClearlistNotifications.SHOPPING, notification.channelId)
        // DESIGN §6.6 (OWNER REVIEW): "🛒 Groceries · 3 left" over "Next: Bananas".
        assertEquals("🛒 Groceries · 3 left", notification.text(NotificationCompat.EXTRA_TITLE))
        assertEquals("Next: Bananas", notification.text(NotificationCompat.EXTRA_TEXT))
        assertEquals("1 of 4 items · 🍎 Produce", notification.text(NotificationCompat.EXTRA_SUB_TEXT))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertEquals("1/4", notification.shortCriticalText)
        assertEquals(Notification.ProgressStyle::class.java.name, notification.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(1, notification.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, notification.visibility)
        // What promotion asks for (developer.android.com, Live Updates); Robolectric's Android 16 has the feature flag off,
        // so `hasPromotableCharacteristics()` says no whatever is posted: the emulator shows it promoted.
        @Suppress("DEPRECATION")
        assertEquals(listOf(null, null), listOf(notification.contentView, notification.bigContentView))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_COLORIZED))
        assertTrue(notification.flags and Notification.FLAG_GROUP_SUMMARY == 0)
        assertNotNull(notification.getLargeIcon())
    }

    @Test
    @Config(sdk = [35])
    fun `before Android 16 it's a standard ongoing notification with the extra line and a progress bar`() {
        activities.start(start, state)
        val notification = checkNotNull(shown())
        assertEquals("🛒 Groceries · 3 left", notification.text(NotificationCompat.EXTRA_TITLE))
        assertEquals("Next: Bananas\n1 of 4 items · 🍎 Produce\nAisle 0/3 · ~£2.95", notification.text(NotificationCompat.EXTRA_BIG_TEXT))
        assertEquals(4, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(1, notification.extras.getInt(Notification.EXTRA_PROGRESS))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test
    fun `its rows are actions carrying the item, the state it showed and the account`() {
        activities.start(start, state)
        val actions = checkNotNull(shown()).actions.toList()
        assertEquals(listOf("✓ 🍎 Apples", "○ 🍌 Bananas", "○ 🥭 Mango"), actions.map { it.title.toString() })
        val taps = actions.map { ShoppingTap.from(shadowOf(it.actionIntent).savedIntent) }
        assertEquals(
            listOf(
                ShoppingTap(list, "APPLES", true, "user-a"),
                ShoppingTap(list, "BANANAS", false, "user-a"),
                ShoppingTap(list, "MANGO", false, "user-a"),
            ),
            taps,
        )
        assertTrue(shadowOf(actions.first().actionIntent).isBroadcast)
        assertEquals(TapReceiver::class.java.name, shadowOf(actions.first().actionIntent).savedIntent.component?.className)
        // Anything else reaching the receiver isn't a tap.
        assertNull(ShoppingTap.from(Intent("something.else")))
    }

    @Test
    fun `after Done the last count stays five seconds, no longer ongoing and with nothing to tap`() {
        activities.start(start, state)
        activities.end(checkedCount = 2, total = 4)
        val notification = checkNotNull(shown())
        assertFalse(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(ShoppingNotices.LINGER_MILLIS, notification.timeoutAfter)
        assertEquals("🛒 Groceries · 2 left", notification.text(NotificationCompat.EXTRA_TITLE))
        assertEquals("2 of 4 items", notification.text(NotificationCompat.EXTRA_SUB_TEXT))
        assertTrue(notification.actions.isNullOrEmpty())
        assertNull(notices.shownShopping())
    }

    @Test
    fun `what it shows can be read back, so a tap in a new process redraws it`() {
        activities.start(start, state)
        val read = checkNotNull(notices.shownShopping())
        assertEquals(ShoppingNotices.Notice(start, state, "user-a"), read)
        // A fresh service, as in a process started for the tap.
        ShoppingActivityService(notices) { "user-a" }.reflectTap(list, "BANANAS", checked = true)
        assertEquals("Next: Mango", checkNotNull(shown()).text(NotificationCompat.EXTRA_TEXT))
        assertEquals(2, notices.shownShopping()?.state?.checkedCount)
    }

    @Test
    fun `the shared lists it shows are read back with it, so a live push in a new process finds them`() {
        val shared = start.copy(sharedListIds = listOf(list.lowercase()))
        activities.start(shared, state)
        assertEquals(listOf(list.lowercase()), notices.shownShopping()?.start?.sharedListIds)
        // The same service, as the messaging service's: a live push's counts redraw it, names and rows untouched.
        ShoppingActivityService(notices) { "user-a" }.remoteCounts(3, 5, listOf(java.util.UUID.fromString(list)))
        val notification = checkNotNull(shown())
        assertEquals("🛒 Groceries · 2 left", notification.text(NotificationCompat.EXTRA_TITLE))
        assertEquals("Next: Bananas", notification.text(NotificationCompat.EXTRA_TEXT))
        assertEquals("3 of 5 items · 🍎 Produce", notification.text(NotificationCompat.EXTRA_SUB_TEXT))
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    fun `the colour is the list's in the app's style, as the app draws it`() {
        fun colour(style: String): Int {
            val styled = AndroidShoppingNotices(context, { "GBP" }, TapReceiver::class.java, { style })
            return styled.build(ShoppingNotices.Notice(start, state, "user-a")).color
        }

        val night = false
        val expected = { raw: String ->
            ListColors.of(start.accentColorHex, ClearlistStyle.fromRaw(raw), night).base.toArgb()
        }
        for (style in listOf("native", "ledger", "tint", "soft", "compact")) assertEquals(style, expected(style), colour(style))
        // Ledger draws every list in its own ink, not the list's green.
        assertNotEquals(colour("native"), colour("ledger"))
        // An unknown style is Native.
        assertEquals(colour("native"), colour("glass"))
    }

    @Test
    fun `closing takes it away, and a receipt scan has a notice of its own`() {
        activities.start(start, state)
        val scan = activities.startReceiptScan()
        val scanning = checkNotNull(shown(AndroidShoppingNotices.RECEIPT_SCAN_NOTIFICATION))
        assertEquals("Detecting items…", scanning.text(NotificationCompat.EXTRA_TITLE))
        assertEquals("0 items found", scanning.text(NotificationCompat.EXTRA_TEXT))
        assertEquals("Scanning Receipt", scanning.text(NotificationCompat.EXTRA_SUB_TEXT))
        assertTrue(scanning.actions.isNullOrEmpty())
        activities.updateReceiptScan(7, "Tesco", scan)
        assertEquals("Tesco", shown(AndroidShoppingNotices.RECEIPT_SCAN_NOTIFICATION)?.text(NotificationCompat.EXTRA_TITLE))
        activities.endReceiptScan(scan)
        assertNull(shown(AndroidShoppingNotices.RECEIPT_SCAN_NOTIFICATION))
        assertNotNull(shown())
        activities.endAll()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `without permission, or with its channel turned off, nothing shows`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(notices.isEnabled())
        activities.start(start, state)
        assertTrue(manager.activeNotifications.isEmpty())

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ClearlistNotifications.createChannels(context)
        val channel = manager.getNotificationChannel(ClearlistNotifications.SHOPPING)
        assertEquals(context.getString(R.string.channel_shopping), channel.name)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound)
        channel.importance = NotificationManager.IMPORTANCE_NONE
        manager.createNotificationChannel(channel)
        assertFalse(notices.isEnabled())
        activities.start(start, state)
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
