package com.mwbm.clearlist.feature.newlist

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SuggestionTallyStore
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomRecentReceipts
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TripStart
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * New List's view model over the real Room store, repository and sync engine (against the engine's scripted
 * server): Settings' defaults, the kind following the name, templates, the suggested budget from stored receipts,
 * and Create making the list to open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class NewListViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private val now: Instant = t0.plusSeconds(3_600)

    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId?): Clock = this

            override fun instant(): Instant = now
        }

    private val accountA = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val accountB = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

    private fun kind(id: String): ListKind = ListKind.all.first { it.id == id }

    private val party =
        ClearList(
            id = testId(1),
            name = "Party basics",
            emoji = "🎉",
            listType = ListType.GENERAL,
            isTemplate = true,
            accentColorHex = "#AF52DE",
        )
    private val weekly =
        ClearList(
            id = testId(2),
            name = "Weekly",
            emoji = "🛒",
            listType = ListType.GROCERY,
            isTemplate = true,
            budget = 60.0,
            createdAt = t0,
        )
    private val theirs =
        ClearList(
            id = testId(3),
            name = "Another account's",
            isTemplate = true,
            isSharedRemotely = true,
            sharedAccountScope = accountB,
            shareRole = ShareRole.EDITOR,
        )
    private val milk = ListItem(id = testId(10), name = "Milk", sortOrder = 0, isChecked = true, checkedAt = t0, createdAt = t0)
    private val bread = ListItem(id = testId(11), name = "Bread", sortOrder = 1, createdAt = t0)

    private class Sheet(
        val vm: NewListViewModel,
        val store: RoomListStore,
        val db: ClearlistDatabase,
    )

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** The sheet's view model for [accountA] over what [seed] stored, presented once; everything runs on the test scheduler. */
    private suspend fun TestScope.sheet(
        receipts: List<Receipt> = emptyList(),
        seed: suspend RoomListStore.() -> Unit = {},
    ): Sheet {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        store.seed()
        for (receipt in receipts) db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, accountA.uppercase())),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        val repository = ListRepository(store, engine, auth, clock = { now })
        // Find a Place, signed out: no test reaches the `places` function.
        val places =
            PlaceSearch(
                backgroundScope,
                { HttpResponse(500, "") },
                { false },
                ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { now },
            )
        val trips = TripRepository(RoomSharedListStore(db), engine, auth, { now }, ZoneId::systemDefault)
        val vm = NewListViewModel(store, auth, settings, repository, RoomRecentReceipts(db), clock, places, trips)
        vm.present("first")
        runCurrent()
        return Sheet(vm, store, db)
    }

    private val Sheet.state get() = vm.state.value
    private val Sheet.form get() = vm.state.value.form

    private fun receipt(
        n: Int,
        total: Double,
        minutesAgo: Long,
    ) = Receipt(
        id = testId(100 + n),
        storeName = "Shop $n",
        receiptDate = now.minusSeconds(minutesAgo * 60),
        total = total,
        createdAt = now,
    )

    @Test
    fun `the sheet opens on Settings' default list type, in its kind's colour or Settings' accent`() =
        runTest {
            val sheet = sheet()
            assertEquals("groceries", sheet.form.kind?.id)
            assertEquals("#34C759", sheet.form.colorHex)
            assertEquals("", sheet.form.name)
            assertFalse(sheet.form.canCreate)
            assertEquals("GBP", sheet.state.currencyCode)

            settings.set(AppSetting.DEFAULT_LIST_TYPE, ListType.PACKING)
            settings.set(AppSetting.DEFAULT_ACCENT_HEX, "#FF2D55")
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            sheet.vm.typeName("Left over")
            runCurrent()
            // The same presentation (the screen recreated) keeps what was typed …
            sheet.vm.present("first")
            runCurrent()
            assertEquals("Left over", sheet.form.name)
            // … a new one starts afresh with the defaults as they are now.
            sheet.vm.present("second")
            runCurrent()
            assertEquals("", sheet.form.name)
            assertEquals("packing", sheet.form.kind?.id)
            assertEquals("#FF2D55", sheet.form.colorHex)
            assertEquals("#FF2D55", sheet.form.typing("Wedding").colorHex)
            assertEquals("EUR", sheet.state.currencyCode)
        }

    @Test
    fun `typing a name suggests its kind until one is picked`() =
        runTest {
            val sheet = sheet()
            sheet.vm.typeName("Sam's wedding")
            runCurrent()
            assertEquals("wedding", sheet.form.kind?.id)
            assertEquals("#FF2D55", sheet.form.colorHex)
            sheet.vm.pickKind(kind("funeral"))
            runCurrent()
            sheet.vm.typeName("Sam's wedding party")
            runCurrent()
            assertEquals("funeral", sheet.form.kind?.id)
            sheet.vm.pickColor("#2DD4BF")
            runCurrent()
            sheet.vm.pickKind(kind("camping"))
            runCurrent()
            assertEquals("#2DD4BF", sheet.form.colorHex)
        }

    @Test
    fun `templates are this account's, by name, each with its item count`() =
        runTest {
            val sheet =
                sheet {
                    insertList(weekly, listOf(milk, bread))
                    insertList(party)
                    insertList(theirs)
                    insertList(ClearList(id = testId(4), name = "Archived", isTemplate = true, isArchived = true))
                    insertList(ClearList(id = testId(5), name = "A list", listType = ListType.GROCERY))
                }
            assertEquals(listOf("Party basics" to 0, "Weekly" to 2), sheet.state.templates.map { it.list.name to it.itemCount })
            assertNull(sheet.state.chosenTemplate)
        }

    @Test
    fun `budget suggestion ignores malformed totals`() =
        runTest {
            // Round2ShoppingTests budgetSuggestionIgnoresMalformedTotals: ∞, 40 and 50 suggest 45.
            val sheet = sheet(receipts = listOf(receipt(1, Double.POSITIVE_INFINITY, 0), receipt(2, 40.0, 1), receipt(3, 50.0, 2)))
            assertEquals(45.0, sheet.state.suggestedBudget)
            assertTrue(sheet.state.showsSuggestedBudget)
            sheet.vm.useSuggestedBudget()
            runCurrent()
            assertEquals("45.00", sheet.form.budgetText)
            assertFalse(sheet.state.showsSuggestedBudget)
        }

    @Test
    fun `the suggested budget averages only the newest five receipts, and needs two`() =
        runTest {
            val six = listOf(500.0, 40.0, 50.0, 46.0, 41.0, 48.0).mapIndexed { index, total -> receipt(index, total, 60L * (6 - index)) }
            // The 500 is the oldest of six, so it isn't counted: (40 + 50 + 46 + 41 + 48) / 5 = 45.
            assertEquals(45.0, sheet(receipts = six).state.suggestedBudget)
            val one = sheet(receipts = listOf(receipt(1, 80.0, 0)))
            assertNull(one.state.suggestedBudget)
            assertFalse(one.state.showsSuggestedBudget)
            one.vm.useSuggestedBudget()
            runCurrent()
            assertEquals("", one.form.budgetText)
        }

    @Test
    fun `Create makes a personal list of the chosen kind, colour and budget, to open`() =
        runTest {
            val sheet = sheet()
            sheet.vm.typeName("  Camping weekend ")
            runCurrent()
            sheet.vm.typeBudget("120")
            runCurrent()
            val created = sheet.vm.create()
            assertNotNull(created)
            runCurrent()

            val stored = sheet.store.list(created!!.key)!!
            assertEquals("Camping weekend", stored.name)
            assertEquals("🏕️", stored.emoji)
            assertEquals(ListType.PACKING, stored.listType)
            assertEquals("#34C759", stored.accentColorHex)
            assertEquals(120.0, stored.budget)
            assertFalse(stored.isSharedRemotely)
            assertEquals(accountA, stored.backupAccountScope)
            assertEquals(now, stored.createdAt)
            assertEquals(
                listOf(created.id),
                sheet.store
                    .activeLists(accountA)
                    .first()
                    .map { it.id },
            )
            assertTrue(sheet.store.items(created.key).isEmpty())
            // Personal lists tell the server nothing.
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `the trip kind makes an itinerary`() =
        runTest {
            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            sheet.vm.typeName("Spring tour")
            runCurrent()
            val created = checkNotNull(sheet.vm.create())
            runCurrent()
            val stored = checkNotNull(sheet.store.list(created.key))
            assertEquals(TripLayout.ITINERARY, stored.layout)
            assertTrue(stored.isTripNode)
            assertEquals(ListType.GENERAL, stored.listType)
            assertEquals("🧭", stored.emoji)

            // Made without Where or When, it has no place or days, and its first add bar still takes the keyboard.
            assertNull(stored.place)
            assertNull(stored.eventDate)
            assertTrue(TripStart.takeFresh(created.id))

            // Any other kind stays a plain list; it too opens with its add bar focused, once (F3 §17).
            val plain = sheet()
            plain.vm.typeName("Tea")
            runCurrent()
            val tea = checkNotNull(plain.vm.create())
            runCurrent()
            assertNull(plain.store.list(tea.key)!!.layout)
            assertTrue(TripStart.takeFresh(tea.id))
            assertFalse(TripStart.takeFresh(tea.id))
        }

    /**
     * F2 §1.1-1.2 (iOS `createList`'s trip branch): Where and When set before the trip exists are stored as Trip Details
     * stores them, at noon in the place's zone; an empty name takes the place's; the first add bar takes the keyboard, once.
     */
    @Test
    fun `a new trip keeps the place and days picked before it existed`() =
        runTest {
            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            runCurrent()
            assertTrue(sheet.state.makesTrip)
            val rome = Place("Rome", "Italy", 41.9028, 12.4964, null, "Europe/Rome")
            sheet.vm.pickTripPlace(rome)
            sheet.vm.pickTripDays(DateRangePick().tap("2026-12-03").tap("2026-12-06"))
            runCurrent()
            assertEquals("Rome", sheet.form.name)
            val place = sheet.state.trip.place
            assertEquals("Rome", place?.name)
            val created = checkNotNull(sheet.vm.create())
            runCurrent()
            val stored = checkNotNull(sheet.store.list(created.key))
            assertEquals("Rome", stored.name)
            assertEquals("Rome", stored.place?.name)
            val zone = ZoneId.of("Europe/Rome")
            assertEquals(TripTime.noon("2026-12-03", zone), stored.eventDate)
            assertEquals(TripTime.noon("2026-12-06", zone), stored.eventEndDate)
            assertTrue(TripStart.takeFresh(created.id))
            assertFalse(TripStart.takeFresh(created.id))
        }

    /**
     * F5 §1 (docs/plans/designs/F5-trip-setup.md), the view model half of iOS TripSetupUITests `testSeveralPlacesMakeAStopEach`:
     * two places and 1-15 March make a trip with the whole range and no place, and a stop for each, in order, sharing the
     * middle day (1-8 and 8-15), stored at noon in each place's zone. A row's place can be changed or removed first.
     */
    @Test
    fun testSeveralPlacesMakeAStopEach() =
        runTest {
            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            sheet.vm.typeName("South Africa")
            runCurrent()
            val johannesburg = Place("Johannesburg", "South Africa", -26.2041, 28.0473, null, "Africa/Johannesburg")
            val capeTown = Place("Cape Town", "South Africa", -33.9249, 18.4241, null, "Africa/Johannesburg")
            val durban = Place("Durban", "South Africa", -29.8587, 31.0218, null, "Africa/Johannesburg")
            sheet.vm.pickTripPlace(johannesburg)
            sheet.vm.pickTripPlace(durban)
            sheet.vm.pickTripPlace(capeTown, 1)
            sheet.vm.pickTripPlace(durban)
            sheet.vm.removeTripPlace(2)
            sheet.vm.pickTripDays(DateRangePick().tap("2027-03-01").tap("2027-03-15"))
            runCurrent()
            val places = sheet.state.trip.places
            assertEquals(listOf("Johannesburg", "Cape Town"), places.map { it.name })
            assertEquals(listOf("2027-03-01" to "2027-03-08", "2027-03-08" to "2027-03-15"), sheet.state.trip.shares)
            // The typed name stays the trip's.
            assertEquals("South Africa", sheet.form.name)

            val created = checkNotNull(sheet.vm.create())
            runCurrent()
            val lists = RoomSharedListStore(sheet.db).listsInTree(created.id, accountA)
            val root = checkNotNull(lists.firstOrNull { it.id == created.id })
            assertEquals("South Africa", root.name)
            assertNull(root.place)
            assertEquals(TripTime.noon("2027-03-01", ZoneId.systemDefault()), root.eventDate)
            assertEquals(TripTime.noon("2027-03-15", ZoneId.systemDefault()), root.eventEndDate)
            val stops = TripTree.children(created.id, lists).sortedBy { it.sortOrderInParent }
            assertEquals(listOf("Johannesburg", "Cape Town"), stops.map { it.name })
            assertEquals(listOf("Johannesburg", "Cape Town"), stops.map { it.place?.name })
            val zone = ZoneId.of("Africa/Johannesburg")
            assertEquals(listOf(TripTime.noon("2027-03-01", zone), TripTime.noon("2027-03-08", zone)), stops.map { it.eventDate })
            assertEquals(listOf(TripTime.noon("2027-03-08", zone), TripTime.noon("2027-03-15", zone)), stops.map { it.eventEndDate })
            assertTrue(TripStart.takeFresh(created.id))
        }

    /**
     * F7 §1 (docs/plans/designs/F7-suggest-dont-decide.md): the shares are a suggestion. A place's own days are kept and the
     * others share the rest around them; days set past the trip's end widen it; a removed place takes its days with it and
     * the rows after it keep theirs; "Use Suggested Days" shares again. Create writes the days shown.
     */
    @Test
    fun `a place's own days are kept and the others share the rest`() =
        runTest {
            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            sheet.vm.typeName("South Africa")
            val zone = "Africa/Johannesburg"
            val johannesburg = Place("Johannesburg", "South Africa", -26.2041, 28.0473, null, zone)
            val kruger = Place("Kruger", "South Africa", -24.9948, 31.5969, null, zone)
            val capeTown = Place("Cape Town", "South Africa", -33.9249, 18.4241, null, zone)
            sheet.vm.pickTripPlace(johannesburg)
            sheet.vm.pickTripPlace(kruger)
            sheet.vm.pickTripPlace(capeTown)
            sheet.vm.pickTripDays(DateRangePick().tap("2027-03-01").tap("2027-03-15"))
            sheet.vm.pinTripDays(0, "2027-03-01" to "2027-03-04")
            runCurrent()
            assertEquals(
                listOf("2027-03-01" to "2027-03-04", "2027-03-04" to "2027-03-10", "2027-03-10" to "2027-03-15"),
                sheet.state.trip.shares,
            )
            // Past the trip's end: the trip widens to hold them.
            sheet.vm.pinTripDays(2, "2027-03-12" to "2027-03-18")
            runCurrent()
            assertEquals("2027-03-01" to "2027-03-18", sheet.state.trip.range.saved)
            assertEquals(
                listOf("2027-03-01" to "2027-03-04", "2027-03-04" to "2027-03-12", "2027-03-12" to "2027-03-18"),
                sheet.state.trip.shares,
            )
            // Kruger goes: Cape Town's own days move up with it; then Johannesburg's are suggested again.
            sheet.vm.removeTripPlace(1)
            runCurrent()
            assertEquals(mapOf(0 to ("2027-03-01" to "2027-03-04"), 1 to ("2027-03-12" to "2027-03-18")), sheet.state.trip.pins)
            sheet.vm.unpinTripDays(0)
            runCurrent()
            assertEquals(listOf("2027-03-01" to "2027-03-12", "2027-03-12" to "2027-03-18"), sheet.state.trip.shares)

            val created = checkNotNull(sheet.vm.create())
            runCurrent()
            val lists = RoomSharedListStore(sheet.db).listsInTree(created.id, accountA)
            val stops = TripTree.children(created.id, lists).sortedBy { it.sortOrderInParent }
            val at = ZoneId.of(zone)
            assertEquals(listOf(TripTime.noon("2027-03-01", at), TripTime.noon("2027-03-12", at)), stops.map { it.eventDate })
            assertEquals(listOf(TripTime.noon("2027-03-12", at), TripTime.noon("2027-03-18", at)), stops.map { it.eventEndDate })
        }

    /**
     * F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md; iOS `createList`, ViewsNewListSheet.swift:696-701): at Create,
     * each place's share of the days is counted on this device: kept as suggested, or set by the user. A trip without dates
     * had no shares to suggest, so it counts nothing.
     */
    @Test
    fun `Create counts each place's days as kept or set`() =
        runTest {
            val undated = sheet()
            undated.vm.pickKind(kind("trip"))
            undated.vm.typeName("Two cities")
            undated.vm.pickTripPlace(Place("Rome", "Italy", 41.9028, 12.4964, null, "Europe/Rome"))
            undated.vm.pickTripPlace(Place("Florence", "Italy", 43.7696, 11.2558, null, "Europe/Rome"))
            runCurrent()
            checkNotNull(undated.vm.create())
            runCurrent()
            assertNull("No days, no shares: nothing counted", SuggestionTallyStore.tally(settings).line)

            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            sheet.vm.typeName("South Africa")
            val zone = "Africa/Johannesburg"
            sheet.vm.pickTripPlace(Place("Johannesburg", "South Africa", -26.2041, 28.0473, null, zone))
            sheet.vm.pickTripPlace(Place("Kruger", "South Africa", -24.9948, 31.5969, null, zone))
            sheet.vm.pickTripPlace(Place("Cape Town", "South Africa", -33.9249, 18.4241, null, zone))
            sheet.vm.pickTripDays(DateRangePick().tap("2027-03-01").tap("2027-03-15"))
            sheet.vm.pinTripDays(1, "2027-03-04" to "2027-03-07")
            runCurrent()
            checkNotNull(sheet.vm.create())
            runCurrent()
            val tally = SuggestionTallyStore.tally(settings)
            assertEquals(2, tally.kept(SuggestionTally.Kind.TRIP_DAYS))
            assertEquals(1, tally.changed(SuggestionTally.Kind.TRIP_DAYS))
            assertEquals("Suggestions kept as offered: trip days 2 of 3.", tally.line)
        }

    /** The trip's Where and When start empty each time the sheet opens, and another kind hides them without losing them. */
    @Test
    fun `the trip rows are the trip kind's and start empty`() =
        runTest {
            val sheet = sheet()
            sheet.vm.pickKind(kind("trip"))
            sheet.vm.pickTripDays(DateRangePick(first = "2026-12-03"))
            runCurrent()
            sheet.vm.pickKind(kind("groceries"))
            runCurrent()
            assertFalse(sheet.state.makesTrip)
            assertEquals("2026-12-03", sheet.state.trip.range.first)
            sheet.vm.present("second")
            runCurrent()
            assertEquals(DateRangePick(), sheet.state.trip.range)
        }

    @Test
    fun `Create from a template copies its items unticked and reads Create with n Items`() =
        runTest {
            val sheet = sheet { insertList(weekly, listOf(bread, milk)) }
            sheet.vm.chooseTemplate(weekly)
            runCurrent()
            assertEquals(2, sheet.state.chosenTemplate?.itemCount)
            assertEquals("60.00", sheet.form.budgetText)
            sheet.vm.typeName("Weekly shop")
            runCurrent()

            val created = sheet.vm.create()!!
            runCurrent()
            assertEquals("Weekly shop", created.name)
            assertEquals(60.0, created.budget)
            assertFalse(created.isTemplate)
            val items = sheet.store.items(created.key).sortedBy { it.sortOrder }
            assertEquals(listOf("Milk", "Bread"), items.map { it.name })
            assertTrue(items.none { it.isChecked })
            // The template keeps its own.
            assertEquals(2, sheet.store.items(weekly.key).size)
            assertTrue(sheet.store.list(weekly.key)!!.isTemplate)
        }

    @Test
    fun `a template sync deletes is forgotten, and Create then makes a plain list`() =
        runTest {
            val sheet = sheet { insertList(weekly, listOf(milk)) }
            sheet.vm.chooseTemplate(weekly)
            runCurrent()
            assertNotNull(sheet.state.chosenTemplate)
            sheet.store.edit(weekly.key) { deleteList() }
            runCurrent()

            assertNull(sheet.state.chosenTemplate)
            assertNull(sheet.form.template)
            // What it filled in stays.
            assertEquals("Weekly", sheet.form.name)
            val created = sheet.vm.create()!!
            runCurrent()
            assertTrue(sheet.store.items(created.key).isEmpty())
        }

    @Test
    fun `a blank name creates nothing, and Create tapped twice creates once`() =
        runTest {
            val sheet = sheet()
            sheet.vm.typeName("   ")
            runCurrent()
            assertNull(sheet.vm.create())
            sheet.vm.typeName("Tea")
            runCurrent()
            val first = async { sheet.vm.create() }
            val second = async { sheet.vm.create() }
            runCurrent()
            assertNotNull(first.await())
            assertNull(second.await())
            assertEquals(
                1,
                sheet.store
                    .activeLists(accountA)
                    .first()
                    .size,
            )
            // The next time the sheet opens, Create works again.
            sheet.vm.present("second")
            runCurrent()
            sheet.vm.typeName("Coffee")
            runCurrent()
            assertNotNull(sheet.vm.create())
        }
}
