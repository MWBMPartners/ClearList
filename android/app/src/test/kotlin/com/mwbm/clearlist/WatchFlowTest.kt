package com.mwbm.clearlist

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.wearable.MessageEvent
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchInboxError
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchToggle
import com.mwbm.clearlist.di.FakeWatchLink
import com.mwbm.clearlist.wear.PhoneWearListenerService
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The Wear OS companion's phone side on the app's Hilt graph (M13d; iOS `WatchConnectivityService`), with the Data
 * Layer faked ([com.mwbm.clearlist.di.TestWearModule]): a tick from a watch, as Play services hands it to the app's
 * listener service, ticks its item in Room through `CompanionToggles` (as the widget's do) and is acknowledged; the same
 * operation again, or one older than the last from that watch, is acknowledged and changes nothing; another account's
 * is refused in iOS's words; a sync request or a watch connecting sends the widget's lists. (A view-only copy's tick
 * is refused by `CompanionToggle.apply`, `ShoppingSessionTest` and `WatchCompanionTest`.) The watch app's side is `:wear`'s tests; the two together are `WatchCompanionTest`'s.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class WatchFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var store: ListStore

    @Inject lateinit var watch: FakeWatchLink

    @Inject lateinit var companion: WatchCompanion

    @Inject lateinit var widgetLists: WidgetLists

    @Inject lateinit var auth: AuthClient

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val now = Instant.now()
    private val groceries =
        ClearList(
            id = UUID.randomUUID(),
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            isPinned = true,
            createdAt = now,
            updatedAt = now,
        )
    private val milk = ListItem(name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = now)
    private val bread = ListItem(name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = now)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        hilt.inject()
        runBlocking { store.insertList(groceries, listOf(milk, bread)) }
    }

    @After
    fun tearDown() {
        background.cancel()
    }

    private fun waitFor(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun event(
        message: WatchMessage,
        path: String = WatchDataLayer.PHONE_PATH,
    ) = object : MessageEvent {
        override fun getRequestId() = 1

        override fun getPath() = path

        override fun getData() = WatchMessage.encode(message)

        override fun getSourceNodeId() = "watch-node"
    }

    /** Play services calls the listener on a worker thread; the sync engine's work comes back to the main one. */
    private fun deliver(
        message: WatchMessage,
        path: String = WatchDataLayer.PHONE_PATH,
    ) {
        val service = Robolectric.setupService(PhoneWearListenerService::class.java)
        val delivery = background.async { service.onMessageReceived(event(message, path)) }
        waitFor("the message handled") { delivery.isCompleted }
        runBlocking { delivery.await() }
    }

    private fun milk(): ListItem = runBlocking { store.items(groceries.key) }.first { it.id == milk.id }

    private fun tick(
        checked: Boolean,
        sequence: Long,
        id: UUID = UUID.randomUUID(),
        scope: String = auth.accountScope,
    ) = WatchMessage.Toggle(WatchToggle(groceries.id.toString(), milk.id.toString(), checked, now, "watch-a", sequence), scope, id)

    private fun receipts() = watch.sent.map { it.second }.filterIsInstance<WatchMessage.Receipt>()

    @Test
    fun `a watch's tick ticks the item once, and its replay is acknowledged without ticking again`() {
        val tap = tick(true, 1)
        deliver(tap)
        assertTrue(milk().isChecked)
        assertEquals(mapOf("watch-a" to 1L), milk().extensionToggleSequences)
        assertEquals(listOf(WatchMessage.Receipt(true, tap.operationId, auth.accountScope)), receipts())
        assertEquals("watch-node", watch.sent.single().first)

        // Unticked on the phone; the watch, which never heard back, sends the same tick again.
        runBlocking { store.edit(groceries.key) { saveItem(milk().copy(isChecked = false, checkedAt = null)) } }
        deliver(tap)
        assertFalse(milk().isChecked)
        assertEquals(listOf(true, true), receipts().map { it.accepted })

        // A delayed older tick from that watch can't undo a newer one.
        deliver(tick(false, 2))
        deliver(tick(true, 1))
        assertFalse(milk().isChecked)
        assertEquals(4, receipts().count { it.accepted })
    }

    @Test
    fun `another account's tick is refused in iOS's words, and messages on other paths are ignored`() {
        val other = tick(true, 1, scope = "someone-else")
        deliver(other)
        assertEquals(
            WatchMessage.Receipt(false, other.operationId, "someone-else", WatchInboxError.ACCOUNT_CHANGED.message),
            receipts().single(),
        )
        assertFalse(milk().isChecked)
        // The phone says so too, until seen (iOS's "Couldn't Save Changes", ContentView.swift:180-182, :206-212).
        assertEquals(WatchInboxError.ACCOUNT_CHANGED.message, companion.refusal.value)
        companion.refusalSeen()
        assertNull(companion.refusal.value)
        // Not the phone's path: nothing.
        deliver(tick(true, 2), path = "/somewhere-else")
        assertEquals(1, receipts().size)
    }

    @Test
    fun `a sync request sends the widget's lists, and a watch connecting gets them too`() {
        companion.follow(widgetLists.scoped, background)
        waitFor("the lists sent") { watch.putLists.isNotEmpty() }
        val first = watch.putLists.last()
        assertEquals(auth.accountScope, first.accountScope)
        val lists = checkNotNull(first.decodedLists())
        val sent = lists.single { it.id == groceries.id.toString() }
        assertEquals(listOf("Milk", "Sourdough"), sent.items.map { it.name })
        assertEquals(false, sent.isReadOnly)
        assertEquals(groceries.id.toString(), first.groceryListId)

        val before = watch.putLists.size
        deliver(WatchMessage.RequestSync)
        assertEquals(before + 1, watch.putLists.size)

        // A tick from the watch reaches the lists it's sent.
        deliver(tick(true, 1))
        waitFor(
            "the tick sent back",
        ) {
            watch.putLists
                .last()
                .decodedLists()!!
                .single { it.id == groceries.id.toString() }
                .items[0]
                .isChecked
        }

        val service = Robolectric.setupService(PhoneWearListenerService::class.java)
        val count = watch.putLists.size
        val connected =
            background.async {
                service.onCapabilityChanged(
                    object : com.google.android.gms.wearable.CapabilityInfo {
                        override fun getName() = WatchDataLayer.WATCH_CAPABILITY

                        override fun getNodes() = setOf(node())
                    },
                )
            }
        waitFor("the watch connected") { connected.isCompleted }
        assertEquals(count + 1, watch.putLists.size)
    }

    private fun node() =
        object : com.google.android.gms.wearable.Node {
            override fun getId() = "watch-node"

            override fun getDisplayName() = "Watch"

            override fun isNearby() = true
        }
}
