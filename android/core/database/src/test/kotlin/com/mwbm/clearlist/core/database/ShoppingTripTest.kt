package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingTripFinisher
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * What shopping mode writes, over Room with the real sync engine against its scripted server: collecting and
 * uncollecting by a swipe ([ListRepository.setChecked]), a permanent list's trip archived and cleared
 * ([ListRepository.archiveTripAndClear]), a trip's route kept and learned ([RoomAisleMemoryStore.recordPath]) and
 * Finish ([ShoppingTripFinisher]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingTripTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = Instant.parse("2026-10-28T18:30:00Z")

    private val shared =
        ClearList(
            id = id(1),
            name = "Party",
            listType = ListType.GROCERY,
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT_A,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
            createdAt = T0,
            updatedAt = T0,
        )
    private val weekly =
        ClearList(id = id(2), name = "Weekly", listType = ListType.GROCERY, isPermanent = true, createdAt = T0, updatedAt = T0)
    private val milk =
        ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = T0, estimatedPrice = 1.45)
    private val eggs = ListItem(id = id(11), name = "Eggs", category = AisleCategory.DAIRY, sortOrder = 1, createdAt = T0)

    private inner class App(
        val db: ClearlistDatabase,
        val engine: SharedListSyncEngine,
        auth: AuthClient,
    ) {
        val store = RoomListStore(db)
        val repository = ListRepository(store, engine, auth, clock = { now })
        val routes = RoomAisleMemoryStore(db)
        val finisher = ShoppingTripFinisher(store, repository, routes) { now }

        suspend fun items(list: ClearList) = store.items(list.key)

        /** Every stored list, archived or not, as this device keeps them. */
        suspend fun allLists() = db.clearListDao().allLists().map { it.toDomain() }
    }

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    /** Signed in as account A over what [seed] stored; the engine configured offline, then online with the name loaded. */
    private suspend fun TestScope.start(seed: suspend RoomListStore.() -> Unit = {}): App {
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        RoomListStore(db).seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        return App(db, engine, auth)
    }

    private suspend fun RoomListStore.put(
        list: ClearList,
        vararg items: ListItem,
    ) = insertList(list, items.toList())

    // Collecting by a swipe

    @Test
    fun `a swipe collects an item, sent with who and when like a tick, and the list is updated`() =
        runTest {
            val app = start { put(shared, milk) }

            val collected = app.repository.setChecked(shared, milk.id, checked = true)
            runCurrent()

            assertTrue(collected!!.isChecked)
            assertEquals("Sam", collected.checkedBy)
            assertEquals(now, collected.checkedAt)
            val (patched, tick) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), tick.keys)
            assertEquals(JsonPrimitive(true), tick["is_checked"])
            assertEquals(ActivityAction.CHECKED, backend.activity.single().action)
            assertEquals(now, app.store.list(shared.key)?.updatedAt)
        }

    @Test
    fun `a swipe never undoes what someone else did meanwhile`() =
        runTest {
            val ticked = milk.copy(isChecked = true, checkedBy = "Jo", checkedAt = T0)
            val app = start { put(shared, ticked, eggs) }

            // Collected by Jo already: collecting it again changes nothing and sends nothing.
            assertNull(app.repository.setChecked(shared, milk.id, checked = true))
            // Not collected: uncollecting it changes nothing either.
            assertNull(app.repository.setChecked(shared, eggs.id, checked = false))
            runCurrent()

            assertTrue(backend.requests().isEmpty())
            assertEquals("Jo", app.items(shared).first { it.id == milk.id }.checkedBy)
            assertEquals(T0, app.store.list(shared.key)?.updatedAt)
        }

    @Test
    fun `a swipe back uncollects, clearing who and when together`() =
        runTest {
            val app = start { put(shared, milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = T0)) }

            val back = app.repository.setChecked(shared, milk.id, checked = false)
            runCurrent()

            assertFalse(back!!.isChecked)
            assertNull(back.checkedBy)
            assertNull(back.checkedAt)
            assertEquals(
                setOf("is_checked", "checked_by", "checked_at"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertEquals(ActivityAction.UNCHECKED, backend.activity.single().action)
        }

    @Test
    fun `a view-only copy can't be collected, and a personal list never says who`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val app = start { put(viewer, milk) }
            assertNull(app.repository.setChecked(viewer, milk.id, checked = true))

            app.store.put(weekly, eggs)
            val collected = app.repository.setChecked(weekly, eggs.id, checked = true)
            runCurrent()
            assertTrue(collected!!.isChecked)
            assertNull(collected.checkedBy)
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `combined shopping signs a personal list's collections too, and nothing is sent for it`() =
        runTest {
            val app = start { put(weekly, eggs) }

            val collected = app.repository.setChecked(weekly, eggs.id, checked = true, signedOnPersonalLists = true)
            runCurrent()

            assertEquals("Sam", collected!!.checkedBy)
            assertEquals(now, collected.checkedAt)
            assertEquals("Sam", app.items(weekly).single().checkedBy)
            assertTrue(backend.requests().isEmpty())
            // Uncollected, who and when go together.
            val back = app.repository.setChecked(weekly, eggs.id, checked = false, signedOnPersonalLists = true)
            assertNull(back!!.checkedBy)
            assertNull(back.checkedAt)
        }

    // A permanent list's trip

    @Test
    fun `finishing a permanent list keeps a dated copy of what was collected in the archive and clears it`() =
        runTest {
            val bread = ListItem(id = id(12), name = "Bread", sortOrder = 2, createdAt = T0)
            val app =
                start {
                    put(
                        weekly.copy(completedAt = T0),
                        milk.copy(isChecked = true, checkedAt = T0),
                        eggs.copy(isChecked = true, checkedAt = T0),
                        bread,
                    )
                }

            val archive = app.repository.archiveTripAndClear(weekly, ZoneOffset.UTC, Locale.UK)

            assertNotNull(archive)
            assertEquals("Weekly · 28 Oct 2026", archive!!.name)
            assertTrue(archive.isArchived)
            assertEquals("Completed", archive.archiveReason)
            assertFalse(archive.isPermanent)
            // A new personal list, backed up by the signed-in account (iOS `bindNewPersonalList`).
            assertFalse(archive.isSharedRemotely)
            assertEquals(ACCOUNT_A, archive.backupAccountScope)
            val kept = app.items(archive)
            assertEquals(listOf("Milk", "Eggs"), kept.sortedBy { it.sortOrder }.map { it.name })
            assertTrue(kept.all { it.isChecked && it.id != milk.id && it.id != eggs.id })
            assertEquals(1.45, kept.first { it.name == "Milk" }.estimatedPrice)
            // The list itself: what's left to get, no longer complete, still permanent and not archived.
            assertEquals(listOf("Bread"), app.items(weekly).map { it.name })
            val live = app.store.list(weekly.key)!!
            assertNull(live.completedAt)
            assertTrue(live.isPermanent)
            assertFalse(live.isArchived)
            assertEquals(now, live.updatedAt)
            assertNull(app.db.listItemDao().item(PERSONAL_SCOPE, milk.id))
        }

    @Test
    fun `a shared permanent list's trip sends a deletion for each collected item, and its archive stays on this device`() =
        runTest {
            val permanent = shared.copy(isPermanent = true)
            val app = start { put(permanent, milk.copy(isChecked = true, checkedAt = T0), eggs) }

            val archive = app.repository.archiveTripAndClear(permanent, ZoneOffset.UTC, Locale.UK)
            runCurrent()

            assertEquals(listOf("delete"), backend.requests())
            assertEquals(listOf(ActivityAction.DELETED), backend.activity.map { it.action })
            assertEquals(listOf("Eggs"), app.items(permanent).map { it.name })
            assertEquals(listOf("Milk"), app.items(archive!!).map { it.name })
            assertNull(archive.sharedAccountScope)
            // Nothing about the archive goes to the server.
            assertTrue(backend.upserted.isEmpty())
            assertTrue(backend.listRows.isEmpty())
        }

    @Test
    fun `only a permanent list with something collected, that this user can edit, is archived`() =
        runTest {
            val everyday = weekly.copy(id = id(3), isPermanent = false)
            val viewer = shared.copy(isPermanent = true, shareRole = ShareRole.VIEWER)
            val nothing = weekly.copy(id = id(4))
            val app =
                start {
                    put(everyday, milk.copy(isChecked = true))
                    put(viewer, eggs.copy(isChecked = true))
                    put(nothing, ListItem(id = id(13), name = "Tea", createdAt = T0))
                }

            assertNull(app.repository.archiveTripAndClear(everyday))
            assertNull(app.repository.archiveTripAndClear(viewer))
            assertNull(app.repository.archiveTripAndClear(nothing))
            assertEquals(3, app.allLists().size)
            assertEquals(1, app.items(everyday).size)
        }

    // Route learning

    @Test
    fun `a store's route is learned from its third trip, kept as one row, and follows the newest twenty trips`() =
        runTest {
            val app = start()
            val produceFirst = listOf("produce", "bakery", "dairy")

            fun trip(
                minutes: Long,
                sequence: List<String> = produceFirst,
            ) = ShoppingPath("groceries", sequence, 6, now.plusSeconds(minutes * 60))

            app.routes.recordPath(trip(0))
            app.routes.recordPath(trip(1))
            assertNull(app.routes.learnedLayout("Groceries"))

            app.routes.recordPath(trip(2))
            val learned = app.routes.learnedLayout(" GROCERIES ")!!
            assertEquals(produceFirst, learned.learnedOrder.take(3))
            assertEquals(1.0, learned.confidence, 0.0)
            assertEquals(3, learned.tripCount)
            assertEquals(now.plusSeconds(120), learned.lastUpdatedAt)

            // Twenty-five more trips the other way round: only the newest twenty count, and the route turns.
            repeat(25) { app.routes.recordPath(trip(10L + it, produceFirst.reversed())) }
            val turned = app.routes.learnedLayout("groceries")!!
            assertEquals(produceFirst.reversed(), turned.learnedOrder.take(3))
            assertEquals(AisleMemory.TRIPS_KEPT, turned.tripCount)
            assertEquals(
                AisleMemory.TRIPS_KEPT,
                app.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .size,
            )
            assertEquals(
                1,
                app.db
                    .aisleMemoryDao()
                    .observeLayouts()
                    .first()
                    .size,
            )
        }

    /**
     * iOS Cycle2AisleAndRecipeTests `learnedRouteFollowsMajorityOrderWithAverageEdgeStrength`, through the store as iOS
     * runs it (`AisleMemoryService.recordPath`, then `learnedLayout(for:)`); J2 ported the maths alone.
     */
    @Test
    fun `learned route follows majority order with average edge strength`() =
        runTest {
            val app = start()
            for (sequence in listOf(
                listOf("produce", "dairy", "bakery"),
                listOf("produce", "dairy", "bakery"),
                listOf("produce", "bakery", "dairy"),
            )) {
                ShoppingTrip
                    .pathToRecord(weekly.copy(name = "Weekly Shop"), null, sequence.map { AisleCategory.fromRaw(it)!! }, 5, now)
                    ?.let { app.routes.recordPath(it) }
            }

            val layout = app.routes.learnedLayout("weekly shop")!!
            assertEquals(listOf("produce", "dairy", "bakery"), layout.learnedOrder.take(3))
            assertEquals(AisleCategory.defaultAisleOrder.map { it.raw }.toSet(), layout.learnedOrder.toSet())
            assertEquals((2.0 / 3 + 1 + 1) / 3, layout.confidence, 0.000_1)
            assertEquals(3, layout.tripCount)
        }

    @Test
    fun `a trip without a store name is not kept`() =
        runTest {
            val app = start()
            app.routes.recordPath(ShoppingPath("   ", listOf("produce", "dairy"), 2, now))
            assertTrue(
                app.db
                    .aisleMemoryDao()
                    .paths("")
                    .isEmpty(),
            )
        }

    /** iOS Cycle1ShoppingReceiptTests (ShoppingTripTests) `finishArchivesEveryPermanentListAndRecordsThePrimaryRoute`. */
    @Test
    fun `finish archives every permanent list and records the primary route`() =
        runTest {
            val party = ClearList(id = id(5), name = "Party", listType = ListType.GROCERY, createdAt = T0, updatedAt = T0)
            val crisps = ListItem(id = id(14), name = "Crisps", isChecked = true, createdAt = T0)
            val app =
                start {
                    put(weekly, milk.copy(isChecked = true), eggs)
                    put(party, crisps)
                }

            app.finisher.finish(listOf(weekly, party), listOf(AisleCategory.DAIRY, AisleCategory.SNACKS), itemCount = 3)

            assertEquals(listOf("Eggs"), app.items(weekly).map { it.name })
            assertEquals(listOf("Crisps"), app.items(party).map { it.name })
            val archived = app.allLists().filter { it.isArchived }
            assertEquals(1, archived.size)
            assertEquals(listOf("Milk"), app.items(archived.single()).map { it.name })
            val paths = app.db.aisleMemoryDao().paths("weekly")
            assertEquals(listOf("weekly"), paths.map { it.storeName })
            assertEquals(listOf(AisleCategory.DAIRY.raw, AisleCategory.SNACKS.raw), paths.single().categorySequence)
        }

    @Test
    fun `finish records no route for one aisle or a list that isn't for groceries, and skips lists that have gone`() =
        runTest {
            val todo = weekly.copy(id = id(6), name = "Chores", listType = ListType.TODO, isPermanent = false)
            val gone = weekly.copy(id = id(7), name = "Gone")
            val app = start { put(weekly, milk.copy(isChecked = true)) }

            app.finisher.finish(listOf(weekly), listOf(AisleCategory.DAIRY), itemCount = 1)
            app.finisher.finish(listOf(todo), listOf(AisleCategory.DAIRY, AisleCategory.SNACKS), itemCount = 2)
            // The primary list went mid-shop: the next one is primary now.
            app.finisher.finish(listOf(gone, weekly), listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY), itemCount = 2)

            assertEquals(
                1,
                app.db
                    .aisleMemoryDao()
                    .paths("weekly")
                    .size,
            )
            assertTrue(
                app.db
                    .aisleMemoryDao()
                    .paths("chores")
                    .isEmpty(),
            )
            assertTrue(
                app.db
                    .aisleMemoryDao()
                    .paths("gone")
                    .isEmpty(),
            )
        }
}
