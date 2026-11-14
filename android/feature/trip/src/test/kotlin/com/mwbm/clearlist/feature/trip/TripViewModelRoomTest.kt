package com.mwbm.clearlist.feature.trip

import android.content.Context
import android.net.Uri
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.DeviceZone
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
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripZoneText
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.analytics.ExportedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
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

    /** The export folder, in memory: what was written, by name. */
    private class FakeExportFiles(
        var failing: Boolean = false,
    ) : ExportFiles {
        val written = LinkedHashMap<String, ByteArray>()

        override suspend fun write(
            name: String,
            bytes: ByteArray,
            mimeType: String,
        ): ExportedFile {
            if (failing) throw IOException("the folder can't be made")
            written[name] = bytes
            return ExportedFile(Uri.parse("content://test.exports/exports/$name"), mimeType, name)
        }
    }

    private class Trip(
        val vm: TripViewModel,
        val store: RoomListStore,
        val files: FakeExportFiles,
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
        deviceZone: DeviceZone = DeviceZone { TripGallery.LONDON },
        zoneChanges: DeviceZoneChanges = DeviceZoneChanges { emptyFlow() },
        files: FakeExportFiles = FakeExportFiles(),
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
                deviceZone,
                zoneChanges,
                files,
            )
        runCurrent()
        Trip(vm, store, files).body()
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

    /**
     * The details save that Import Booking's trip dates share (`TripDetails.save`, M9b T11): a new name and a place in another zone
     * keep the days and every plan's wall-clock time, so a 10:00 plan is 10:00 in Tokyo; nothing moves to Ideas, so no Undo.
     */
    @Test
    fun `a new name and a place in another zone keep the days and the plans' wall-clock times`() =
        runTest {
            trip {
                settle()
                val days = state.days(state.list(london.id)!!)
                val timed = plans(london.id).filter { it.startAt != null }
                assertTrue(timed.isNotEmpty())
                val clock = timed.associate { it.id to TripTime.minuteOfDay(it.startAt!!, TripGallery.LONDON) }
                val tokyo = Place("Tokyo", "Japan", 35.6762, 139.6503, null, "Asia/Tokyo")
                vm.saveStop(london.id, StopForm("Tokyo", tokyo, days.first(), days.last()))
                settle()
                val stop = state.list(london.id)!!
                assertEquals("Tokyo", stop.name)
                assertEquals("Asia/Tokyo", state.zone(stop).id)
                assertEquals(days, state.days(stop))
                for (plan in plans(london.id).filter { it.id in clock }) {
                    assertEquals(plan.name, clock[plan.id], TripTime.minuteOfDay(plan.startAt!!, ZoneId.of("Asia/Tokyo")))
                }
                assertNull(state.undo)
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

    // The phone's zone (M9b §3.3)

    /** The UTC bug: the injected clock is `Clock.systemUTC()`'s kind, so its zone is UTC; the screens read the phone's. */
    @Test
    fun `the device zone is the system's, not the clock's`() =
        runTest {
            trip(deviceZone = DeviceZone { TripGallery.LONDON }) {
                settle()
                assertEquals(TripGallery.LONDON, state.deviceZone)
                // A trip with no place reads in the phone's zone: its days are London's dates, not UTC's.
                assertEquals(TripGallery.LONDON, state.zone(state.root!!))
                assertEquals(TripGallery.TODAY, TripTime.localDate(state.now, state.deviceZone))
            }
            // 05:21 UTC on the 12th is still the evening of the 11th in Los Angeles: the clock's zone (UTC) would say the 12th.
            trip(deviceZone = DeviceZone { ZoneId.of("America/Los_Angeles") }) {
                settle()
                assertEquals("America/Los_Angeles", state.deviceZone.id)
                assertEquals("America/Los_Angeles", state.zone(state.root!!).id)
                assertEquals("2026-11-11", TripTime.localDate(state.now, state.deviceZone))
            }
        }

    @Test
    fun `a time-zone change re-reads the hint`() =
        runTest {
            var phone: ZoneId = TripGallery.LONDON
            val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            trip(deviceZone = DeviceZone { phone }, zoneChanges = DeviceZoneChanges { changes }) {
                settle()
                assertEquals(TripGallery.LONDON, state.deviceZone)
                // Paris, a day before its first, reads at noon of that day: one hour ahead of London, then six hours behind New York.
                val before = TripZoneText.note(state.zone(paris), state.deviceZone, state.days(paris), state.now)
                assertEquals("Paris time (GMT+1) · 1 h ahead of you", before)
                phone = ZoneId.of("America/New_York")
                assertEquals("nothing changes until the system says so", TripGallery.LONDON, state.deviceZone)
                changes.tryEmit(Unit)
                settle()
                assertEquals("America/New_York", state.deviceZone.id)
                assertEquals(
                    "Paris time (GMT+1) · 6 h ahead of you",
                    TripZoneText.note(state.zone(paris), state.deviceZone, state.days(paris), state.now),
                )
            }
        }

    // Calendar export (M9b §2)

    @Test
    fun `exporting the trip writes its calendar file in the cache`() =
        runTest {
            trip {
                settle()
                val outcome = vm.exportCalendar(TripCalendar.Scope.Trip) as TripCalendarShare.Outcome.File
                assertEquals("Spring tour.ics", outcome.file.name)
                val text = String(files.written.getValue("Spring tour.ics"), Charsets.UTF_8)
                assertTrue(text.startsWith("BEGIN:VCALENDAR\r\n"))
                assertTrue(text.contains("SUMMARY:British Museum"))
                assertTrue("the stops come first", text.indexOf("SUMMARY:London") < text.indexOf("SUMMARY:British Museum"))
                assertFalse("an Idea is not exported", text.contains("SUMMARY:Thames walk"))
            }
        }

    @Test
    fun `exporting a day writes only that stop's plans on it`() =
        runTest {
            trip {
                settle()
                val outcome = vm.exportCalendar(TripCalendar.Scope.Day(london.id, TripGallery.day(1))) as TripCalendarShare.Outcome.File
                assertEquals("Spring tour - Day 2.ics", outcome.file.name)
                val text = String(files.written.getValue("Spring tour - Day 2.ics"), Charsets.UTF_8)
                assertTrue(text.contains("SUMMARY:West End show"))
                assertFalse(text.contains("SUMMARY:British Museum"))
                assertFalse("no stop banner in a day file", text.contains("SUMMARY:London"))
            }
        }

    @Test
    fun `exporting nothing writes no file`() =
        runTest {
            trip {
                settle()
                // The Paris stop's second day has no plans.
                assertEquals(
                    TripCalendarShare.Outcome.Nothing,
                    vm.exportCalendar(TripCalendar.Scope.Day(paris.id, TripGallery.day(4))),
                )
                assertTrue(files.written.isEmpty())
            }
        }

    @Test
    fun `a failed write is a failure`() =
        runTest {
            trip(files = FakeExportFiles(failing = true)) {
                settle()
                assertEquals(TripCalendarShare.Outcome.Failed, vm.exportCalendar(TripCalendar.Scope.Trip))
            }
        }

    private companion object {
        const val SETTLE_PASSES = 6
    }
}
