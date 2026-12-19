package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shopping notification's life (iOS `ShoppingActivityService`, ServicesShoppingActivityService.swift): a trip's
 * notice from start to Done or close, a receipt scan's beside it, stale ones, and taps with no shopping screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingActivityServiceTest {
    private val notices = FakeShoppingNotices()
    private var account = "user-a"
    private val activities = ShoppingActivityService(notices) { account }

    private val list = "11111111-1111-4111-8111-111111111111".uppercase()
    private val groceries = ShoppingLiveStart(list, "Groceries", "🛒", 3, "#34C759", ShoppingMode.SOLO)

    private fun item(
        id: String,
        checked: Boolean = false,
        listId: String = list,
    ) = LiveItem(id, listId, id, "🥛", checked)

    private fun state(
        checked: Int,
        vararg items: LiveItem,
    ) = ShoppingLiveState(checkedCount = checked, currentAisle = "🥛 Dairy", currentAisleItems = items.toList(), totalItems = 3)

    @Test
    fun `a trip's notice starts with its state, follows each change and keeps the account`() {
        activities.start(groceries, state(0, item("MILK"), item("EGGS")))
        assertTrue(activities.isShopping)
        assertEquals(ShoppingNotices.Notice(groceries, state(0, item("MILK"), item("EGGS")), "user-a"), notices.shopping)
        activities.update(state(1, item("MILK", checked = true), item("EGGS")))
        assertEquals(1, notices.shopping?.state?.checkedCount)
        assertFalse(notices.shopping!!.ending)
    }

    @Test
    fun `done leaves the last count on show for a few seconds, and nothing updates it after`() {
        activities.start(groceries, state(1, item("MILK", checked = true)))
        activities.end(checkedCount = 2, total = 3)
        val last = assertNotNull(notices.shopping)
        assertTrue(last.ending)
        assertEquals(ShoppingLiveState(checkedCount = 2, totalItems = 3), last.state)
        assertFalse(activities.isShopping)
        activities.update(state(3))
        assertEquals(last, notices.shopping)
        // Done twice ends nothing more.
        activities.end(3, 3)
        assertEquals(last, notices.shopping)
        assertEquals(5_000, ShoppingNotices.LINGER_MILLIS)
    }

    @Test
    fun `closing without done takes every notice away at once, a scan's too`() {
        activities.startReceiptScan()
        activities.start(groceries, state(0))
        activities.endAll()
        assertTrue(notices.onShow.isEmpty())
        assertFalse(activities.isShopping)
        activities.update(state(1))
        assertNull(notices.shopping)
    }

    @Test
    fun `without permission to post nothing starts`() {
        notices.enabled = false
        activities.start(groceries, state(0))
        assertFalse(activities.isShopping)
        activities.startReceiptScan()
        activities.update(state(1))
        assertTrue(notices.history.isEmpty())
    }

    @Test
    fun `a new trip replaces another's notice, and a receipt scan keeps its own`() {
        val scan = activities.startReceiptScan()
        activities.start(groceries, state(0))
        val party = groceries.copy(listId = "PARTY", listName = "Party", mode = ShoppingMode.COMBINED)
        activities.start(party, state(0))
        assertEquals(party, notices.shopping?.start)
        assertEquals(scan, notices.receiptScan?.start?.listId)
    }

    @Test
    fun `a receipt scan's notice belongs to its scan only`() {
        val first = activities.startReceiptScan()
        val scanning = assertNotNull(notices.receiptScan)
        assertEquals(
            listOf("Scanning Receipt", "🧾", first),
            listOf(scanning.start.listName, scanning.start.listEmoji, scanning.start.listId),
        )
        assertEquals(ShoppingLiveState(checkedCount = 0, scanItemsFound = 0), scanning.state)
        val second = activities.startReceiptScan()
        // The first scan finishing late touches nothing of the second's.
        activities.updateReceiptScan(9, "Aldi", first)
        activities.endReceiptScan(first)
        assertEquals(second, notices.receiptScan?.start?.listId)
        assertEquals(0, notices.receiptScan?.state?.scanItemsFound)
        activities.updateReceiptScan(7, "Tesco", second)
        assertEquals(ShoppingLiveState(checkedCount = 0, scanItemsFound = 7, scanStoreName = "Tesco"), notices.receiptScan?.state)
        // A scan never ends a trip's notice.
        activities.start(groceries, state(0))
        activities.endReceiptScan(second)
        assertNull(notices.receiptScan)
        assertNotNull(notices.shopping)
        // Scan progress never lands on the trip's notice either.
        activities.updateReceiptScan(3, null, second)
        assertNull(notices.receiptScan)
        assertEquals(groceries, notices.shopping?.start)
    }

    @Test
    fun `a stale notice an earlier process left goes at the first foreground only`() {
        notices.show(ShoppingNotices.Notice(groceries, state(1), "user-a"))
        activities.endStaleOnce()
        assertNull(notices.shopping)
        activities.start(groceries, state(0))
        activities.endStaleOnce()
        assertNotNull(notices.shopping)
    }

    @Test
    fun `with no trip running here, a tap shows on the notice at once`() {
        // A notice an earlier process left, and the app started just to take its tap.
        notices.show(ShoppingNotices.Notice(groceries, state(1, item("MILK"), item("EGGS", checked = true)), "user-a"))
        activities.reflectTap(list, "MILK", checked = true)
        val shown = assertNotNull(notices.shopping).state
        assertEquals(2, shown.checkedCount)
        assertEquals(listOf(true, true), shown.currentAisleItems?.map { it.isChecked })
        // An item it doesn't show moves the count of a solo trip's own list only.
        activities.reflectTap(list, "BREAD", checked = true)
        assertEquals(3, notices.shopping?.state?.checkedCount)
        activities.reflectTap("OTHER", "BREAD", checked = false)
        assertEquals(3, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `with a trip running here, its screen redraws the notice, not the tap`() {
        activities.start(groceries, state(1, item("MILK")))
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `a combined trip's tap moves only the rows it shows`() {
        val combined = groceries.copy(listId = "SESSION", mode = ShoppingMode.COMBINED)
        notices.show(ShoppingNotices.Notice(combined, state(0, item("MILK")), "user-a"))
        activities.reflectTap(list, "BREAD", checked = true)
        assertEquals(0, notices.shopping?.state?.checkedCount)
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }

    @Test
    fun `the last state after done takes no taps`() {
        activities.start(groceries, state(1, item("MILK")))
        activities.end(1, 3)
        activities.reflectTap(list, "MILK", checked = true)
        assertEquals(1, notices.shopping?.state?.checkedCount)
    }

    // Remote counts and the live registration (docs/widgets/DESIGN.md W28, W30)

    private class Host : ListAlertsHost {
        val registered = mutableListOf<List<UUID>>()
        var ended = 0

        override var isAuthenticated = true
        override val accountScope = "user-a"
        val calls = mutableListOf<String>()

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ) = NotifyReply(200, "{}")

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
            key: String?,
        ) = Unit

        override suspend fun unregisterPushDevice(token: String) = Unit

        override fun hasUnsentItems(listId: UUID) = false

        override suspend fun registerLiveActivity(
            token: String,
            listIds: List<UUID>,
        ) {
            calls += "register"
            registered += listIds
        }

        override suspend fun endLiveActivity(token: String) {
            calls += "end"
            ended++
        }
    }

    private fun TestScope.live(host: Host): ShoppingActivityService {
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        alerts.didRegister("token-token-token-token-token-token")
        runCurrent()
        return ShoppingActivityService(notices, alerts) { account }
    }

    private val sharedStart = groceries.copy(sharedListIds = listOf(list.lowercase()))

    @Test
    fun `a trip on a shared list registers it, and Done, closing or a trip with none ends it`() =
        runTest {
            val host = Host()
            val service = live(host)
            service.start(sharedStart, state(0))
            runCurrent()
            assertEquals(listOf(listOf(UUID.fromString(list))), host.registered)
            service.end(3, 3)
            runCurrent()
            assertEquals(1, host.ended)
            // Closing without Done ends it too, once.
            service.start(sharedStart, state(0))
            service.endAll()
            service.endAll()
            runCurrent()
            assertEquals(2, host.ended)
            // A trip on no shared list registers nothing, and ends an earlier registration.
            service.start(sharedStart, state(0))
            service.start(groceries, state(0))
            runCurrent()
            assertEquals(3, host.ended)
            assertEquals(3, host.registered.size)
        }

    @Test
    fun `without permission to post nothing is registered`() =
        runTest {
            val host = Host()
            val service = live(host)
            notices.enabled = false
            service.start(sharedStart, state(0))
            runCurrent()
            assertTrue(host.registered.isEmpty())
        }

    @Test
    fun `a live push's counts update the notice on show for those lists, with the names it already has`() =
        runTest {
            val service = live(Host())
            val rows = state(1, item("MILK", checked = true), item("EGGS"))
            service.start(sharedStart, rows)
            service.remoteCounts(2, 3, listOf(UUID.fromString(list)))
            val shown = assertNotNull(notices.shopping)
            assertEquals(2, shown.state.checkedCount)
            assertEquals(3, shown.state.totalItems)
            // Names and rows stay the device's own.
            assertEquals(rows.currentAisleItems, shown.state.currentAisleItems)
            assertEquals(sharedStart, shown.start)
            // Counts never exceed the total.
            service.remoteCounts(9, 3, listOf(UUID.fromString(list)))
            assertEquals(3, notices.shopping?.state?.checkedCount)
        }

    @Test
    fun `a live push for other lists, with no trip on show, or after Done changes nothing`() =
        runTest {
            val service = live(Host())
            service.remoteCounts(2, 3, listOf(UUID.fromString(list)))
            assertTrue(notices.history.isEmpty())
            service.start(sharedStart, state(0))
            val before = notices.history.size
            service.remoteCounts(2, 3, listOf(UUID.randomUUID()))
            service.remoteCounts(2, 3, emptyList())
            assertEquals(before, notices.history.size)
            service.end(3, 3)
            val last = notices.shopping
            service.remoteCounts(1, 3, listOf(UUID.fromString(list)))
            assertEquals(last, notices.shopping)
            // A solo trip on an unshared list takes no remote counts.
            service.start(groceries, state(0))
            service.remoteCounts(2, 3, listOf(UUID.fromString(list)))
            assertEquals(0, notices.shopping?.state?.checkedCount)
        }

    private fun nextId(): String? =
        notices.shopping
            ?.state
            ?.nextItem
            ?.id

    private fun rowIds(): List<String>? =
        notices.shopping
            ?.state
            ?.currentAisleItems
            ?.map { it.id }

    @Test
    fun `after a live push the pulled list moves the notice's next item on`() =
        runTest {
            val service = live(Host())
            service.start(sharedStart, state(0, item("MILK"), item("EGGS"), item("BREAD")))
            // Someone else ticks the milk: the push brings the count, and the notice still names the milk.
            service.remoteCounts(1, 3, listOf(UUID.fromString(list)))
            assertEquals("MILK", nextId())
            // Once the list is pulled, the rows follow it: the next item is the eggs, and the counts stay the push's.
            service.listPulled(UUID.fromString(list), mapOf("milk" to true, "eggs" to false, "bread" to false))
            val shown = assertNotNull(notices.shopping)
            assertEquals("EGGS", nextId())
            assertEquals(listOf(true, false, false), shown.state.currentAisleItems?.map { it.isChecked })
            assertEquals(1, shown.state.checkedCount)
            assertEquals(3, shown.state.totalItems)
            // An item someone removed leaves the rows; one the pull doesn't change leaves the notice alone.
            service.listPulled(UUID.fromString(list), mapOf("milk" to true, "bread" to false))
            assertEquals(listOf("MILK", "BREAD"), rowIds())
            val before = notices.history.size
            service.listPulled(UUID.fromString(list), mapOf("milk" to true, "bread" to false))
            assertEquals(before, notices.history.size)
        }

    @Test
    fun `a pulled list changes nothing for other lists, with no trip on show, or after Done`() =
        runTest {
            val service = live(Host())
            service.listPulled(UUID.fromString(list), mapOf("milk" to true))
            assertTrue(notices.history.isEmpty())
            service.start(sharedStart, state(0, item("MILK")))
            val before = notices.history.size
            service.listPulled(UUID.randomUUID(), mapOf("milk" to true))
            assertEquals(before, notices.history.size)
            service.end(3, 3)
            val last = notices.shopping
            service.listPulled(UUID.fromString(list), mapOf("milk" to true))
            assertEquals(last, notices.shopping)
        }

    @Test
    fun `personal lists, signed out and devices without a token register nothing`() =
        runTest {
            val personal = Host()
            live(personal).start(groceries, state(0))
            runCurrent()
            assertTrue(personal.calls.isEmpty())

            val signedOut = Host()
            val out = live(signedOut)
            signedOut.isAuthenticated = false
            out.start(sharedStart, state(0))
            runCurrent()
            assertTrue(signedOut.calls.isEmpty())

            // No push token yet: nothing goes, and nothing is left registered for a trip that has ended.
            val noToken = Host()
            val bare = ShoppingActivityService(notices, ListAlerts(InMemoryPreferenceStore(), noToken, backgroundScope)) { account }
            bare.start(sharedStart, state(0))
            runCurrent()
            assertTrue(noToken.calls.isEmpty())
        }

    @Test
    fun `a new trip's registration is never undone by the old trip's end`() =
        runTest {
            val host = Host()
            val service = live(host)
            service.start(sharedStart, state(0))
            val other = "22222222-2222-4222-8222-222222222222"
            service.start(groceries.copy(listId = other, sharedListIds = listOf(other)), state(0))
            runCurrent()
            assertEquals(listOf("register", "register"), host.calls)
            assertEquals(listOf(UUID.fromString(list), UUID.fromString(other)), host.registered.map { it.single() })
        }

    @Test
    fun `a style change updates the running shopping notice but not a receipt scan`() {
        activities.start(groceries, state(1, item("MILK")))
        val scan = activities.startReceiptScan()
        val before = notices.history.size
        activities.restyle()
        assertEquals(before + 1, notices.history.size)
        assertEquals(notices.shopping, notices.history.last())
        assertEquals(ShoppingNotices.Kind.SHOPPING, notices.history.last().kind)
        assertNotNull(notices.receiptScan)
        assertNotNull(scan)
        // After Done its last state is left alone.
        activities.end(3, 3)
        val ended = notices.history.size
        activities.restyle()
        assertEquals(ended, notices.history.size)
    }
}
