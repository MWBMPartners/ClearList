package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.messaging.RemoteMessage
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PushMessaging
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.PushE2E
import com.mwbm.clearlist.core.sync.PushKeyRecord
import com.mwbm.clearlist.core.sync.PushKeyVault
import com.mwbm.clearlist.di.PushMessagingModule
import com.mwbm.clearlist.di.TestServer
import com.mwbm.clearlist.push.ClearlistMessagingService
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Shared-list alerts reaching this device on the app's Hilt graph (M9g; PLAN §3; API_CONTRACT §3.4–3.6, §3.12), with
 * a fake messaging service in FCM's place (the build has no google-services.json) and the project scripted
 * ([TestServer]): signed in with notifications allowed, the launch registers FCM's token as `production` / `fcm` with
 * the account's bearer, and nothing without permission; Settings ▸ Shared List Alerts' choices go through the prefs
 * RPCs; Sign Out unregisters the token; an alert arriving while the app is open is posted on `shared_lists`, and its
 * tap (or a tap on one FCM showed in the background) opens its list. Settings' screen itself is SharedListAlertsSectionTest's
 * (Robolectric never settles a signed-in Settings' text field in a dialog window, SettingsFlowTest's note).
 */
@HiltAndroidTest
@UninstallModules(PushMessagingModule::class)
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class PushFlowTest {
    /** FCM as these tests script it: set up, with a token to hand over. */
    @Module
    @InstallIn(SingletonComponent::class)
    object FakeMessagingModule {
        @Provides
        @Singleton
        fun messaging(): PushMessaging =
            object : PushMessaging {
                override val isAvailable = true

                override suspend fun token() = TOKEN
            }
    }

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    /** Each RPC the project got, with its body and bearer. */
    private class Call(
        val name: String,
        val body: JsonElement,
        val bearer: String?,
    )

    private val rpcs = CopyOnWriteArrayList<Call>()

    private val server =
        HttpTransport { request, _ ->
            val url = request.url
            withContext(Dispatchers.IO) {
                val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }
                when {
                    url.encodedPath.startsWith("/rest/v1/rpc/") -> {
                        val name = url.encodedPath.removePrefix("/rest/v1/rpc/")
                        rpcs += Call(name, Json.parseToJsonElement(body ?: "{}"), request.header("Authorization")?.removePrefix("Bearer "))
                        when (name) {
                            "clearlist_notification_prefs" -> HttpResponse(200, """{"itemsGiven":true,"itemsCollected":false}""")
                            "clearlist_set_notification_prefs" -> HttpResponse(200, """{"itemsGiven":false,"itemsCollected":true}""")
                            else -> HttpResponse(204, "")
                        }
                    }
                    request.method == "GET" && url.encodedPath == "/rest/v1/clearlist_profiles" ->
                        HttpResponse(
                            200,
                            """[{"display_name":"Sam"}]""",
                        )
                    request.method == "GET" -> HttpResponse(200, "[]")
                    else -> HttpResponse(201, "")
                }
            }
        }

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var lists: ListStore

    @Inject lateinit var pushKeyVault: PushKeyVault

    // Read through providers: made at injection, they'd make the auth client before the session is saved.
    @Inject lateinit var alertSettings: Provider<SharedListAlertsSettings>

    @Inject lateinit var account: Provider<SettingsAccount>

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun start() {
        hilt.inject()
        testServer.script(server)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
        runBlocking {
            lists.insertList(ClearList(id = LIST, name = "Party"), listOf(ListItem(name = "Milk")))
        }
    }

    private fun allowNotifications() = shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    /** Waits for [condition], letting the main thread's clock run on meanwhile. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun calls(name: String) = rpcs.filter { it.name == name }

    private fun launch(intent: Intent = Intent(context, MainActivity::class.java)) {
        scenario = ActivityScenario.launch(intent)
        compose.waitForIdle()
    }

    private fun json(vararg pairs: Pair<String, JsonPrimitive>) = JsonObject(mapOf(*pairs))

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `signed in with notifications allowed, the launch registers FCM's token for the account, and Sign Out unregisters it`() {
        allowNotifications()
        launch()
        waitFor { calls("clearlist_register_push_device").isNotEmpty() }
        val register = calls("clearlist_register_push_device").single()
        val registered = register.body as JsonObject
        assertEquals(
            json("p_token" to JsonPrimitive(TOKEN), "p_environment" to JsonPrimitive("production"), "p_platform" to JsonPrimitive("fcm")),
            JsonObject(registered - "p_key"),
        )
        // Every registration carries this device's end-to-end push key: 32 random bytes, base64.
        val key = registered.getValue("p_key").jsonPrimitive.content
        assertEquals(
            32,
            java.util.Base64
                .getDecoder()
                .decode(key)
                .size,
        )
        assertEquals("a", register.bearer)

        val signedOut = account.get().signOut()
        waitFor { signedOut.isCompleted }
        val unregister = calls("clearlist_unregister_push_device").single()
        assertEquals(json("p_token" to JsonPrimitive(TOKEN)), unregister.body)
        assertEquals("a", unregister.bearer)
        // Sign-out deletes every push key on the device.
        assertTrue(pushKeyVault.readAll().isEmpty())
    }

    @Test
    fun `without notifications allowed nothing is registered`() {
        launch()
        waitFor { shows("Party") }
        MainLooper.idleFor(Duration.ofSeconds(2))
        assertTrue(calls("clearlist_register_push_device").isEmpty())
    }

    @Test
    fun `Shared List Alerts' choices are read and saved through the prefs RPCs`() {
        val read = runBlocking { alertSettings.get().load() }
        assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = false), read)
        assertEquals(JsonObject(emptyMap()), calls("clearlist_notification_prefs").single().body)
        val saved = alertSettings.get().save(ListAlertPrefs(itemsGiven = false, itemsCollected = true))
        waitFor { saved.isCompleted }
        assertEquals(ListAlertPrefs(itemsGiven = false, itemsCollected = true), runBlocking { saved.await() })
        assertEquals(
            json("p_items_given" to JsonPrimitive(false), "p_items_collected" to JsonPrimitive(true)),
            calls("clearlist_set_notification_prefs").single().body,
        )
        assertEquals("a", calls("clearlist_set_notification_prefs").single().bearer)
    }

    @Test
    fun `an alert arriving while the app is open is posted on Shared lists, and its tap opens the list`() {
        allowNotifications()
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        service.onMessageReceived(message(title = "🎉 Party", body = "Jo collected 3 items"))
        val notifications = context.getSystemService(NotificationManager::class.java)
        val posted = notifications.activeNotifications.single()
        assertEquals("0:1", posted.tag)
        assertEquals("shared_lists", posted.notification.channelId)
        // A message with nothing to show shows nothing.
        service.onMessageReceived(message(title = null, body = null, id = "0:2"))
        assertEquals(1, notifications.activeNotifications.size)

        launch(shadowOf(posted.notification.contentIntent).savedIntent.setClass(context, MainActivity::class.java))
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a sealed alert is opened with this device's key, posted on Shared lists, and its tap opens the list`() {
        allowNotifications()
        val sealed = vector("bill")
        pushKeyVault.writeAll(listOf(sealedKey(sealed)))
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        service.onMessageReceived(sealedMessage(sealed, id = "0:7"))
        val posted = context.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals("0:7", posted.tag)
        assertEquals("shared_lists", posted.notification.channelId)
        assertEquals(
            "🍽️ Dinner",
            posted.notification.extras
                .getCharSequence("android.title")
                .toString(),
        )
        assertEquals(
            "Sam scanned a receipt at Dishoom — pick what you had",
            posted.notification.extras
                .getCharSequence("android.text")
                .toString(),
        )
        // The envelope named a list the ids of the vector, not this test's: the tap still carries the bill's routing.
        val tap = shadowOf(posted.notification.contentIntent).savedIntent
        assertTrue(
            tap.dataString
                .orEmpty()
                .lowercase()
                .contains("bill=9c8b7a6d-5e4f-4321-8fed-cba987654321"),
        )
    }

    @Test
    fun `a sealed alert that won't open posts ClearList New activity, and a tap opens the app`() {
        allowNotifications()
        // No key held: the envelope can't be opened.
        val service = Robolectric.setupService(ClearlistMessagingService::class.java)
        service.onMessageReceived(sealedMessage(vector("bill"), id = "0:8"))
        val notifications = context.getSystemService(NotificationManager::class.java)
        val posted = notifications.activeNotifications.single()
        assertEquals("shared_lists", posted.notification.channelId)
        assertEquals(
            "ClearList",
            posted.notification.extras
                .getCharSequence("android.title")
                .toString(),
        )
        assertEquals(
            "New activity",
            posted.notification.extras
                .getCharSequence("android.text")
                .toString(),
        )
        val tap = shadowOf(posted.notification.contentIntent).savedIntent
        assertTrue(tap.dataString == null || !tap.dataString!!.contains("list?id="))
        // An inbox one is generic on its own channel.
        service.onMessageReceived(sealedMessage(vector("inbox urgent"), id = "0:9"))
        val inbox = notifications.activeNotifications.single { it.tag == "0:9" }
        assertEquals("smart_inbox", inbox.notification.channelId)
        assertEquals(
            "ClearList",
            inbox.notification.extras
                .getCharSequence("android.title")
                .toString(),
        )
        assertEquals(
            "New activity",
            inbox.notification.extras
                .getCharSequence("android.text")
                .toString(),
        )
    }

    @Test
    fun `a tap on an alert FCM showed in the background opens its list`() {
        // FCM opens the launcher Activity with the message's data as extras, and its id.
        val tapped =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .putExtra("google.message_id", "0:3")
                .putExtra("listID", LIST.toString())
        launch(tapped)
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a link whose extras aren't all text has only the alert's keys read as text`() {
        // Chrome opens a link with extras of its own (seen on the API 37 emulator), not all of them text. Looking for an
        // alert's tap reads only the alert's keys: read as text, each of the others made Android log a type warning
        // with a stack trace.
        ShadowLog.clear()
        val fromChrome =
            Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=$LIST"), context, MainActivity::class.java)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .putExtra("com.android.browser.application_id", "com.android.chrome")
                .putExtra("create_new_tab", true)
                .putExtra("org.chromium.chrome.browser.eenp", Bundle())
        launch(fromChrome)
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        val warnings = ShadowLog.getLogsForTag("Bundle").map { it.msg }
        assertTrue("$warnings", warnings.none { "expected String" in it })
    }

    /** An FCM message as `fcm.ts` sends it: the notification's title and body, `data.listID`, and its id. */
    private fun message(
        title: String?,
        body: String?,
        id: String = "0:1",
    ): RemoteMessage =
        RemoteMessage(
            Bundle().apply {
                putString("google.message_id", id)
                putString("from", "000000000000")
                putString("listID", LIST.toString())
                if (title != null || body != null) {
                    putString("gcm.n.e", "1")
                    title?.let { putString("gcm.n.title", it) }
                    body?.let { putString("gcm.n.body", it) }
                    putString("gcm.n.android_channel_id", "shared_lists")
                }
            },
        )

    /** The shared vector named [name] (`supabase/tests/push-e2e-vectors.json`, found above the test's folder). */
    private fun vector(name: String): JsonObject {
        var dir: java.io.File? = java.io.File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null && !java.io.File(dir, "supabase/tests/push-e2e-vectors.json").exists()) dir = dir.parentFile
        val root = Json.parseToJsonElement(java.io.File(dir!!, "supabase/tests/push-e2e-vectors.json").readText()) as JsonObject
        return (root["vectors"] as kotlinx.serialization.json.JsonArray).map { it as JsonObject }.first {
            (it["name"] as JsonPrimitive).content ==
                name
        }
    }

    private fun sealedKey(vector: JsonObject): PushKeyRecord {
        val key =
            java.util.Base64
                .getDecoder()
                .decode((vector["key"] as JsonPrimitive).content)
        return PushKeyRecord(PushE2E.kid(key), key, System.currentTimeMillis(), null, ACCOUNT)
    }

    /** An FCM message as the server seals it: data only (no notification block), the envelope's fields as text. */
    private fun sealedMessage(
        vector: JsonObject,
        id: String,
    ): RemoteMessage =
        RemoteMessage(
            Bundle().apply {
                putString("google.message_id", id)
                putString("from", "000000000000")
                for ((name, value) in vector["fcm_data"] as JsonObject) putString(name, (value as JsonPrimitive).content)
            },
        )

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val TOKEN = "fcm-token-1:APA91b-example"
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
    }
}
