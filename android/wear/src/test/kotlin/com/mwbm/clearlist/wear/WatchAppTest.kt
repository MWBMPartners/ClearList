package com.mwbm.clearlist.wear

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchOutbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/**
 * The watch app as launched, with the phone played by [FakeWatchPhone]: iOS's Watch UI test target holds only Xcode's
 * template, whose `testLaunch` is ported as the launch to Home here; then a tick from the screen goes to the phone as
 * a queued operation, the phone's answer clears it, the listener service takes the phone's lists, answers and coming
 * back within reach, a Tile's tap opens its list, and "Couldn’t Sync Changes" shows and goes.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w227dp-h1000dp-notround-watch-xhdpi")
class WatchAppTest {
    @get:Rule(order = 0)
    val closing =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<ClearlistWatchApp>()
    private val phone = FakeWatchPhone()
    private val outbox = InMemoryBlobStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scenario: ActivityScenario<WatchActivity>? = null
    private var tilesChanged = 0

    @Before
    fun graph() {
        app.graph = WatchGraph(outbox, InMemoryBlobStore(), phone, scope) { tilesChanged++ }
    }

    @After
    fun stop() {
        scope.cancel()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun launch(intent: Intent = Intent(app, WatchActivity::class.java)) {
        scenario = ActivityScenario.launch(intent)
        compose.waitForIdle()
    }

    /** iOS ClearlistWatch_Watch_AppUITestsLaunchTests `testLaunch`: the app launches, here to Home with the phone's lists. */
    @Test
    fun testLaunch() {
        launch()
        waitFor { shows("Groceries") && shows("Other Lists") }
        // Starting asks the phone for fresh lists (iOS `requestSync` on activation).
        assertTrue(WatchMessage.RequestSync in phone.sent)
    }

    @Test
    fun `a tick from the list goes to the phone as a queued operation, which its answer clears`() {
        launch()
        waitFor { shows("Groceries") }
        compose.onNodeWithText("Groceries").performClick()
        waitFor { shows("2 of 5") }
        compose.onNode(hasText("Milk", substring = true) and hasClickAction()).performClick()
        waitFor { phone.toggles().isNotEmpty() }
        val sent = phone.toggles().single()
        assertEquals("0A1B2C3D-0000-4000-8000-000000000001", sent.toggle.itemId)
        assertEquals(true, sent.toggle.targetChecked)
        assertEquals(1L, sent.toggle.sourceSequence)
        assertEquals("gallery", sent.accountScope)
        waitFor { shows("3 of 5") }
        assertEquals(1, WatchOutbox(outbox).toggles("gallery").size)

        runBlocking {
            app.graph.messageReceived(
                WatchDataLayer.WATCH_PATH,
                WatchMessage.encode(WatchMessage.Receipt(true, sent.operationId, "gallery")),
            )
        }
        assertTrue(WatchOutbox(outbox).toggles("gallery").isEmpty())
        // The Tile is asked to redraw.
        waitFor { tilesChanged > 0 }
    }

    @Test
    fun `the listener service takes the phone's lists and answers, and the phone coming back replays the queue`() {
        val service = Robolectric.setupService(WatchListenerService::class.java)
        runBlocking { app.graph.started() }
        phone.reachable = false
        runBlocking { app.graph.session.toggleItem(WatchGallery.GROCERIES, "0A1B2C3D-0000-4000-8000-000000000001", false) }
        assertTrue(phone.toggles().isEmpty())

        // The phone's Clearlist comes within reach: the queued tick goes.
        phone.reachable = true
        service.onCapabilityChanged(
            object : com.google.android.gms.wearable.CapabilityInfo {
                override fun getName() = WatchDataLayer.PHONE_CAPABILITY

                override fun getNodes() = setOf(node())
            },
        )
        assertEquals(1, phone.toggles().size)

        // Fresh lists from the phone (signed out: the watch clears).
        runBlocking { app.graph.listsChanged(PhoneListsContext("", null, "", 2.0).toMap()) }
        assertTrue(
            app.graph.session.state.value.lists
                .isEmpty(),
        )
        // Another app's message is ignored.
        service.onMessageReceived(
            object : com.google.android.gms.wearable.MessageEvent {
                override fun getRequestId() = 1

                override fun getPath() = "/elsewhere"

                override fun getData() = byteArrayOf(1)

                override fun getSourceNodeId() = "phone"
            },
        )
    }

    /** The debug build's gallery (`--es ClearlistWatchGallery lists`): an emulator with no phone gets the gallery's lists. */
    @Test
    fun `the debug gallery hands the session the gallery's lists as the phone would`() {
        phone.last = null
        launch(Intent(app, WatchActivity::class.java).putExtra(WatchLaunchArguments.GALLERY, "lists"))
        waitFor { shows("Groceries") && shows("3 remaining") }
        assertTrue(app.graph.session.state.value.isReadyForChanges)
    }

    @Test
    fun `a Tile's tap opens its list, on a running app too`() {
        launch(Intent(app, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_LIST_ID, WatchGallery.GROCERIES))
        waitFor { shows("2 of 5") }
        scenario!!.onActivity { it.onNewIntent(Intent(app, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_LIST_ID, "loml")) }
        waitFor { shows("0 of 8") }
    }

    @Test
    fun `Couldn't Sync Changes shows the reason, and OK puts it away`() {
        phone.last = WatchGallery.context(WatchGallery.lists(readOnly = true))
        launch()
        waitFor { shows("Groceries") }
        runBlocking { app.graph.session.toggleItem(WatchGallery.GROCERIES, "0A1B2C3D-0000-4000-8000-000000000001", false) }
        waitFor { shows("Couldn’t Sync Changes") }
        assertTrue(shows("This list is read-only. Open Clearlist to refresh your access."))
        compose.onNodeWithText("OK").performClick()
        waitFor { !shows("Couldn’t Sync Changes") }
        assertEquals(null, app.graph.session.state.value.syncError)
    }

    private fun node() =
        object : com.google.android.gms.wearable.Node {
            override fun getId() = "phone"

            override fun getDisplayName() = "Phone"

            override fun isNearby() = true
        }
}
