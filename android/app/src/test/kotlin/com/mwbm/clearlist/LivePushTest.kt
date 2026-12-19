package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.messaging.RemoteMessage
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.platform.AndroidShoppingNotices
import com.mwbm.clearlist.core.sync.PushE2E
import com.mwbm.clearlist.core.sync.PushKeyRecord
import com.mwbm.clearlist.core.sync.PushKeyVault
import com.mwbm.clearlist.push.ClearlistMessagingService
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject

/**
 * A sealed `live` FCM message on the app's Hilt graph (docs/widgets/DESIGN.md W30; PUSH_E2E.md section 3.9): it opens with this
 * device's key, updates the ongoing shopping notice's counts (names stay the device's own) and never posts an alert. One that
 * won't open is dropped: no generic "ClearList / New activity" either.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LivePushTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var pushKeyVault: PushKeyVault

    @Inject lateinit var shopping: ShoppingActivityService

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val key = ByteArray(32) { (it * 5 + 1).toByte() }

    private val list = "11111111-1111-4111-8111-111111111111"
    private val start =
        ShoppingLiveStart(list.uppercase(), "Groceries", "🛒", 4, "#34C759", ShoppingMode.SOLO, sharedListIds = listOf(list))

    private fun row(
        name: String,
        checked: Boolean = false,
    ) = LiveItem(name.uppercase(), list.uppercase(), name, "🍎", checked)

    private val state =
        ShoppingLiveState(
            checkedCount = 1,
            currentAisleItems = listOf(row("Apples", true), row("Bananas"), row("Mango")),
            totalItems = 4,
        )

    @Before
    fun setUp() {
        hilt.inject()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        pushKeyVault.writeAll(listOf(PushKeyRecord(PushE2E.kid(key), key, System.currentTimeMillis(), null, ACCOUNT)))
    }

    /** What the server sends: a data-only message holding the envelope, sealed as PUSH_E2E.md section 2 says. */
    private fun sealed(
        plaintext: String,
        aadCat: String = "live",
        useKey: ByteArray = key,
        cat: String = aadCat,
    ): RemoteMessage {
        val nonce = ByteArray(12) { (it + 9).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(useKey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("clearlist-push:1:$aadCat:live-1".toByteArray())
        val encoder = Base64.getEncoder()
        return RemoteMessage(
            Bundle().apply {
                putString("google.message_id", "0:live")
                putString("from", "000000000000")
                putString("v", "1")
                putString("kid", PushE2E.kid(key))
                putString("cat", cat)
                putString("id", "live-1")
                putString("n", encoder.encodeToString(nonce))
                putString("c", encoder.encodeToString(cipher.doFinal(plaintext.toByteArray())))
            },
        )
    }

    private fun live(
        checked: Int,
        total: Int,
        lists: String = list,
    ) = """{"title":"","body":"","thread":"live","data":{"live":"shopping","listIDs":"$lists","checked":"$checked","total":"$total"}}"""

    private fun notice(): Notification? =
        manager.activeNotifications.firstOrNull { it.id == AndroidShoppingNotices.SHOPPING_NOTIFICATION }?.notification

    private fun Notification.text(key: String) = extras.getCharSequence(key)?.toString()

    @Test
    fun `a live envelope opens, updates the shopping notice's counts and posts nothing else`() {
        shopping.start(start, state)
        assertEquals("🛒 Groceries · 3 left", notice()?.text(NotificationCompat.EXTRA_TITLE))
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        service.onMessageReceived(sealed(live(checked = 3, total = 4)))
        MainLooper.idleFor(Duration.ofMillis(100))
        val after = checkNotNull(notice())
        assertEquals("🛒 Groceries · 1 left", after.text(NotificationCompat.EXTRA_TITLE))
        // Names and rows are the device's own: the push carried none.
        assertEquals("Next: Bananas", after.text(NotificationCompat.EXTRA_TEXT))
        assertEquals("3 of 4 items", after.text(NotificationCompat.EXTRA_SUB_TEXT))
        // Never an alert: the ongoing notice is the only notification, whichever channel it might have gone to.
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    fun `a live envelope with no shopping notice showing posts nothing`() {
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        service.onMessageReceived(sealed(live(checked = 3, total = 4)))
        MainLooper.idleFor(Duration.ofMillis(100))
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `a live envelope that won't open is dropped, with no generic alert`() {
        shopping.start(start, state)
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        // Sealed under a key this device doesn't hold, and with no key at all.
        service.onMessageReceived(sealed(live(3, 4), useKey = ByteArray(32) { 7 }))
        pushKeyVault.writeAll(emptyList())
        service.onMessageReceived(sealed(live(3, 4)))
        MainLooper.idleFor(Duration.ofMillis(100))
        assertEquals("🛒 Groceries · 3 left", notice()?.text(NotificationCompat.EXTRA_TITLE))
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    fun `a live envelope relabelled as a list alert fails its tag and shows nothing of its counts`() {
        shopping.start(start, state)
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        // The category is bound into the AAD, so the relabelled envelope is a list alert that won't open: the generic one.
        service.onMessageReceived(sealed(live(3, 4), cat = "list"))
        MainLooper.idleFor(Duration.ofMillis(100))
        assertEquals("🛒 Groceries · 3 left", notice()?.text(NotificationCompat.EXTRA_TITLE))
        val alert = manager.activeNotifications.single { it.id != AndroidShoppingNotices.SHOPPING_NOTIFICATION }.notification
        assertEquals("New activity", alert.text(NotificationCompat.EXTRA_TEXT))
    }

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    }
}
