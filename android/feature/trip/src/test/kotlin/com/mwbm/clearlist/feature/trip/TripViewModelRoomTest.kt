package com.mwbm.clearlist.feature.trip

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BillBannerStore
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomBillStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.DayOptimise
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripZoneText
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.TripAiConflict
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.analytics.ExportedFile
import com.mwbm.clearlist.feature.listdetail.BillPick
import com.mwbm.clearlist.feature.listdetail.ListBillsSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        val bills: FakeTripBills,
        val votes: FakeTripVotes,
        val personal: RoomBillStore,
        val backend: FakeBackend,
        val ai: FakeTripAi,
    ) {
        val state get() = vm.state.value

        fun plans(stop: UUID): List<ListItem> = state.items(stop)

        fun named(
            stop: UUID,
            name: String,
        ): ListItem = plans(stop).first { it.name == name }
    }

    /** The seeded trip on Room; [shared] makes it a shared trip this account has that role on. */
    private suspend fun TestScope.trip(
        settings: InMemoryAppSettings = InMemoryAppSettings(),
        deviceZone: DeviceZone = DeviceZone { TripGallery.LONDON },
        zoneChanges: DeviceZoneChanges = DeviceZoneChanges { emptyFlow() },
        files: FakeExportFiles = FakeExportFiles(),
        shared: ShareRole? = null,
        seeded: TripSeed.Seeded = seed,
        places: (suspend (JsonObject) -> HttpResponse)? = null,
        body: suspend Trip.() -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        for (list in seeded.lists) store.insertList(sharing(list, shared), seeded.items.getValue(list.id))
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
        // Signed in to place search only when a test scripts the `places` function's answers.
        val placeSearch =
            PlaceSearch(
                backgroundScope,
                places ?: {
                    HttpResponse(500, "")
                },
                { places != null },
                ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { Instant.EPOCH },
            )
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
        val personal = RoomBillStore(db) { now }
        val bills = FakeTripBills(personal, settings, account)
        val votes = FakeTripVotes()
        val ai = FakeTripAi()
        val vm =
            TripViewModel(
                seed.root.id,
                store,
                repository,
                trips,
                engine,
                weather,
                placeSearch,
                travel,
                settings,
                auth,
                Clock.fixed(now, ZoneOffset.UTC),
                deviceZone,
                zoneChanges,
                files,
                bills,
                votes,
                ai,
            )
        runCurrent()
        Trip(vm, store, files, bills, votes, personal, backend, ai).body()
    }

    private fun sharing(
        list: ClearList,
        role: ShareRole?,
    ): ClearList =
        if (role == null) {
            list
        } else {
            list.copy(
                isSharedRemotely = true,
                sharedAccountScope = account,
                shareRole = role,
                shareOwnerId = if (role == ShareRole.OWNER) account else OWNER,
            )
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

    /** The Optimise day of the travel seed: a timed hotel breakfast, then Tate Modern, the Natural History Museum and St Paul's untimed. */
    private fun Trip.optimiseDay(): List<String> = TripPlanEdits.plans(plans(london.id), TripGallery.day(2)).map { it.name }

    @Test
    fun `optimise applies and undoes the order`() =
        runTest {
            trip(seeded = TripGallery.travelSeed) {
                settle()
                val day = TripGallery.day(2)
                val original = listOf("Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral")
                assertEquals(original, optimiseDay())
                assertNull(state.optimise)

                // Signed out: the sheet loads, then holds a solved order made of estimates; nothing is written yet.
                vm.optimise(london.id, day)
                settle()
                val run = checkNotNull(state.optimise?.run)
                assertTrue("Saves ${run.result.saved} s", DayOptimise.isWorthApplying(run.result))
                assertTrue(run.allEstimated && run.calls == 0)
                assertEquals(original, optimiseDay())

                vm.applyOptimised()
                settle()
                assertNull("The sheet closes", state.optimise)
                val applied = optimiseDay()
                assertEquals(run.result.order, TripPlanEdits.plans(plans(london.id), day).map { it.id.toString() })
                assertNotEquals(original, applied)
                assertEquals("The timed plan holds its place", "Hotel breakfast", applied.first())
                assertEquals(original.toSet(), applied.toSet())
                val undo = checkNotNull(state.optimiseUndo)
                assertEquals(run.result.saved, undo.saved)
                assertEquals("Times are not touched", original.map(::seed0), original.map { named(london.id, it).startAt })

                vm.undoOptimise()
                settle()
                assertNull(state.optimiseUndo)
                assertEquals(original, optimiseDay())
                assertEquals(
                    "Every sort order is back",
                    TripGallery.travelSeed.items
                        .getValue(london.id)
                        .filter { it.dayDate == day }
                        .associate { it.id to it.sortOrder },
                    plans(london.id).filter { it.dayDate == day }.associate { it.id to it.sortOrder },
                )
            }
        }

    private fun seed0(name: String) =
        TripGallery.travelSeed.items
            .getValue(london.id)
            .first { it.name == name }
            .startAt

    @Test
    fun `optimise refuses when the day changed`() =
        runTest {
            trip(seeded = TripGallery.travelSeed) {
                settle()
                val day = TripGallery.day(2)
                val original = optimiseDay()
                val sortOrders = plans(london.id).associate { it.id to it.sortOrder }
                vm.optimise(london.id, day)
                settle()
                assertNotNull(state.optimise?.run)

                // A movable plan is done while the sheet is open: it is fixed now.
                vm.toggleCheck(london.id, named(london.id, "Tate Modern").id)
                settle()
                vm.applyOptimised()
                settle()
                assertEquals("The Day Changed shows", true, state.optimise?.changed)
                assertNull(state.optimiseUndo)
                assertEquals(original, optimiseDay())
                assertEquals("Nothing was written", sortOrders, plans(london.id).associate { it.id to it.sortOrder })

                vm.closeOptimise()
                settle()
                assertNull(state.optimise)
            }
        }

    @Test
    fun `the optimise undo toast goes after five seconds`() =
        runTest {
            trip(seeded = TripGallery.travelSeed) {
                settle()
                vm.optimise(london.id, TripGallery.day(2))
                settle()
                vm.applyOptimised()
                settle()
                assertNotNull(state.optimiseUndo)
                advanceTimeBy(4_900)
                runCurrent()
                assertNotNull("Still there before the five seconds", state.optimiseUndo)
                advanceTimeBy(200)
                runCurrent()
                assertNull(state.optimiseUndo)
                vm.undoOptimise() // too late: nothing to undo
                settle()
                assertNotEquals(listOf("Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral"), optimiseDay())
            }
        }

    @Test
    fun `closing the optimise sheet stops the run and a viewer cannot open it`() =
        runTest {
            trip(seeded = TripGallery.travelSeed) {
                settle()
                vm.optimise(london.id, TripGallery.day(2))
                vm.closeOptimise()
                settle()
                assertNull("The run that was out does not bring the sheet back", state.optimise)
                assertNull(state.optimiseUndo)
            }
            trip(shared = ShareRole.VIEWER, seeded = TripGallery.travelSeed) {
                settle()
                vm.optimise(london.id, TripGallery.day(2))
                settle()
                assertNull("A viewer can't change the order", state.optimise)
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

    // Bills and alerts on the trip's nodes (seams review S1-S3)

    /** A personal bill on [listId], this device's (Room). */
    private suspend fun Trip.personalBill(listId: UUID): BillSnapshot =
        personal.create(
            BillDraft(currency = "GBP", lines = listOf(BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200))),
            listId,
            listOf(BillPerson.Me, BillPerson.Guest("Sam")),
            BillPerson.Me,
            BillMode.ONE_PAID,
        )

    /** A shared bill on [listId] the user is on and has picked nothing of (the server's, as SharedBills holds it). */
    private fun sharedBill(
        listId: UUID,
        merchant: String?,
    ) = BillSnapshot(
        id = UUID.randomUUID(),
        listId = listId,
        createdBy = OWNER,
        merchant = merchant,
        createdAt = TripGallery.NOW,
        lines = listOf(BillSnapshot.Line(UUID.randomUUID(), "Dinner", 1, totalMinor = 4200, position = 0)),
        participants = listOf(BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Member(account), position = 0)),
    )

    /**
     * Seams review S1 (iOS `TripBills`): each node's "Bills (n)" counts its own bills and every stop's below it (the trip's
     * root, the whole trip's), and the Bills list groups them by list in the tree's order; Scan Bill puts one on the node. A
     * personal trip's are this device's and have no pick banner; an archived trip offers no Scan Bill.
     */
    @Test
    fun `each node's bills cover it and every stop below it`() =
        runTest {
            trip {
                settle()
                val root = state.root!!
                personalBill(london.id)
                personalBill(london.id)
                personalBill(paris.id)
                personalBill(root.id)
                settle()
                val bills = vm.bills.value
                assertEquals(listOf(4, 2, 1), listOf(root, london, paris).map { bills.of(it.id).count })
                assertTrue(listOf(root, london, paris).all { bills.of(it.id).offersScan && bills.of(it.id).pick == null })
                val sections = TripBills.sections(TripBills.scope(root, state.lists), bills::bills)
                assertEquals(listOf(TripSeed.TRIP_NAME, TripSeed.LONDON_NAME, TripSeed.PARIS_NAME), sections.map { it.list.name })
                assertEquals(listOf(1, 2, 1), sections.map { it.bills.size })
                assertEquals(listOf(paris.id), TripBills.scope(state.list(paris.id)!!, state.lists).map { it.id })

                vm.shown(readOnly = true)
                settle()
                assertTrue(
                    listOf(root, london, paris).none {
                        vm.bills.value
                            .of(it.id)
                            .offersScan
                    },
                )
                assertEquals(
                    4,
                    vm.bills.value
                        .of(root.id)
                        .count,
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

    /**
     * Seams review S1: a shared trip's bills are the server's. Scan Bill shows once the user may start one there, the pick
     * banner covers the node's scope (the root's, the whole trip's) until dismissed, and a node's screen pulls its scope's
     * bills in one go.
     */
    @Test
    fun `a shared trip's bills are the server's, with Scan Bill and the pick banner`() =
        runTest {
            trip(shared = ShareRole.EDITOR) {
                settle()
                val root = state.root!!
                val dinner = sharedBill(paris.id, "Le Train Bleu")
                bills.shared.value = mapOf(paris.id to listOf(dinner))
                bills.creatable.value = setOf(root.id, london.id, paris.id)
                settle()
                val now = vm.bills.value
                assertEquals(listOf(1, 0, 1), listOf(root, london, paris).map { now.of(it.id).count })
                val pick = BillPick(dinner.id, "Le Train Bleu")
                assertEquals(listOf(pick, null, pick), listOf(root, london, paris).map { now.of(it.id).pick })
                assertTrue(listOf(root, london, paris).all { now.of(it.id).offersScan })

                vm.dismissBillPick(dinner.id)
                settle()
                assertTrue(
                    listOf(root, london, paris).all {
                        vm.bills.value
                            .of(it.id)
                            .pick == null
                    },
                )
                // Before the server has bills, no Scan Bill.
                bills.creatable.value = emptySet()
                settle()
                assertTrue(
                    listOf(root, london, paris).none {
                        vm.bills.value
                            .of(it.id)
                            .offersScan
                    },
                )

                vm.billsShown(london.id)
                vm.billsShown(root.id)
                settle()
                assertEquals(listOf(listOf(london.id), listOf(root.id, london.id, paris.id)), bills.opened)
            }
        }

    /**
     * Seams review S1: a bill alert (`clearlist.openBillID`) for a bill on any list of the trip opens there once the bill has
     * loaded, and only once ([TripBills.alertRoute]: open on its own node, else push it first). Another list's bill is left for
     * that list's screen; one that never arrives is forgotten after 20 seconds.
     */
    @Test
    fun `a bill alert opens on the stop it's on`() =
        runTest {
            val settings = InMemoryAppSettings()
            trip(settings, shared = ShareRole.EDITOR) {
                settle()
                val opened = mutableListOf<RequestedBill>()
                backgroundScope.launch { vm.requestedBill.collect { opened += it } }
                val dinner = sharedBill(paris.id, "Le Train Bleu")
                settings.set(AppSetting.OPEN_BILL_ID, dinner.id.toString())
                settle()
                assertTrue("Not before it has loaded", opened.isEmpty())
                bills.shared.value = mapOf(paris.id to listOf(dinner))
                advanceTimeBy(600)
                settle()
                assertEquals(listOf(RequestedBill(paris.id, dinner.id)), opened)
                assertEquals("", settings[AppSetting.OPEN_BILL_ID])
                assertEquals(TripBills.AlertRoute.Push(paris.id), TripBills.alertRoute(dinner.listId, state.root!!, state.lists))
                assertEquals(TripBills.AlertRoute.Open, TripBills.alertRoute(dinner.listId, state.list(paris.id)!!, state.lists))

                val elsewhere = sharedBill(UUID.randomUUID(), null)
                bills.shared.value = bills.shared.value + (elsewhere.listId!! to listOf(elsewhere))
                settings.set(AppSetting.OPEN_BILL_ID, elsewhere.id.toString())
                advanceTimeBy(600)
                settle()
                assertEquals(1, opened.size)
                assertEquals("Left for its own list's screen", elsewhere.id.toString(), settings[AppSetting.OPEN_BILL_ID])
                assertEquals(TripBills.AlertRoute.Ignore, TripBills.alertRoute(elsewhere.listId, state.root!!, state.lists))

                settings.set(AppSetting.OPEN_BILL_ID, UUID.randomUUID().toString())
                advanceTimeBy(21_000)
                settle()
                assertEquals("", settings[AppSetting.OPEN_BILL_ID])
                assertEquals(1, opened.size)
            }
        }

    /**
     * M9a §2.8: a link or a "Leave in 10 min" tap stores `clearlist.openTripDay` before the list opens. When its stop is in this trip the
     * screen is offered the day once and the key is cleared when it takes it; a key that isn't valid is cleared at once; and one naming
     * another trip's stop is left for that trip (iOS `TripDayLinkOpener.resolve`).
     */
    @Test
    fun `a day link naming one of this trips stops is offered once and then cleared`() =
        runTest {
            val settings = InMemoryAppSettings()
            trip(settings) {
                settle()
                assertNull(vm.openTripDay.value)
                val day = TripGallery.day(1)
                settings.set(AppSetting.OPEN_TRIP_DAY, "${london.id.toString().lowercase()}|$day")
                settle()
                assertEquals(london.id to day, vm.openTripDay.value)
                assertEquals("Not cleared until the screen takes it", "${london.id}|$day", settings[AppSetting.OPEN_TRIP_DAY])
                // The root is a node of the trip too.
                vm.consumeOpenTripDay()
                settle()
                assertNull(vm.openTripDay.value)
                assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])
                settings.set(AppSetting.OPEN_TRIP_DAY, "${paris.id}|${TripGallery.day(3)}")
                settle()
                assertEquals(paris.id to TripGallery.day(3), vm.openTripDay.value)
            }
        }

    @Test
    fun `a day key naming another trips stop is kept and only an invalid key is cleared`() =
        runTest {
            val settings = InMemoryAppSettings()
            trip(settings) {
                settle()
                val elsewhere = "${UUID.randomUUID()}|${TripGallery.day(0)}"
                settings.set(AppSetting.OPEN_TRIP_DAY, elsewhere)
                settle()
                assertNull(vm.openTripDay.value)
                assertEquals("Left for that trip", elsewhere, settings[AppSetting.OPEN_TRIP_DAY])
                settings.set(AppSetting.OPEN_TRIP_DAY, "garbage")
                settle()
                assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])
                settings.set(AppSetting.OPEN_TRIP_DAY, "${london.id}|2026-13-45")
                settle()
                assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])
                assertNull(vm.openTripDay.value)
            }
        }

    @Test
    fun `the open day resolution follows the iOS rules`() {
        val mine = UUID.randomUUID()
        val other = UUID.randomUUID()
        val key = "${mine.toString().lowercase()}|2026-06-02"
        assertEquals(TripDayLinkOpener.Resolution.Open(mine, "2026-06-02"), TripDayLinkOpener.resolve(key, setOf(mine)))
        assertEquals(TripDayLinkOpener.Resolution.Keep, TripDayLinkOpener.resolve(key, setOf(other)))
        assertEquals(TripDayLinkOpener.Resolution.Keep, TripDayLinkOpener.resolve(key, emptySet()))
        assertEquals(TripDayLinkOpener.Resolution.Keep, TripDayLinkOpener.resolve("", setOf(mine)))
        assertEquals(TripDayLinkOpener.Resolution.Clear, TripDayLinkOpener.resolve("garbage", setOf(mine)))
        assertEquals(TripDayLinkOpener.Resolution.Clear, TripDayLinkOpener.resolve("$mine|2026-13-45", setOf(mine)))
        // An upper-case id, as a link may spell it, still names the stop.
        assertEquals(
            TripDayLinkOpener.Resolution.Open(mine, "2026-06-02"),
            TripDayLinkOpener.resolve("${mine.toString().uppercase()}|2026-06-02", setOf(mine)),
        )
    }

    /**
     * Seams review S2: any member, a viewer too, mutes a trip's alerts from its screens, always on the tree's root (the server
     * reads a trip's mutes there only), and the root's members say so; a failure says so too. A viewer is offered no Scan Bill.
     */
    @Test
    fun `mute alerts goes through the trip's root`() =
        runTest {
            trip(shared = ShareRole.VIEWER) {
                settle()
                val root = state.root!!
                assertFalse(vm.alertsMuted.value)
                backend.members = listOf(ListShareMember("row-1", root.id.toString(), account, "viewer", alertsMuted = true))
                vm.setAlertsMuted(true)
                settle()
                assertEquals(listOf(root.id to true), backend.mutes)
                assertTrue(vm.alertsMuted.value)
                assertEquals(TripMuteResult.MUTED, vm.muteResult.value)
                vm.dismissMuteResult()
                assertNull(vm.muteResult.value)

                backend.offline = true
                vm.setAlertsMuted(false)
                settle()
                assertEquals(TripMuteResult.FAILED, vm.muteResult.value)
                assertTrue(vm.alertsMuted.value)

                bills.creatable.value = setOf(root.id, london.id, paris.id)
                settle()
                assertTrue(
                    listOf(root, london, paris).none {
                        vm.bills.value
                            .of(it.id)
                            .offersScan
                    },
                )
            }
        }

    /**
     * The ideas board (M9c §A6): a shared trip's stops read the store's tallies, and the order follows them (the cards sort by
     * `TripPlanEdits.ideas` over [TripVotes]); a personal list has no entry, and a store that says no shows nothing.
     */
    @Test
    fun `a shared stop reads its votes and the ideas follow them`() =
        runTest {
            trip(shared = ShareRole.EDITOR) {
                val thames = named(london.id, "Thames walk")
                votes.held.value = mapOf(london.id to mapOf(thames.id to VoteTally(2, false)))
                settle()
                // The store doesn't show votes yet (the server hasn't said it has them): nothing is shown, sort order.
                assertTrue(state.votes.shown.isEmpty())
                assertFalse(state.showsVotes(london))
                votes.shows.value = setOf(london.id)
                settle()
                assertTrue(state.showsVotes(london))
                assertEquals(VoteTally(2, false), state.votes.tally(london.id, thames.id))
                val ideas = { tallies: Map<UUID, VoteTally>? ->
                    TripPlanEdits.ideas(state.items(london.id), state.days(london), tallies).map { it.name }
                }
                assertEquals(listOf("Thames walk", "Borough Market"), ideas(state.votes.tallies(london.id)))
                assertEquals(listOf("Borough Market", "Thames walk"), ideas(null))
                // The other stop isn't shown unless the store says so.
                assertFalse(state.showsVotes(paris))
                votes.shows.value = emptySet()
                settle()
                assertFalse(state.showsVotes(london))
            }
        }

    /** The vote button's tap goes to the store as the opposite of what it showed, and a second tap takes it back. */
    @Test
    fun `a vote toggles through the store`() =
        runTest {
            trip(shared = ShareRole.EDITOR) {
                val thames = named(london.id, "Thames walk")
                votes.shows.value = setOf(london.id)
                settle()
                vm.setVote(london.id, thames.id, true)
                settle()
                assertEquals(VoteTally(1, true), state.votes.tally(london.id, thames.id))
                vm.setVote(london.id, thames.id, false)
                settle()
                assertEquals(VoteTally(0, false), state.votes.tally(london.id, thames.id))
                assertEquals(listOf(Triple(true, thames.id, london.id), Triple(false, thames.id, london.id)), votes.sent)
            }
        }

    /**
     * AI suggestions (AI trips A2; iOS `TripAIScreen.state`): nothing shows until the probe says the server has the feature AND the state is
     * available (or already holds drafts), and the stop's drafts are the state's visible ones.
     */
    @Test
    fun `AI suggestions show only when the server has the feature and the switch is on`() =
        runTest {
            trip {
                val drafts = TripAiGallery.londonDrafts(london.id)
                ai.availability.value = null
                ai.held.value = mapOf(state.rootId to TripAiGallery.state(state.rootId, drafts))
                settle()
                assertNull("the probe hasn't answered", state.ai.state)
                assertTrue(state.ai.drafts(london.id).isEmpty())
                ai.availability.value = false
                settle()
                assertNull("a server without the feature", state.ai.state)
                ai.availability.value = true
                settle()
                assertEquals(listOf("Walk in Hyde Park", "Greenwich Market", "Sky Garden"), state.ai.drafts(london.id).map { it.name })
                assertTrue("none of them belong to Paris", state.ai.drafts(paris.id).isEmpty())
                // The switch off for this caller, with nothing to show: nothing; with drafts already there: they stay.
                ai.held.value = mapOf(state.rootId to TripAiGallery.state(state.rootId, emptyList(), available = false))
                settle()
                assertNull(state.ai.state)
                ai.held.value = mapOf(state.rootId to TripAiGallery.state(state.rootId, drafts, available = false))
                settle()
                assertEquals(3, state.ai.drafts(london.id).size)
                ai.busy.value = setOf(state.rootId)
                settle()
                assertTrue(state.ai.busy)
            }
        }

    /** What a decision came to is what the card reads: done, `checks_required` to ask, a refusal to tell, or nothing. */
    @Test
    fun `a decision goes to the store and comes back as what the card reads`() =
        runTest {
            trip {
                val drafts = TripAiGallery.londonDrafts(london.id)
                ai.held.value = mapOf(state.rootId to TripAiGallery.state(state.rootId, drafts))
                settle()
                val accept = TripAiAction.Accept(listOf(TripAiItem(drafts[0].id, 1)), false)
                var result: TripAiResult? = null
                val ask = { action: TripAiAction ->
                    backgroundScope.launch { result = vm.aiPerform(action) }
                    settle()
                    result
                }
                assertEquals(TripAiResult.Done, ask(accept))
                assertEquals(listOf<TripAiAction>(accept), ai.performed)
                assertEquals(
                    "accepted",
                    ai.held.value
                        .getValue(state.rootId)
                        .suggestions
                        .first { it.id == drafts[0].id }
                        .status,
                )
                // The server wants the unchecked travel acknowledged: the same request comes back to be sent again.
                ai.failWith = TripAiError.ChecksRequired(listOf(drafts[1].id))
                val second = TripAiAction.Accept(listOf(TripAiItem(drafts[1].id, 1)), false)
                assertEquals(TripAiResult.ChecksRequired(second), ask(second))
                assertEquals(second.acknowledgingChecks, TripAiAction.Accept(listOf(TripAiItem(drafts[1].id, 1)), true))
                // A conflict is a refusal to tell; the store has read the state again.
                ai.failWith = TripAiError.Conflict(listOf(TripAiConflict(drafts[1].id, "overlap")))
                assertEquals(TripAiResult.Failed(ai.failWith!!), ask(second))
                // A re-sent accept that already happened answers as success: the server returns the same ids.
                ai.failWith = null
                assertEquals(TripAiResult.Done, ask(second))
                assertEquals(TripAiResult.Done, ask(second))
            }
        }

    /** A local trip's snapshot goes with an accept or an edit, and with nothing else. */
    @Test
    fun `a local trip sends its snapshot with an accept`() =
        runTest {
            trip {
                val drafts = TripAiGallery.londonDrafts(london.id)
                ai.local = true
                ai.held.value = mapOf(state.rootId to TripAiGallery.state(state.rootId, drafts, mode = TripAiMode.LOCAL))
                settle()
                backgroundScope.launch { vm.aiPerform(TripAiAction.Accept(listOf(TripAiItem(drafts[0].id, 1)), false)) }
                settle()
                val snapshot = ai.snapshots.single()!!
                assertTrue("the trip's stops are in it", snapshot.toString().contains("London") && snapshot.toString().contains("Paris"))
                backgroundScope.launch { vm.aiPerform(TripAiAction.Discard(listOf(TripAiItem(drafts[1].id, 1)))) }
                settle()
                assertEquals("a discard sends no snapshot", 1, ai.snapshots.size)
            }
        }

    /** The screens' lifecycle starts and stops the polling, and the first read happens once on appear. */
    @Test
    fun `the trip screens poll through the store while they show`() =
        runTest {
            trip {
                vm.aiBegin()
                settle()
                vm.aiEnd()
                assertEquals(listOf("start ${state.rootId}", "stop ${state.rootId}"), ai.polling)
                assertEquals(listOf(state.rootId), ai.opened)
            }
        }

    /** Viewers vote too; an archived (read-only) trip and a store that doesn't show votes send nothing. */
    @Test
    fun `viewers vote but a stale tap or an archived trip sends nothing`() =
        runTest {
            trip(shared = ShareRole.VIEWER) {
                val thames = named(london.id, "Thames walk")
                votes.shows.value = setOf(london.id)
                settle()
                vm.setVote(london.id, thames.id, true)
                settle()
                assertEquals("A viewer votes", 1, votes.sent.size)
                // The store stops showing votes (the server lost them): a stale tap sends nothing.
                votes.shows.value = emptySet()
                settle()
                vm.setVote(london.id, thames.id, false)
                settle()
                assertEquals(1, votes.sent.size)
                votes.shows.value = setOf(london.id)
                settle()
                vm.shown(readOnly = true)
                settle()
                vm.setVote(london.id, thames.id, false)
                settle()
                assertEquals("An archived trip sends nothing", 1, votes.sent.size)
            }
        }

    /** A personal trip has no votes, whatever the store holds. */
    @Test
    fun `a personal trip sends and shows no votes`() =
        runTest {
            trip {
                val thames = named(london.id, "Thames walk")
                votes.shows.value = setOf(london.id)
                votes.held.value = mapOf(london.id to mapOf(thames.id to VoteTally(2, false)))
                settle()
                assertFalse(state.showsVotes(london))
                assertTrue(state.votes.shown.isEmpty())
                vm.setVote(london.id, thames.id, true)
                vm.votesShown(london.id)
                settle()
                assertTrue(votes.sent.isEmpty())
                assertTrue(votes.opened.isEmpty())
            }
        }

    /** A shared stop's screen opens its votes when it appears, as it does its bills; not on an archived trip. */
    @Test
    fun `a stop opens its votes when it appears`() =
        runTest {
            trip(shared = ShareRole.EDITOR) {
                vm.votesShown(london.id)
                settle()
                assertEquals(listOf(listOf(london.id)), votes.opened)
                vm.shown(readOnly = true)
                vm.votesShown(paris.id)
                settle()
                assertEquals("An archived trip opens nothing", 1, votes.opened.size)
            }
        }

    /** Seams review S3: Move Out of Trip on a stop the server keeps in its trip (it has bills) says why, and changes nothing. */
    @Test
    fun `moving out a stop with bills says it stays in the trip`() =
        runTest {
            trip(shared = ShareRole.OWNER) {
                settle()
                backend.metadataFailure =
                    SupabaseError.http(
                        400,
                        """{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills"}""",
                    )
                vm.moveOut(paris.id)
                settle()
                assertEquals(TripAlert.MOVE_OUT_HAS_BILLS, state.alert)
                assertEquals(state.root!!.id, state.list(paris.id)?.parentListId)
                vm.dismissAlert()
                backend.offline = true
                vm.moveOut(paris.id)
                settle()
                assertEquals(TripAlert.MOVE_OUT_OFFLINE, state.alert)
            }
        }

    /** The ideas board's store, scripted: which lists show votes, each list's tallies, what the screens asked of it and sent. */
    class FakeTripVotes : TripVotesSource {
        val shows = MutableStateFlow<Set<UUID>>(emptySet())
        val held = MutableStateFlow<Map<UUID, Map<UUID, VoteTally>>>(emptyMap())
        val opened = mutableListOf<List<UUID>>()
        val sent = mutableListOf<Triple<Boolean, UUID, UUID>>()

        override fun showsVotes(listId: UUID): Flow<Boolean> = shows.map { listId in it }

        override fun tallies(listId: UUID): Flow<Map<UUID, VoteTally>> = held.map { it[listId].orEmpty() }

        override fun open(listIds: List<UUID>) {
            opened += listIds
        }

        /** The store's rule: this account's vote counts at once. */
        override suspend fun setVote(
            voted: Boolean,
            itemId: UUID,
            listId: UUID,
        ) {
            sent += Triple(voted, itemId, listId)
            val list = held.value[listId].orEmpty()
            val tally = list[itemId] ?: VoteTally(0, false)
            val next =
                when {
                    voted && !tally.mine -> VoteTally(tally.count + 1, true)
                    !voted && tally.mine -> VoteTally(tally.count - 1, false)
                    else -> tally
                }
            held.value = held.value + (listId to (list + (itemId to next)))
        }
    }

    /** The trip's bill stores, scripted where they're the server's: personal bills on Room, shared ones held here. */
    private class FakeTripBills(
        private val personal: PersonalBillStore,
        private val settings: AppSettings,
        override val myUserId: String,
    ) : ListBillsSource {
        val shared = MutableStateFlow<Map<UUID, List<BillSnapshot>>>(emptyMap())
        val creatable = MutableStateFlow<Set<UUID>>(emptySet())
        val opened = mutableListOf<List<UUID>>()

        override fun bills(
            listId: UUID,
            shared: Boolean,
        ): Flow<List<BillSnapshot>> = if (shared) this.shared.map { it[listId].orEmpty() } else personal.observeBills(listId)

        override fun canCreate(
            listId: UUID,
            shared: Boolean,
        ): Flow<Boolean> = if (shared) creatable.map { listId in it } else flowOf(true)

        override fun open(listId: UUID) {
            opened += listOf(listId)
        }

        override fun open(listIds: List<UUID>) {
            opened += listIds
        }

        override val dismissed: Flow<Set<UUID>> = settings.flow(AppSetting.DISMISSED_BILL_BANNERS).map(BillBannerStore::decode)

        override suspend fun dismiss(bill: UUID): Unit = BillBannerStore.dismiss(settings, bill)

        override val openBillId: Flow<String> = settings.flow(AppSetting.OPEN_BILL_ID)

        override suspend fun clearOpenBill(): Unit = settings.set(AppSetting.OPEN_BILL_ID, "")

        override fun sharedBill(id: UUID): BillSnapshot? =
            shared.value.values
                .flatten()
                .firstOrNull { it.id == id }
    }

    // The add bar's `@ place` (iOS `PlaceResolverTests`, PlaceResolverTests.swift, TB6 IOS-T39). iOS resolves it on the device with
    // MapKit's search; Android asks the `places` function (`autocomplete`, then the first suggestion's place: API_CONTRACT, the
    // `places` client), scripted here, and puts what it finds on the plan (`applyLateLookup`).

    /** An `autocomplete` answer: each suggestion carries its place, with the zone the server worked out. */
    private fun suggestions(vararg places: Place): HttpResponse =
        HttpResponse(
            200,
            places.joinToString(",", """{"results":[""", "]}") {
                """{"title":"${it.name}","subtitle":"","completion":"/v1/search?q=${it.name.replace(' ', '+')}",""" +
                    """"place":{"name":"${it.name}","lat":${it.latitude},"lng":${it.longitude},"tz":"${it.timeZoneId}"}}"""
            },
        )

    @Test
    fun resolverTakesTheFirstMatchesZone() =
        runTest {
            val asked = mutableListOf<String>()
            val answer =
                suggestions(
                    Place("Sagrada Família", null, 41.4036, 2.1744, null, "Europe/Madrid"),
                    Place("Sagrada Família Chapel", null, 51.5, -0.12, null, "Europe/London"),
                )
            trip(places = { body -> answer.also { asked += body["op"]!!.jsonPrimitive.content } }) {
                settle()
                assertTrue(vm.addPlan(london.id, "Visit @ sagrada", TripGallery.day(1)))
                settle()
                advanceTimeBy(2_000)
                settle()
                val plan = named(london.id, "Visit")
                assertEquals("Sagrada Família", plan.place?.name)
                assertEquals("Europe/Madrid", plan.place?.timeZoneId)
                assertEquals(41.4036, plan.place!!.latitude, 0.0)
                assertEquals(2.1744, plan.place!!.longitude, 0.0)
                // The place took the "📍 sagrada" line's role.
                assertNull(plan.notes)
                assertEquals(listOf("autocomplete"), asked)
            }
        }

    @Test
    fun aSearchThatFindsNothingResolvesToNil() =
        runTest {
            trip(places = { HttpResponse(200, """{"results":[]}""") }) {
                settle()
                assertTrue(vm.addPlan(london.id, "Visit @ zzz", TripGallery.day(1)))
                settle()
                advanceTimeBy(10_000)
                settle()
                val plan = named(london.id, "Visit")
                assertNull(plan.place)
                assertEquals("📍 zzz", plan.notes)
            }
        }

    /**
     * The search is centred on the stop's place: iOS's MapKit request has a 50 km region around it; the `places` function takes
     * it as `near` (rounded to a tenth of a degree, about 11 km, as a hint to Apple), as the M5 design asks of Android
     * (`autocomplete {q, near}`, docs/plans/designs/M5-trips.md §6). The London stop's place is 51.5074, -0.1278.
     */
    @Test
    fun theSearchIsCentredOnTheStopsPlaceWithin50Km() =
        runTest {
            val bodies = mutableListOf<JsonObject>()
            trip(places = { body -> suggestions().also { bodies += body } }) {
                settle()
                assertTrue(vm.addPlan(london.id, "Lunch @ tapas", TripGallery.day(1)))
                settle()
                advanceTimeBy(2_000)
                settle()
                val ask = bodies.first { it["op"]?.jsonPrimitive?.content == "autocomplete" }
                assertEquals("tapas", ask["q"]?.jsonPrimitive?.content)
                val near = ask["near"] as? JsonObject
                assertNotNull("the search is asked around the stop's place", near)
                assertEquals(51.5074, near!!["lat"]!!.jsonPrimitive.content.toDouble(), 0.0)
                assertEquals(-0.1278, near["lng"]!!.jsonPrimitive.content.toDouble(), 0.0)
            }
        }

    @Test
    fun resolveReturnsWhatTheSearchFindsAndPassesTheNearPlace() =
        runTest {
            val seen = mutableListOf<String>()
            val found = Place("Sagrada", null, 41.4, 2.17, null, "Europe/Madrid")
            trip(places = { body ->
                seen += "${body["q"]?.jsonPrimitive?.content}|${(body["near"] as? JsonObject)?.get("lat")?.jsonPrimitive?.content ?: "-"}"
                suggestions(found)
            }) {
                settle()
                assertTrue(vm.addPlan(london.id, "Visit @ sagrada", TripGallery.day(1)))
                settle()
                advanceTimeBy(2_000)
                settle()
                assertEquals(found, named(london.id, "Visit").place)
                assertEquals(listOf("sagrada|51.5074"), seen)
            }
        }

    /** iOS gives up after 5 seconds (`PlanPlaceResolver.timeout`, as M5 §6 has it for both apps): an answer after that is not used. */
    @Test
    fun resolveGivesUpAtTheTimeout() =
        runTest {
            trip(places = {
                kotlinx.coroutines.delay(6_000)
                suggestions(Place("late", null, 0.0, 0.0, null, "Europe/London"))
            }) {
                settle()
                assertTrue(vm.addPlan(london.id, "Slow @ slow", TripGallery.day(1)))
                settle()
                advanceTimeBy(30_000)
                settle()
                val plan = named(london.id, "Slow")
                assertNull(plan.place)
                assertEquals("📍 slow", plan.notes)
            }
        }

    private companion object {
        const val SETTLE_PASSES = 6

        /** The trip's owner when this account isn't. */
        const val OWNER = "00000000-0000-4000-8000-0000000000aa"
    }
}
