package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.NutritionCacheEntity
import com.mwbm.clearlist.core.database.entity.ReceiptEntity
import com.mwbm.clearlist.core.database.entity.ReceiptItemEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketItemEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.ReceiptMaintenance
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * The start-up pipeline's local steps over Room: ports of iOS StarterGroceryListTests (Round2AppShellTests.swift:153-199),
 * plus the interrupted item delete, the trip tidy-up, completion dates and the product-key rebuild, each run twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RoomStartupMaintenanceTest {
    private val opened = mutableListOf<ClearlistDatabase>()
    private val settings = InMemoryAppSettings()
    private val prefs = InMemoryPreferenceStore()
    private val backend = FakeBackend()
    private var now: Instant = T0

    private class Launch(
        val db: ClearlistDatabase,
        val store: RoomSharedListStore,
        val engine: SharedListSyncEngine,
        val maintenance: RoomStartupMaintenance,
    ) {
        val lists get() = db.clearListDao()
        val items get() = db.listItemDao()
    }

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private fun TestScope.launch(signedIn: Boolean = false): Launch {
        val db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase()) else null
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val store = RoomSharedListStore(db)
        val engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
        val maintenance =
            RoomStartupMaintenance(
                db,
                store,
                settings,
                prefs,
                engine,
                auth,
                PendingItemDelete(prefs),
                clock = { now },
                zone = { ZoneOffset.UTC },
                locale = { Locale.UK },
            )
        return Launch(db, store, engine, maintenance)
    }

    private suspend fun Launch.allLists() = lists.allLists().map { it.toDomain() }

    private suspend fun Launch.put(
        list: ClearList,
        vararg listItems: ListItem,
    ) {
        store.saveList(list)
        listItems.forEach { store.saveItem(list.id, it, list.sharedAccountScope ?: ACCOUNT_A) }
    }

    // Starter Groceries

    @Test
    fun `seeds only into an empty store`() =
        runTest {
            val app = launch()
            app.maintenance.seedOrSettleStarterList()
            val starter = app.allLists().single()
            assertTrue(starter.name == "Groceries" && starter.isPinned && starter.listType == ListType.GROCERY)
            assertEquals("🛒", starter.emoji)
            assertEquals("#34C759", starter.accentColorHex)
            assertFalse(starter.isSharedRemotely)
            assertEquals(ClearList.UNASSIGNED_SCOPE, starter.backupAccountScope)
            assertEquals(starter.id.toString().uppercase(), settings[AppSetting.NATIVE_GROCERY_LIST_ID])
            app.maintenance.seedOrSettleStarterList()
            assertEquals(1, app.lists.count())
        }

    @Test
    fun `an unused starter goes once older groceries arrive from iCloud`() =
        runTest {
            val app = launch()
            assertFalse(app.maintenance.seedOrSettleStarterList())
            val starter = app.allLists().single()

            val older = T0.minusSeconds(86_400 * 30)
            app.put(ClearList(name = "Groceries", listType = ListType.GROCERY, isPinned = true, createdAt = older, updatedAt = older))
            assertTrue(app.maintenance.seedOrSettleStarterList())

            val remaining = app.allLists()
            assertEquals(1, remaining.size)
            assertEquals(older, remaining.single().createdAt)
            assertNull(app.lists.list(PERSONAL_SCOPE, starter.id))
        }

    @Test
    fun `a starter in use or without an older personal grocery list stays`() =
        runTest {
            val app = launch()
            app.maintenance.seedOrSettleStarterList()
            val starter = app.allLists().single()
            val older = T0.minusSeconds(86_400)

            // Newer lists (made by the user since) and shared lists don't replace it.
            val later = T0.plusSeconds(60)
            app.put(ClearList(name = "Big Shop", listType = ListType.GROCERY, createdAt = later, updatedAt = later))
            app.put(
                ClearList(
                    name = "House",
                    listType = ListType.GROCERY,
                    createdAt = older,
                    updatedAt = older,
                    isSharedRemotely = true,
                    sharedAccountScope = ACCOUNT_A,
                    shareRole = ShareRole.EDITOR,
                ),
            )
            assertFalse(app.maintenance.seedOrSettleStarterList())

            app.put(ClearList(name = "Groceries", listType = ListType.GROCERY, createdAt = older, updatedAt = older))
            app.store.saveItem(starter.id, ListItem(name = "Milk"), ACCOUNT_A)
            assertTrue(app.maintenance.seedOrSettleStarterList())
            assertNotNull(app.lists.list(PERSONAL_SCOPE, starter.id))
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, id(99).toString().uppercase())
            assertTrue(app.maintenance.seedOrSettleStarterList())
        }

    @Test
    fun `the starter is decided once per install, so emptying the store later seeds nothing`() =
        runTest {
            val app = launch(signedIn = true)
            app.put(ClearList(id = id(1), name = "Restored", createdAt = T0, updatedAt = T0))
            assertTrue(app.maintenance.seedOrSettleStarterList())
            assertEquals("none", settings[AppSetting.NATIVE_GROCERY_LIST_ID])
            app.lists.delete(PERSONAL_SCOPE, id(1))
            assertTrue(app.maintenance.seedOrSettleStarterList())
            assertEquals(0, app.lists.count())
        }

    @Test
    fun `a starter seeded while signed in is backed up by that account`() =
        runTest {
            val app = launch(signedIn = true)
            app.maintenance.seedOrSettleStarterList()
            assertEquals(ACCOUNT_A, app.allLists().single().backupAccountScope)
        }

    // Interrupted item delete

    @Test
    fun `a personal item whose deletion the app died during is deleted at the next launch`() =
        runTest {
            val app = launch()
            val milk = ListItem(id = id(10), name = "Milk")
            val eggs = ListItem(id = id(11), name = "Eggs")
            app.put(ClearList(id = id(1), name = "Groceries", createdAt = T0, updatedAt = T0), milk, eggs)
            PendingItemDelete(prefs).record(milk.id)
            app.maintenance.finishInterruptedItemDelete()
            assertEquals(listOf("Eggs"), app.items.items(PERSONAL_SCOPE, id(1)).map { it.name })
            assertNull(PendingItemDelete(prefs).recordedId)
            // Nothing recorded: nothing happens.
            app.maintenance.finishInterruptedItemDelete()
            assertEquals(1, app.items.items(PERSONAL_SCOPE, id(1)).size)
        }

    @Test
    fun `a shared item whose deletion the app died during sends its deletion, then goes`() =
        runTest {
            val app = launch(signedIn = true)
            val list =
                ClearList(
                    id = id(1),
                    name = "House",
                    isSharedRemotely = true,
                    sharedAccountScope = ACCOUNT_A,
                    shareRole = ShareRole.EDITOR,
                    createdAt = T0,
                    updatedAt = T0,
                )
            val milk = ListItem(id = id(10), name = "Milk")
            app.put(list, milk)
            backend.offline = true
            app.engine.configure()
            PendingItemDelete(prefs).record(milk.id)
            app.maintenance.finishInterruptedItemDelete()
            runCurrent()
            assertTrue(app.items.items(ACCOUNT_A, id(1)).isEmpty())
            backend.offline = false
            app.engine.flushQueues()
            runCurrent()
            assertTrue("delete" in backend.requests())
        }

    // Permanent lists

    @Test
    fun `an ended trip is archived and cleared once, however often launch runs`() =
        runTest {
            val app = launch()
            val weekly =
                ClearList(id = id(1), name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true, createdAt = T0, updatedAt = T0)
            app.put(
                weekly,
                ListItem(id = id(10), name = "Bread"),
                ListItem(id = id(11), name = "Milk", isChecked = true, checkedAt = T0.minusSeconds(13 * 3_600)),
            )
            app.maintenance.archiveEndedPermanentTrips()
            app.maintenance.archiveEndedPermanentTrips()
            val archives = app.allLists().filter { it.isArchived }
            assertEquals(1, archives.size)
            assertEquals("Weekly Shop · 27 Oct 2026", archives.single().name)
            assertEquals("Completed", archives.single().archiveReason)
            assertEquals(listOf("Milk"), app.items.items(PERSONAL_SCOPE, archives.single().id).map { it.name })
            assertEquals(listOf("Bread"), app.items.items(PERSONAL_SCOPE, weekly.id).map { it.name })
            val live = checkNotNull(app.lists.list(PERSONAL_SCOPE, weekly.id)).toDomain()
            assertTrue(live.isPermanent && !live.isArchived)
            assertEquals(now, live.updatedAt)
        }

    @Test
    fun `a trip still in progress and shared permanent lists are left alone`() =
        runTest {
            val app = launch(signedIn = true)
            val recent = ListItem(id = id(10), name = "Milk", isChecked = true, checkedAt = T0.minusSeconds(3_600))
            app.put(ClearList(id = id(1), name = "Weekly", isPermanent = true, createdAt = T0, updatedAt = T0), recent)
            val shared =
                ClearList(
                    id = id(2),
                    name = "House",
                    isPermanent = true,
                    isSharedRemotely = true,
                    sharedAccountScope = ACCOUNT_A,
                    shareRole = ShareRole.OWNER,
                    createdAt = T0,
                    updatedAt = T0,
                )
            app.put(shared, ListItem(id = id(11), name = "Tea", isChecked = true, checkedAt = T0.minusSeconds(86_400)))
            app.maintenance.archiveEndedPermanentTrips()
            assertEquals(2, app.lists.count())
            assertEquals(1, app.items.items(PERSONAL_SCOPE, id(1)).size)
            assertEquals(1, app.items.items(ACCOUNT_A, id(2)).size)
        }

    // Completion dates

    @Test
    fun `completion dates are set when every item is ticked, kept, and cleared when one isn't`() =
        runTest {
            val app = launch()
            val party = ClearList(id = id(1), name = "Party", createdAt = T0, updatedAt = T0)
            app.put(party, ListItem(id = id(10), name = "Cake", isChecked = true))
            val weekly = ClearList(id = id(2), name = "Weekly", isPermanent = true, createdAt = T0, updatedAt = T0)
            app.put(weekly, ListItem(name = "Tea", isChecked = true))
            app.put(ClearList(id = id(3), name = "Empty", completedAt = T0, createdAt = T0, updatedAt = T0))
            app.maintenance.updateListCompletionDates()
            assertEquals(T0, app.lists.list(PERSONAL_SCOPE, id(1))?.completedAt)
            assertNull(app.lists.list(PERSONAL_SCOPE, id(2))?.completedAt)
            assertNull(app.lists.list(PERSONAL_SCOPE, id(3))?.completedAt)
            // Only the date changes: the list wasn't edited.
            assertEquals(T0, app.lists.list(PERSONAL_SCOPE, id(1))?.updatedAt)

            now = T0.plusSeconds(600)
            app.maintenance.updateListCompletionDates()
            assertEquals(T0, app.lists.list(PERSONAL_SCOPE, id(1))?.completedAt)

            app.store.saveItem(party.id, ListItem(id = id(11), name = "Candles"), ACCOUNT_A)
            app.maintenance.updateListCompletionDates()
            assertNull(app.lists.list(PERSONAL_SCOPE, id(1))?.completedAt)
        }

    // Product keys

    @Test
    fun `product keys are rebuilt once per key version`() =
        runTest {
            val app = launch()
            val name = "Tesco Semi Skimmed Milk 2.272L"
            val receipts = app.db.receiptDao()
            receipts.save(
                ReceiptEntity(id = id(1), receiptDate = T0),
                listOf(ReceiptItemEntity(id = id(2), receiptId = id(1), name = name, normalizedName = "")),
            )
            app.db.trackedBasketDao().save(
                TrackedBasketEntity(id = id(3)),
                listOf(TrackedBasketItemEntity(id = id(4), basketId = id(3), normalizedItemName = name, displayName = name)),
            )
            app.db.nutritionCacheDao().upsert(NutritionCacheEntity(id = id(5), normalizedItemName = name))
            val key = ProductName.canonical(name)
            assertNotEquals(name, key)

            app.maintenance.rebuildProductKeysIfNeeded()
            assertEquals(key, receipts.allItems().single().normalizedName)
            assertEquals(
                key,
                app.db
                    .trackedBasketDao()
                    .allItems()
                    .single()
                    .normalizedItemName,
            )
            assertEquals(
                key,
                app.db
                    .nutritionCacheDao()
                    .allRows()
                    .single()
                    .normalizedItemName,
            )
            assertEquals(ReceiptMaintenance.PRODUCT_KEYS_VERSION.toString(), prefs.getString(ReceiptMaintenance.PRODUCT_KEYS_VERSION_KEY))

            // Done for this version: a key written since stays as it is.
            receipts.upsertItems(listOf(receipts.allItems().single().copy(normalizedName = "")))
            app.maintenance.rebuildProductKeysIfNeeded()
            assertEquals("", receipts.allItems().single().normalizedName)
        }
}
