package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * The list screen's view model over the real Room store, repository and sync engine (against the engine's scripted
 * server and a fake realtime socket): what it shows and in what order, sorting, the Collected group, budget, viewer
 * rules, the writes (tick with purchase history, reorder, Clear Collected, budget, add) and the realtime channel
 * held while the screen shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private val now: Instant = t0.plusSeconds(3_600)
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val sent = mutableListOf<String>()

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private val groceries =
        ClearList(id = id(1), name = "Groceries", listType = ListType.GROCERY, accentColorHex = "#34C759", createdAt = t0, updatedAt = t0)
    private val milk = ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = t0)
    private val bread = ListItem(id = id(11), name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = t0)
    private val apples = ListItem(id = id(12), name = "Apples", category = AisleCategory.PRODUCE, sortOrder = 2, createdAt = t0)
    private val eggs =
        ListItem(
            id = id(13),
            name = "Eggs",
            category = AisleCategory.DAIRY,
            sortOrder = 3,
            isChecked = true,
            checkedAt = t0,
            createdAt = t0,
        )
    private val shared =
        groceries.copy(id = id(2), name = "Party", isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR)

    private class Screen(
        val vm: ListDetailViewModel,
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val repository: ListRepository,
    ) {
        val content: ListDetailContent get() = checkNotNull(vm.state.value.content)

        fun names(): List<List<String>> = content.sections.map { section -> section.items.map { it.name } }
    }

    private class Socket(
        val sent: MutableList<String>,
    ) : RealtimeSocket {
        override fun send(text: String): Boolean {
            sent += text
            return true
        }

        override fun close(code: Int) = Unit
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** The screen for [list] over what [seed] stored, signed in; Room, the engine and the view model on the test scheduler. */
    private suspend fun TestScope.screen(
        list: ClearList = groceries,
        seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {},
    ): Screen {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val store = RoomListStore(db)
        db.seed(store)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val realtime =
            RealtimeClient(backgroundScope, RealtimeSocketFactory { _, _, _ -> Socket(sent) }, "https://example.invalid", "anon") {
                auth.currentAccessToken
            }
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, realtime = realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val purchases = RoomPurchaseHistoryStore(db)
        val vm =
            ListDetailViewModel(
                list.id,
                store,
                repository,
                engine,
                auth,
                settings,
                RoomRememberedEmoji(db),
                purchases,
                PurchaseHistoryRecorder(purchases) { now },
                RoomAisleMemoryStore(db),
                Clock.fixed(now, ZoneOffset.UTC),
            )
        runCurrent()
        return Screen(vm, store, db, repository)
    }

    private fun joins(topic: String) =
        sent
            .map { Json.parseToJsonElement(it).jsonObject }
            .filter { it.getValue("topic").jsonPrimitive.content == topic }
            .map { it.getValue("event").jsonPrimitive.content }

    @Test
    fun `aisles follow the store's learned route, then the default order, with collected items apart`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk, bread, apples, eggs))
                    aisleMemoryDao().upsertLayout(LearnedStoreLayout("groceries", listOf("dairy", "produce"), 0.9, 4, t0).toEntity(id(90)))
                }
            val state = screen.vm.state.value
            assertTrue(state.loaded)
            assertFalse(state.isGone)
            assertEquals(
                listOf(AisleCategory.DAIRY, AisleCategory.PRODUCE, AisleCategory.BAKERY),
                screen.content.sections.map { it.category },
            )
            assertEquals(listOf(listOf("Milk"), listOf("Apples"), listOf("Sourdough")), screen.names())
            assertEquals(listOf("Eggs"), screen.content.collected.map { it.name })
            assertFalse(state.isCollectedExpanded)
            screen.vm.setCollectedExpanded(true)
            runCurrent()
            assertTrue(screen.vm.state.value.isCollectedExpanded)
        }

    @Test
    fun `sorting by name or date added, and edit mode only in category order`() =
        runTest {
            val late =
                ListItem(id = id(20), name = "aubergine", category = AisleCategory.PRODUCE, sortOrder = 0, createdAt = t0.plusSeconds(60))
            val early = ListItem(id = id(21), name = "Zucchini", category = AisleCategory.PRODUCE, sortOrder = 1, createdAt = t0)
            val screen = screen { it.insertList(groceries, listOf(late, early)) }
            assertEquals(listOf(listOf("aubergine", "Zucchini")), screen.names())

            screen.vm.setSortOrder(ItemSortOrder.ADDED)
            runCurrent()
            assertEquals(listOf(listOf("Zucchini", "aubergine")), screen.names())
            assertFalse(screen.content.offersReorder)
            screen.vm.setReordering(true)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)

            screen.vm.setSortOrder(ItemSortOrder.CATEGORY)
            screen.vm.setReordering(true)
            runCurrent()
            assertTrue(screen.vm.state.value.isReordering)
            // Leaving category order ends edit mode.
            screen.vm.setSortOrder(ItemSortOrder.NAME)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)
            assertEquals(listOf(listOf("aubergine", "Zucchini")), screen.names())
        }

    @Test
    fun `ticking writes through the repository and records the purchase, unticking takes it back`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.toggle(milk.id)
            runCurrent()
            assertEquals(listOf("Milk"), screen.content.collected.map { it.name })
            assertTrue(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            val record =
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .single()
            assertEquals("milk", record.itemName)
            assertEquals("Groceries", record.listName)
            assertEquals(now, record.purchasedAt)

            screen.vm.toggle(milk.id)
            runCurrent()
            assertFalse(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `templates and lists that aren't for groceries record no purchases`() =
        runTest {
            val template = groceries.copy(isTemplate = true)
            val todo = groceries.copy(id = id(3), listType = ListType.TODO)
            val screen =
                screen(template) {
                    it.insertList(template, listOf(milk))
                    it.insertList(todo, listOf(bread))
                }
            screen.vm.toggle(milk.id)
            runCurrent()
            assertTrue(
                screen.store
                    .items(template.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `a tick on a shared list goes to the server with who ticked it`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            backend.calls.clear()
            screen.vm.toggle(milk.id)
            runCurrent()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), fields.keys)
            assertEquals("Sam", (fields["checked_by"] as JsonPrimitive).content)
        }

    @Test
    fun `a reorder within an aisle writes the new order the person saw`() =
        runTest {
            val oats = ListItem(id = id(30), name = "Oats", sortOrder = 0, createdAt = t0)
            val rice = ListItem(id = id(31), name = "Rice", sortOrder = 1, createdAt = t0)
            val tea = ListItem(id = id(32), name = "Tea", sortOrder = 2, createdAt = t0)
            val screen = screen { it.insertList(groceries, listOf(oats, rice, tea)) }
            screen.vm.setReordering(true)
            // Tea dragged to the top (iOS onMove from [2] to 0).
            screen.vm.reorder(AisleCategory.OTHER, listOf(oats.id, rice.id, tea.id), 2, 0)
            runCurrent()
            assertEquals(listOf(listOf("Tea", "Oats", "Rice")), screen.names())
            assertEquals(
                listOf(0, 1, 2),
                screen.store
                    .items(groceries.key)
                    .sortedBy { it.sortOrder }
                    .map { it.sortOrder },
            )

            // Not in another order: by name, a drag changes nothing.
            screen.vm.setSortOrder(ItemSortOrder.NAME)
            screen.vm.reorder(AisleCategory.OTHER, listOf(oats.id, rice.id, tea.id), 0, 3)
            runCurrent()
            screen.vm.setSortOrder(ItemSortOrder.CATEGORY)
            runCurrent()
            assertEquals(listOf(listOf("Tea", "Oats", "Rice")), screen.names())
        }

    @Test
    fun `Clear Collected removes the ticked items and closes the group`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, eggs)) }
            screen.vm.setCollectedExpanded(true)
            assertTrue(screen.content.offersClearCollected)
            screen.vm.clearCollected()
            runCurrent()
            assertEquals(listOf("Milk"), screen.store.items(groceries.key).map { it.name })
            assertTrue(screen.content.collected.isEmpty())
            assertFalse(screen.vm.state.value.isCollectedExpanded)
        }

    @Test
    fun `the budget is set from what was typed, removed, and the banner follows`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk.copy(estimatedPrice = 3.0))) }
            assertNull(screen.content.budgetBanner?.budget)
            screen.vm.saveBudget("80,50", Locale.GERMANY)
            runCurrent()
            assertEquals(80.5, screen.store.list(groceries.key)?.budget)
            assertEquals(80.5, screen.content.budgetBanner?.budget)

            screen.vm.saveBudget("0")
            runCurrent()
            assertNull(screen.store.list(groceries.key)?.budget)
            screen.vm.saveBudget("12.00")
            runCurrent()
            screen.vm.removeBudget()
            runCurrent()
            assertNull(screen.store.list(groceries.key)?.budget)
            // The banner stays for the priced item: "Tap to set a budget".
            assertEquals(3.0, screen.content.budgetBanner?.spent)
            assertEquals("GBP", screen.vm.state.value.currencyCode)
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            runCurrent()
            assertEquals("EUR", screen.vm.state.value.currencyCode)
        }

    @Test
    fun `a view-only copy shows its items and takes no tick, reorder, clear, budget or add`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val screen = screen(viewer) { it.insertList(viewer, listOf(milk, eggs)) }
            assertTrue(screen.content.isReadOnly)
            assertEquals(listOf(listOf("Milk")), screen.names())

            screen.vm.toggle(milk.id)
            screen.vm.clearCollected()
            screen.vm.saveBudget("50")
            screen.vm.reorder(AisleCategory.DAIRY, listOf(milk.id), 0, 1)
            assertFalse(screen.vm.addItem("Bread"))
            screen.vm.setReordering(true)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)
            val stored = screen.store.items(viewer.key)
            assertEquals(listOf(false, true), stored.sortedBy { it.sortOrder }.map { it.isChecked })
            assertNull(screen.store.list(viewer.key)?.budget)
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `adding uses the remembered emoji, the catalog's aisle and the remembered amount, and says what it added`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id = id(40), itemName = "bananas", emoji = "🍌"))
                    for (day in 0L..2L) {
                        purchaseHistoryDao().upsert(
                            PurchaseRecord.create("Bananas", 6.0, "each", t0.minusSeconds(day * 86_400), listName = "Groceries").toEntity(),
                        )
                    }
                }
            assertFalse(screen.vm.addItem("   "))
            screen.vm.addedItems.test {
                assertTrue(screen.vm.addItem(" Bananas "))
                runCurrent()
                val added = screen.store.items(groceries.key).single { it.name == "Bananas" }
                assertEquals(added.id, awaitItem())
                assertEquals("🍌", added.emoji)
                assertEquals(AisleCategory.PRODUCE, added.category)
                assertEquals(6.0, added.quantity, 0.0)
                assertEquals(1, added.sortOrder)
                assertEquals(now, added.createdAt)
            }
            assertEquals("🍌", screen.vm.state.value.rememberedEmoji["bananas"])

            // Smart Quantity Suggestions off: one, each.
            settings.set(AppSetting.SMART_SUGGESTIONS, false)
            screen.vm.addItem("Bananas")
            runCurrent()
            assertEquals(
                listOf(6.0, 1.0),
                screen.store
                    .items(groceries.key)
                    .filter {
                        it.name == "Bananas"
                    }.sortedBy { it.sortOrder }
                    .map { it.quantity },
            )
        }

    @Test
    fun `a shared list holds its channel while the screen shows, with its members in the header`() =
        runTest {
            backend.members =
                listOf(
                    ListShareMember("row-me", shared.id.toString(), account, "editor", "Sam"),
                    ListShareMember("row-jo", shared.id.toString(), "user-b", "owner", "Jo"),
                )
            // The server still has the list (a missing row would read as access lost).
            backend.remoteLists[shared.id] =
                RemoteList(
                    id = shared.id.toString(),
                    userId = "user-b",
                    name = "Party",
                    emoji = shared.emoji,
                    listType = "grocery",
                    accentColorHex = shared.accentColorHex,
                    updatedAt = "2026-10-28T09:00:00Z",
                )
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            val topic = CoopChannel.topic(shared.id)
            assertTrue(joins(topic).isEmpty())

            screen.vm.shown()
            runCurrent()
            assertEquals("phx_join", joins(topic).first())
            assertEquals(listOf("Jo"), screen.content.otherNames)

            screen.vm.hidden()
            runCurrent()
            assertEquals("phx_leave", joins(topic).last())
            // Showing it again opens it once more, and only once.
            screen.vm.shown()
            screen.vm.shown()
            runCurrent()
            assertEquals(2, joins(topic).count { it == "phx_join" })
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `a list deleted elsewhere closes the screen, and an id that isn't here is gone at once`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(screen.vm.state.value.isGone)
            screen.store.edit(groceries.key) { deleteList() }
            runCurrent()
            assertTrue(screen.vm.state.value.isGone)
            assertNull(screen.vm.state.value.content)

            val missing = screen(groceries.copy(id = id(99)))
            assertTrue(missing.vm.state.value.loaded)
            assertTrue(missing.vm.state.value.isGone)
            advanceTimeBy(1)
        }
}
