package com.mwbm.clearlist.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeShoppingNotices
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RecordingListAlertsHost
import com.mwbm.clearlist.core.data.RecordingRealtimeSocket
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * A large widget's row ticked (iOS `ToggleItemIntent` from the widget's `Button(intent:)`, applied as
 * `CompanionInboxApplier.processToggles` applies a queued toggle): the lists as the widget reads them from Room
 * ([WidgetLists]), the row's parameters as it draws them, and the tap through [ToggleItemAction] and
 * [CompanionToggles] into Room and the real sync engine, against the engine's scripted server. Signed in as Sam; the
 * time is 09:41 UTC on 30 October 2026.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class WidgetToggleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val t0 = Instant.parse("2026-10-30T09:00:00Z")
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val scope = MutableStateFlow(account)

    private val groceries =
        ClearList(
            id = testId(1),
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            isPinned = true,
            createdAt = t0,
            updatedAt = t0,
        )
    private val milk =
        ListItem(id = testId(10), name = "Milk", category = AisleCategory.DAIRY, quantity = 2.0, unit = "L", sortOrder = 0, createdAt = t0)
    private val bread = ListItem(id = testId(11), name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = t0)
    private val party =
        groceries.copy(
            id = testId(2),
            name = "Party",
            emoji = "🎉",
            isPinned = false,
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.EDITOR,
        )

    private class World(
        val store: RoomListStore,
        val lists: WidgetLists,
        val toggles: CompanionToggles,
        val purchases: RoomPurchaseHistoryStore,
    )

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.world(vararg lists: Pair<ClearList, List<ListItem>>): World {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        lists.forEach { (list, items) -> store.insertList(list, items) }
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val socket =
            RecordingRealtimeSocket()
        val realtime =
            RealtimeClient(backgroundScope, RealtimeSocketFactory { _, _, _ -> socket }, "https://example.invalid", "anon") {
                auth.currentAccessToken
            }
        val alerts = ListAlerts(InMemoryPreferenceStore(), RecordingListAlertsHost(), backgroundScope)
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts, realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val purchases = RoomPurchaseHistoryStore(db)
        val activities = ShoppingActivityService(FakeShoppingNotices()) { account }
        val toggles = CompanionToggles(store, repository, PurchaseHistoryRecorder(purchases) { now }, auth, activities) { now }
        val widgetLists = WidgetLists(store, RoomRememberedEmoji(db), settings, scope)
        return World(store, widgetLists, toggles, purchases)
    }

    /** What the large widget draws for the list called [name]. */
    private suspend fun World.large(name: String): WidgetContent.Large {
        val data: WidgetData = lists.data.first()
        return WidgetContent.large(checkNotNull(data.lists.firstOrNull { it.name == name }), now)
    }

    /** A tap on the large widget's row for [item], with the parameters the row was drawn with. */
    private suspend fun World.tap(
        content: WidgetContent.Large,
        item: ListItem,
    ): ListItem? {
        val row = content.rows.first { it.item.id == item.id.toString() }
        return ToggleItemAction.toggle(toggles, row.listId, row.item.id, row.item.isChecked, row.accountScope)
    }

    @Test
    fun `the widget reads the account's lists from Room, the grocery list first`() =
        runTest {
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, groceries.id.toString().uppercase())
            val world = world(groceries to listOf(milk, bread), party to listOf(milk.copy(id = testId(20))))
            val data = world.lists.data.first()
            assertEquals(listOf("Groceries", "Party"), data.lists.map { it.name })
            assertEquals(groceries.id.toString(), data.groceryId)
            assertEquals("Groceries", data.resolve(null)?.name)
            assertEquals(listOf("Milk", "Sourdough"), data.lists[0].items.map { it.name })
            assertEquals(account, data.lists[0].accountScope)
            // Signed out, the account's shared copy isn't shown.
            scope.value = "guest"
            assertEquals(
                listOf("Groceries"),
                world.lists.data
                    .first()
                    .lists
                    .map { it.name },
            )
        }

    @Test
    fun `a row's tap collects its item as iOS applies a queued toggle, bought, and the widget shows it`() =
        runTest {
            val world = world(groceries to listOf(milk, bread))
            val ticked = world.tap(world.large("Groceries"), milk)
            runCurrent()
            val stored = world.store.items(groceries.key).first { it.id == milk.id }
            assertEquals(stored, ticked)
            assertTrue(stored.isChecked)
            // Ticked at the tap's time; a personal list names nobody.
            assertEquals(now, stored.checkedAt)
            assertNull(stored.checkedBy)
            assertEquals(listOf("milk"), world.purchases.all().map { it.itemName })
            val after = world.large("Groceries")
            assertEquals("1 left", after.leftText)
            // The ticked item follows the one still to get.
            assertEquals(listOf("Sourdough", "Milk"), after.rows.map { it.item.name })
        }

    @Test
    fun `on a shared list the tap is signed and sent after the pause, with nothing in the feed`() =
        runTest {
            val world = world(party to listOf(milk, bread))
            backend.calls.clear()
            world.tap(world.large("Party"), milk)
            runCurrent()
            assertTrue(backend.patches.isEmpty())
            advanceTimeBy(500)
            runCurrent()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(JsonPrimitive(true), fields["is_checked"])
            assertEquals(JsonPrimitive("Sam"), fields["checked_by"])
            assertTrue(backend.activity.none { it.action == ActivityAction.CHECKED })
        }

    @Test
    fun `a view-only copy's rows can't be ticked, and a tap reaching it anyway changes nothing`() =
        runTest {
            val viewing = party.copy(shareRole = ShareRole.VIEWER)
            val world = world(viewing to listOf(milk))
            val content = world.large("Party")
            assertTrue(content.rows.none { it.tapIsOffered })
            assertFalse(content.offersAdd)
            assertNull(world.tap(content, milk))
            runCurrent()
            assertFalse(
                world.store
                    .items(viewing.key)
                    .single()
                    .isChecked,
            )
        }

    @Test
    fun `a row drawn for another account changes nothing`() =
        runTest {
            val world = world(groceries to listOf(milk))
            val row = world.large("Groceries").rows.single()
            assertNull(ToggleItemAction.toggle(world.toggles, row.listId, row.item.id, false, accountScope = "another-account"))
            runCurrent()
            assertFalse(
                world.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
        }
    // Snapshot v2 from Room (docs/widgets/DESIGN.md §4.2, W10, W12, W13): what the person may do is worked out by the app.

    @Test
    fun `v2 fields say what the person may do on a list with approval`() =
        runTest {
            val chores = party.copy(rules = ListRules(tickApproval = true))
            val pending =
                bread.copy(id = testId(21), tickPendingBy = "someone-else", tickPendingAt = t0, tickPendingName = "Alex", addedBy = "Alex")
            val world = world(chores to listOf(milk.copy(addedByUserId = "someone-else", addedBy = "Alex"), pending))
            val list =
                world.lists.data
                    .first()
                    .lists
                    .single()
            assertEquals(true, list.canAdd)
            assertEquals(false, list.isAdmin)
            assertEquals(true, list.needsApproval)
            assertEquals(true, list.isShared)
            assertEquals("grocery", list.listType)
            // An editor's tick under approval waits; the waiting tick isn't theirs, so the name stays unseen (W12).
            val tick = list.items.associate { it.name to it }
            assertEquals("pending", tick.getValue("Milk").tick)
            assertEquals("Alex", tick.getValue("Milk").addedBy)
            assertNull(tick.getValue("Sourdough").pendingBy)
            assertEquals(true, tick.getValue("Sourdough").isPending)
            assertNull(tick.getValue("Sourdough").pendingMine)
        }

    @Test
    fun `a viewer is offered nothing`() =
        runTest {
            val world = world(party.copy(shareRole = ShareRole.VIEWER) to listOf(milk))
            val list =
                world.lists.data
                    .first()
                    .lists
                    .single()
            assertEquals(false, list.canAdd)
            assertEquals(false, list.isAdmin)
            assertEquals("refused", list.items.single().tick)
        }

    @Test
    fun `a list's group is named only when the account can read the group, and the groups flow says so`() =
        runTest {
            val root =
                ClearList(id = testId(30), name = "Holiday", emoji = "🏖️", layout = GroupLayout.GROUP, createdAt = t0, updatedAt = t0)
            val inGroup = groceries.copy(groupId = root.id)
            val world = world(root to emptyList(), inGroup to listOf(milk))
            val list =
                world.lists.data
                    .first()
                    .lists
                    .single()
            assertEquals("Holiday", list.groupName)
            assertEquals(root.id.toString(), list.groupId)
            val group =
                world.lists.groups
                    .first()
                    .single()
            assertEquals(listOf(groceries.id.toString()), group.listIDs)
            assertEquals("Holiday", group.name)
            // A list-only member's device never stores the root: the list carries neither field.
            val orphan = world(groceries.copy(groupId = testId(31)) to listOf(milk))
            val bare =
                orphan.lists.data
                    .first()
                    .lists
                    .single()
            assertNull(bare.groupName)
            assertNull(bare.groupId)
            assertTrue(
                orphan.lists.groups
                    .first()
                    .isEmpty(),
            )
        }
}
