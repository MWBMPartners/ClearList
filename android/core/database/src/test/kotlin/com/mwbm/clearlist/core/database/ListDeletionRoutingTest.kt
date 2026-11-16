package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where a list's deletion goes ([com.mwbm.clearlist.core.data.RepositoryListDeletion], iOS `ListDeletion.delete`,
 * ViewsHomeView.swift:1529-1536), over Room: a trip's root takes its stops and their plans with it
 * ([TripRepository.deleteTrip]); a stop, or a plain list, goes alone ([ListRepository.deleteList]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDeletionRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()

    private val trip = ClearList(id = id(1), name = "Italy", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0)
    private val rome =
        ClearList(
            id = id(2),
            name = "Rome",
            layout = TripLayout.ITINERARY,
            parentListId = trip.id,
            rootListId = trip.id,
            sortOrderInParent = 0,
            createdAt = T0,
            updatedAt = T0,
        )
    private val florence = rome.copy(id = id(3), name = "Florence", sortOrderInParent = 1)
    private val spain = ClearList(id = id(4), name = "Spain", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0)
    private val madrid = rome.copy(id = id(5), name = "Madrid", parentListId = spain.id, rootListId = spain.id)
    private val groceries = ClearList(id = id(6), name = "Groceries", createdAt = T0, updatedAt = T0)
    private val museum = ListItem(id = id(10), name = "Museum", sortOrder = 0, createdAt = T0)
    private val lunch = ListItem(id = id(11), name = "Lunch", sortOrder = 0, createdAt = T0)
    private val tickets = ListItem(id = id(12), name = "Tickets", sortOrder = 0, createdAt = T0)
    private val milk = ListItem(id = id(13), name = "Milk", sortOrder = 0, createdAt = T0)

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private class App(
        val store: RoomListStore,
        val deleter: com.mwbm.clearlist.core.data.ListDeleter,
        val everyList: List<ClearList>,
    ) {
        suspend fun ids() =
            everyList
                .filter { store.list(it.key) != null }
                .map { it.name }
                .sorted()

        suspend fun itemNames(list: ClearList) = store.items(list.key).map { it.name }
    }

    private suspend fun TestScope.start(withTrips: Boolean = true): App {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        val everyList = listOf(trip, rome, florence, spain, madrid, groceries)
        store.insertList(trip, emptyList())
        store.insertList(rome, listOf(museum))
        store.insertList(florence, listOf(lunch))
        store.insertList(spain, emptyList())
        store.insertList(madrid, listOf(tickets))
        store.insertList(groceries, listOf(milk))
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, FakeBackend(), RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        val repository = ListRepository(store, engine, auth)
        val trips = if (withTrips) TripRepository(RoomSharedListStore(db), engine, auth) else null
        val deleter = ListDeleterFactory(repository, backgroundScope, trips).create(backgroundScope) { everyList }
        runCurrent()
        return App(store, deleter, everyList)
    }

    private suspend fun TestScope.deleteNow(
        app: App,
        list: ClearList,
    ) {
        app.deleter.delete(list)
        app.deleter.commit()
        runCurrent()
    }

    @Test
    fun `a trip's delete removes its tree, a stop's only the stop`() =
        runTest {
            val app = start()

            deleteNow(app, madrid)
            assertEquals(listOf("Florence", "Groceries", "Italy", "Rome", "Spain"), app.ids())
            assertNull(app.store.list(madrid.key))

            deleteNow(app, trip)
            assertEquals(listOf("Groceries", "Spain"), app.ids())
            // Its plans went with it; another trip and a plain list keep theirs.
            assertNull(app.store.list(rome.key))
            assertEquals(listOf("Milk"), app.itemNames(groceries))
        }

    @Test
    fun `a plain list is deleted alone, and a trip's other trips are left`() =
        runTest {
            val app = start()

            deleteNow(app, groceries)
            assertEquals(listOf("Florence", "Italy", "Madrid", "Rome", "Spain"), app.ids())
            assertEquals(listOf("Museum"), app.itemNames(rome))
            assertEquals(listOf("Tickets"), app.itemNames(madrid))
        }

    @Test
    fun `a trip's root deleted without the trip repository goes alone, and a stop of it stays`() =
        runTest {
            val app = start(withTrips = false)

            deleteNow(app, trip)
            assertNull(app.store.list(trip.key))
            // The routing is what takes the stops: without it the stops are left behind.
            assertNotNull(app.store.list(rome.key))
            assertNotNull(app.store.list(florence.key))
        }
}
