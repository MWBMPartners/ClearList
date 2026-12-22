package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripHubRepository
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.SavedPlaces
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.featureslogic.tripTravellers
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
import com.mwbm.clearlist.feature.listdetail.ListBillsSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID

/** The trip hub's view model over Room: each write, and what refuses it (view only, record gone, changed since, another account). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TripHubViewModelRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val zone = TripGallery.LONDON
    private val seed = TripGallery.seed
    private val root get() = seed.root
    private val london get() = seed.londonStop

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private class Hub(
        val vm: TripHubViewModel,
        val store: RoomListStore,
        val auth: AuthClient,
        val museum: ListItem,
    )

    private val said =
        BookingFacts(
            type = "activity",
            reference = "ABC123",
            startDate = TripGallery.day(0),
            startTime = "10:30",
            startZone = "Europe/London",
            costMinor = 2600,
            currency = "GBP",
        )

    private suspend fun TestScope.hub(
        shared: ShareRole? = null,
        body: suspend Hub.() -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        // A booking with something said of it, on the London stop.
        val museum =
            seed.items
                .getValue(london.id)
                .first()
                .copy(bookingRef = "ABC123", bookingSaidJson = BookingSaid(said, 10).text)
        for (list in seed.lists) {
            val items = seed.items.getValue(list.id).map { if (it.id == museum.id) museum else it }
            store.insertList(sharing(list, shared), items)
        }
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
        val now = TripGallery.NOW
        val places =
            PlaceSearch(
                backgroundScope,
                { HttpResponse(500, "") },
                { false },
                ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { now },
            )
        val repository =
            TripHubRepository(RoomSharedListStore(db), store::observeItemIdsWithPhotos, engine, auth, { now }, { zone })
        val bills = NoBills(account)
        val vm =
            TripHubViewModel(
                root.id,
                store,
                repository,
                engine,
                places,
                bills,
                TripViewModelRoomTest.FakeTripVotes(),
                auth,
                Clock.fixed(now, ZoneOffset.UTC),
                DeviceZone { zone },
            )
        settle()
        Hub(vm, store, auth, museum).body()
    }

    private class NoBills(
        override val myUserId: String,
    ) : ListBillsSource {
        override fun bills(
            listId: UUID,
            shared: Boolean,
        ): Flow<List<BillSnapshot>> = flowOf(emptyList())

        override fun canCreate(
            listId: UUID,
            shared: Boolean,
        ): Flow<Boolean> = flowOf(true)

        override fun open(listId: UUID) = Unit

        override fun open(listIds: List<UUID>) = Unit

        override val dismissed: Flow<Set<UUID>> = flowOf(emptySet())

        override suspend fun dismiss(bill: UUID) = Unit

        override val openBillId: Flow<String> = flowOf("")

        override fun sharedBill(id: UUID): BillSnapshot? = null

        override suspend fun clearOpenBill() = Unit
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
                shareOwnerId = "00000000-0000-4000-8000-0000000000b1",
            )
        }

    private fun TestScope.settle() = repeat(20) { runCurrent() }

    private val Hub.facts get() = checkNotNull(vm.state.value.facts)

    private fun Hub.plan(id: UUID): ListItem = facts.lists.flatMap(facts::plans).first { it.id == id }

    @Test
    fun `saved places are the trip's ideas and what has a place, from the stored rows`() =
        runTest {
            hub {
                val entries = facts.savedPlaces()
                // Every row offered opens an item of this trip.
                assertTrue(entries.all { facts.find(it.id) != null })
                val places = SavedPlaces.rows(entries)
                assertTrue(places.isNotEmpty())
                // A booked museum with no place and on a day isn't a saved place.
                assertFalse(entries.any { it.id == museum.id.toString() && it.lat == null && it.day != null })
                val idea = ListItem(id = UUID.randomUUID(), name = "Gelato crawl", createdAt = TripGallery.NOW)
                store.insertList(facts.lists.first { it.id == london.id }, listOf(idea))
                settle()
                assertTrue(SavedPlaces.rows(facts.savedPlaces()).any { it.id == idea.id.toString() && it.day == null })
            }
        }

    @Test
    fun `travellers and the budget are saved, and a refused budget writes neither`() =
        runTest {
            hub {
                assertEquals(FactsSaved.OK, vm.actions.saveFacts(2, TripHubMoney(100_000, "GBP")))
                settle()
                assertEquals(2, facts.root.tripTravellers)
                assertEquals(TripHubMoney(100_000, "GBP"), facts.root.tripBudget)
                assertEquals(FactsSaved.TOO_LARGE, vm.actions.saveFacts(3, TripHubMoney(Long.MAX_VALUE, "GBP")))
                settle()
                assertEquals(2, facts.root.tripTravellers)
                assertEquals(FactsSaved.OK, vm.actions.saveFacts(null, null))
                settle()
                assertNull(facts.root.tripTravellers)
                assertNull(facts.root.tripBudget)
            }
        }

    @Test
    fun `adding a packing list puts one inside the trip`() =
        runTest {
            hub {
                assertTrue(vm.actions.addPacking())
                settle()
                assertTrue(facts.lists.any { it.listType == ListType.PACKING && it.parentListId == root.id })
            }
        }

    @Test
    fun `an accepted change is written, and one edited since is kept`() =
        runTest {
            hub {
                val review = checkNotNull(vm.actions.review(museum.id))
                val cost =
                    review.first.result.changes
                        .first { it.field == "cost" }
                val told = input(facts, plan(museum.id), review.said)
                val edit = checkNotNull(vm.actions.acceptBooking(museum.id, cost, told))
                assertEquals(listOf("cost"), edit.applied)
                settle()
                assertEquals(2600L, plan(museum.id).costMinor)
                // Accepted again against the first preview: what it replaced has moved on.
                val again = checkNotNull(vm.actions.acceptBooking(museum.id, cost.copy(new = "9900 GBP"), told))
                assertTrue(again.applied.isEmpty())
                settle()
                assertEquals(2600L, plan(museum.id).costMinor)
            }
        }

    @Test
    fun `marking cancelled crosses the plan out`() =
        runTest {
            hub {
                assertTrue(vm.actions.cancelBooking(museum.id))
                settle()
                assertTrue(plan(museum.id).isCrossedOut)
                assertFalse(vm.actions.cancelBooking(UUID.randomUUID()))
                assertNull(vm.actions.review(UUID.randomUUID()))
            }
        }

    @Test
    fun `a copy is made once from its preview`() =
        runTest {
            hub {
                val before = store.observeTree(root.id, account).first().size
                val preview = checkNotNull(vm.actions.copyPreview("2027-05-01", listOf("plans"), UUID.randomUUID()))
                assertEquals("ok", preview.result.status)
                val copy = checkNotNull(vm.actions.copy(preview.result))
                settle()
                assertTrue(copy != root.id)
                assertEquals(before, store.observeTree(root.id, account).first().size)
                assertTrue(store.observeTree(copy, account).first().isNotEmpty())
            }
        }

    @Test
    fun `a stay's draft is kept, and accepting it adds the plans`() =
        runTest {
            hub {
                val draft =
                    StayDraft(
                        id = "0a1b2c3d-0000-4000-8000-00000000000f",
                        bases = listOf(StayDraft.Base("b1", "Hotel Roma", 51.5, -0.12)),
                        stays = listOf(StayDraft.Stay("b1", TripGallery.day(0), 2)),
                    )
                assertTrue(vm.actions.saveStay(draft))
                settle()
                assertEquals(StayDraft.Reading.Draft(draft), StayDraft.read(facts.root.stayDraftJson))
                assertEquals(null, draft.accept(facts.stayTrip(), emptyMap()).refusal)
                checkNotNull(vm.actions.acceptStay(draft, emptyMap()))
                settle()
                val names = facts.lists.flatMap(facts::plans).map { it.name }
                assertTrue("$names", "Check in: Hotel Roma" in names && "Check out: Hotel Roma" in names)
            }
        }

    @Test
    fun `a view only member changes nothing`() =
        runTest {
            hub(shared = ShareRole.VIEWER) {
                val before = facts.lists to facts.lists.flatMap(facts::plans)
                assertEquals(FactsSaved.FAILED, vm.actions.saveFacts(2, null))
                assertFalse(vm.actions.addPacking())
                assertFalse(vm.actions.cancelBooking(museum.id))
                val review = checkNotNull(vm.actions.review(museum.id))
                val told = input(facts, plan(museum.id), review.said)
                assertNull(
                    vm.actions.acceptBooking(
                        museum.id,
                        review.first.result.changes
                            .first(),
                        told,
                    ),
                )
                assertFalse(vm.actions.saveStay(StayDraft("a")))
                assertNull(vm.actions.acceptStay(StayDraft("a"), emptyMap()))
                settle()
                assertEquals(before, facts.lists to facts.lists.flatMap(facts::plans))
            }
        }

    @Test
    fun `another account sees nothing and writes nothing`() =
        runTest {
            hub {
                auth.signOut()
                settle()
                assertNull(vm.state.value.facts)
                assertEquals(FactsSaved.FAILED, vm.actions.saveFacts(2, null))
                assertFalse(vm.actions.addPacking())
                assertFalse(vm.actions.cancelBooking(museum.id))
                assertNull(vm.actions.copyPreview("2027-05-01", listOf("plans"), UUID.randomUUID()))
            }
        }
}
