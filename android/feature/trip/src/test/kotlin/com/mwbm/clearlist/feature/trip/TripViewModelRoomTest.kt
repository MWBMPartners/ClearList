package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The trip's view model over the real Room store, repositories and sync engine (the engine against its scripted server), on the seeded
 * "Spring tour": what the screens ask of it, stored and read back. Time is [TripGallery.NOW] (London in winter is UTC).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TripViewModelRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val seed = TripGallery.seed
    private val london get() = seed.londonStop
    private val paris get() = seed.parisStop

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private class Trip(
        val vm: TripViewModel,
        val store: RoomListStore,
    ) {
        val state get() = vm.state.value

        fun plans(stop: UUID): List<ListItem> = state.items(stop)

        fun named(
            stop: UUID,
            name: String,
        ): ListItem = plans(stop).first { it.name == name }
    }

    private suspend fun TestScope.trip(
        settings: InMemoryAppSettings = InMemoryAppSettings(),
        body: suspend Trip.() -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val store = RoomListStore(db)
        for (list in seed.lists) store.insertList(list, seed.items.getValue(list.id))
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val backend = FakeBackend()
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        val now = TripGallery.NOW
        val repository = ListRepository(store, engine, auth, clock = { now })
        val trips = TripRepository(RoomSharedListStore(db), engine, auth, { now }, { TripGallery.LONDON })
        val weather =
            WeatherStore(
                backgroundScope,
                { HttpResponse(500, "") },
                { false },
                ServiceGate(InMemoryPreferenceStore(), WeatherStore.GATE_KEY) { Instant.EPOCH },
                null,
                { null },
            )
        val places =
            PlaceSearch(backgroundScope, {
                HttpResponse(500, "")
            }, { false }, ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { Instant.EPOCH })
        val travel =
            com.mwbm.clearlist.core.data.TravelEtaStore(
                backgroundScope,
                { HttpResponse(500, "") },
                { false },
                null,
                com.mwbm.clearlist.core.data
                    .TravelCache(null),
                com.mwbm.clearlist.core.data
                    .TravelQuota(null),
            )
        val vm =
            TripViewModel(
                seed.root.id,
                store,
                repository,
                trips,
                engine,
                weather,
                places,
                travel,
                settings,
                auth,
                Clock.fixed(now, ZoneOffset.UTC),
            )
        runCurrent()
        Trip(vm, store).body()
    }

    private fun TestScope.settle() = repeat(SETTLE_PASSES) { runCurrent() }

    @Test
    fun `the tree and its plans are read`() =
        runTest {
            trip {
                settle()
                assertEquals(
                    listOf("Spring tour", "London", "Paris"),
                    state.lists
                        .map {
                            it.name
                        }.sortedBy { listOf("Spring tour", "London", "Paris").indexOf(it) },
                )
                assertEquals(6, plans(london.id).size)
                assertEquals(1, plans(paris.id).size)
                assertEquals(7, state.planCount(state.root!!))
            }
        }

    @Test
    fun `dropping an idea onto a day schedules it there`() =
        runTest {
            trip {
                settle()
                val idea = named(london.id, "Borough Market")
                assertNull(idea.dayDate)
                // A payload for a plan of another stop, or not a plan, moves nothing.
                assertEquals(
                    false,
                    vm.drop(london.id, listOf(PlanDrag.payload(named(paris.id, "Eiffel Tower").id), "text"), TripGallery.day(1)),
                )
                assertEquals(true, vm.drop(london.id, listOf(PlanDrag.payload(idea.id)), TripGallery.day(1)))
                settle()
                assertEquals(TripGallery.day(1), named(london.id, "Borough Market").dayDate)
                // Back to Ideas.
                vm.moveToDay(london.id, idea.id, null)
                settle()
                assertNull(named(london.id, "Borough Market").dayDate)
            }
        }

    @Test
    fun `shrinking the dates moves plans to ideas and undo restores them`() =
        runTest {
            trip {
                settle()
                vm.saveStop(london.id, StopForm("London", TripSeed.london, null, null))
                settle()
                assertEquals("Moved 4 plans to Ideas", state.undo?.message)
                assertTrue(plans(london.id).all { it.dayDate == null })
                assertTrue(state.days(state.list(london.id)!!).isEmpty())
                vm.undoShrink()
                settle()
                assertNull(state.undo)
                assertEquals(4, plans(london.id).count { it.dayDate != null })
                assertEquals(london.eventDate, state.list(london.id)!!.eventDate)
            }
        }

    @Test
    fun `the add bar parses a timed plan into the day`() =
        runTest {
            trip {
                settle()
                assertEquals(true, vm.addPlan(london.id, "10:30-12:00 Tower of London @ Tower Hill", TripGallery.day(1)))
                settle()
                val added = named(london.id, "Tower of London")
                assertEquals(TripGallery.day(1), added.dayDate)
                assertEquals(90, added.durationMinutes)
                assertEquals("📍 Tower Hill", added.notes)
                // Blank text, and a dragged plan's payload, add nothing.
                assertEquals(false, vm.addPlan(london.id, "  ", TripGallery.day(1)))
                assertEquals(false, vm.addPlan(london.id, PlanDrag.payload(added.id), TripGallery.day(1)))
            }
        }

    @Test
    fun `moving a plan to another stop copies it and deletes the original`() =
        runTest {
            trip {
                settle()
                val show = named(london.id, "West End show")
                vm.moveToStop(london.id, show.id, paris.id)
                settle()
                assertTrue(plans(london.id).none { it.name == "West End show" })
                val moved = named(paris.id, "West End show")
                assertNotNull(moved)
                // London's second day is Paris's day before its first, so the plan lands in Ideas there.
                assertNull(moved.dayDate)
            }
        }

    @Test
    fun `adding a stop and moving it out of the trip`() =
        runTest {
            trip {
                settle()
                vm.addStop(state.root!!.id, StopForm("Rome", null, TripGallery.day(5), TripGallery.day(6)))
                settle()
                val rome = state.lists.first { it.name == "Rome" }
                assertEquals(state.root!!.id, rome.parentListId)
                assertEquals(3, state.children(state.root!!.id).size)
                vm.moveOut(rome.id)
                settle()
                assertNull(state.lists.firstOrNull { it.name == "Rome" })
            }
        }

    private companion object {
        const val SETTLE_PASSES = 6
    }
}
