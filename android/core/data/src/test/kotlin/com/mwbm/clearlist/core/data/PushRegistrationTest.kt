package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * This device registering for shared-list alerts (iOS `ListAlerts.enable(prompting:)` and `didRegister`,
 * ServicesListAlerts.swift:118-156) with a fake messaging service in place of FCM and the real [ListAlerts] over a
 * host that records what it would send; and the alert an FCM message carries (API_CONTRACT §3.12).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PushRegistrationTest {
    /** FCM as a test scripts it: set up or not, and the token it hands over. */
    private class FakeMessaging(
        override val isAvailable: Boolean = true,
        var token: String? = "fcm-token-1",
    ) : PushMessaging {
        var asked = 0

        override suspend fun token(): String? {
            asked++
            return token
        }
    }

    private class Host : ListAlertsHost {
        var signedIn = true
        val registered = mutableListOf<Triple<String, String, PushPlatform>>()
        val unregistered = mutableListOf<String>()

        override val isAuthenticated: Boolean get() = signedIn
        override val accountScope: String get() = "user-a"

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ) = NotifyReply(200, "{}")

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
        ) {
            registered += Triple(token, environment, platform)
        }

        override suspend fun unregisterPushDevice(token: String) {
            unregistered += token
        }

        override fun hasUnsentItems(listId: UUID) = false
    }

    private val host = Host()
    private var allowed = true

    private fun TestScope.alerts() = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)

    @Test
    fun `allowed to post, the FCM token is registered as production fcm for the account`() =
        runTest {
            val alerts = alerts()
            val push = PushRegistration(FakeMessaging(), alerts) { allowed }
            push.enable()
            runCurrent()
            assertEquals(listOf(Triple("fcm-token-1", "production", PushPlatform.FCM)), host.registered)
            assertEquals("fcm-token-1", alerts.deviceToken)

            // A new token replaces it on the server, and Sign Out unregisters it.
            push.tokenChanged("fcm-token-2")
            runCurrent()
            assertEquals("fcm-token-2", host.registered.last().first)
            alerts.forgetDevice()
            assertEquals(listOf("fcm-token-2"), host.unregistered)
        }

    @Test
    fun `without push set up, without permission, or without a token, nothing is registered`() =
        runTest {
            val alerts = alerts()
            val off = FakeMessaging(isAvailable = false)
            PushRegistration(off, alerts) { allowed }.enable()
            assertEquals(0, off.asked)

            allowed = false
            val messaging = FakeMessaging()
            val push = PushRegistration(messaging, alerts) { allowed }
            push.enable()
            push.tokenChanged("fcm-token-2")
            // iOS registers only once alerts can show, so FCM isn't even asked.
            assertEquals(0, messaging.asked)

            allowed = true
            messaging.token = null
            push.enable()
            runCurrent()
            assertEquals(1, messaging.asked)
            assertTrue(host.registered.isEmpty())
            assertNull(alerts.deviceToken)
            assertTrue(NoPushMessaging.token() == null && !NoPushMessaging.isAvailable)
        }

    @Test
    fun `signed out the token is kept and goes up once someone signs in`() =
        runTest {
            host.signedIn = false
            val alerts = alerts()
            PushRegistration(FakeMessaging(), alerts) { allowed }.enable()
            runCurrent()
            assertTrue(host.registered.isEmpty())
            assertEquals("fcm-token-1", alerts.deviceToken)
            host.signedIn = true
            alerts.uploadToken()
            assertEquals("fcm-token-1", host.registered.single().first)
        }

    @Test
    fun `a message's alert, and the list a tap opens`() {
        val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
        assertEquals(
            SharedListPush("🛒 Groceries", "Jo collected 3 items", list),
            SharedListPush.of(mapOf("listID" to list.toString().uppercase()), "🛒 Groceries", "Jo collected 3 items"),
        )
        assertNull(SharedListPush.of(mapOf("listID" to list.toString()), null, " "))
        assertNull(SharedListPush.of(mapOf("listID" to "not-a-list"), "🛒 Groceries", "Hi")?.listId)
        // A notification FCM showed in the background opens the app with its data and its message id as extras.
        assertEquals(
            "clearlist://list?id=${list.toString().uppercase()}",
            SharedListPush.openLink(mapOf("google.message_id" to "0:1", "listID" to list.toString())),
        )
        assertNull(SharedListPush.openLink(mapOf("listID" to list.toString())))
        assertNull(SharedListPush.openLink(mapOf("google.message_id" to "0:1")))
    }

    @Test
    fun `Shared List Alerts reads and saves the account's choices, a failed save says so, and allowing registers`() =
        runTest {
            val saved = mutableListOf<ListAlertPrefs>()
            var failSave = false
            val store =
                object : ListAlertPrefsStore {
                    override suspend fun load() = ListAlertPrefs(itemsGiven = true, itemsCollected = false)

                    override suspend fun save(prefs: ListAlertPrefs): ListAlertPrefs {
                        if (failSave) throw IOException("offline")
                        saved += prefs
                        return prefs
                    }
                }
            val alerts = alerts()
            val settings = SharedListAlertsSettings(store, PushRegistration(FakeMessaging(), alerts) { allowed }, backgroundScope)
            assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = false), settings.load())
            val wanted = ListAlertPrefs(itemsGiven = false, itemsCollected = false)
            assertEquals(wanted, settings.save(wanted).await())
            failSave = true
            assertNull(settings.save(ListAlertPrefs.DEFAULT).await())
            assertEquals(listOf(wanted), saved)

            settings.notificationsAllowed()
            runCurrent()
            assertEquals("fcm-token-1", host.registered.single().first)
        }
}
