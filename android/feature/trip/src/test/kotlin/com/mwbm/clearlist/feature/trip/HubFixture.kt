package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripCopyPreview
import com.mwbm.clearlist.core.data.TripHubRepository
import com.mwbm.clearlist.core.data.inbox.InboxBookingAnswering
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.featureslogic.BookingEdit
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingFieldChange
import com.mwbm.clearlist.core.featureslogic.BookingPlan
import com.mwbm.clearlist.core.featureslogic.BookingPlanInput
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.StayAcceptance
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.StayInput
import com.mwbm.clearlist.core.featureslogic.StayPlanner
import com.mwbm.clearlist.core.featureslogic.StayResult
import com.mwbm.clearlist.core.featureslogic.TripCopyResult
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.withTripBudget
import com.mwbm.clearlist.core.featureslogic.withTripTravellers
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.util.UUID

/**
 * The seeded trip with what iOS's hub UI tests add to it (`TripHubUITests`): two travellers, a budget, a booked museum
 * with a passed cancel-by date and a message that says what it costs. Writes go through [TripHubRepository], as they do
 * in the app, and are read back.
 */
internal class HubFixture(
    viewer: Boolean = false,
    /** A trip with no stops: the London plans are on the trip itself, so its own screen is the day-by-day agenda. */
    oneStop: Boolean = false,
) : TripHubActions {
    private val store = InMemoryStore()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val auth =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> error("no network in this test") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ME.uppercase()).takeIf { viewer }),
            scope,
        )
    private val engine = SharedListSyncEngine(auth, FakeBackend(), store, InMemoryPreferenceStore(), scope)
    private val repository =
        TripHubRepository(store, { flowOf(emptySet()) }, engine, auth, { TripGallery.NOW }, { TripGallery.LONDON })
    val harness = TripHarness()
    val museumId: UUID
    var account = "guest"

    var ui by mutableStateOf(TripHubUi(null, TripGallery.NOW))
        private set

    /** While set, a comparison or a preview doesn't come back until it completes. */
    var held: CompletableDeferred<Unit>? = null

    /** What the screens asked for, in order. */
    val calls = mutableListOf<String>()

    init {
        val museum =
            harness.items
                .getValue(harness.lists.first { it.name == TripSeed.LONDON_NAME }.id)
                .first { it.name == MUSEUM }
                .copy(
                    bookingRef = "ABC123",
                    cancelByText = "${TripGallery.day(-1)} 18:00 Europe/London",
                    bookingSaidJson =
                        BookingSaid(
                            BookingFacts(
                                type = "activity",
                                reference = "ABC123",
                                startDate = TripGallery.day(0),
                                startTime = "10:30",
                                startZone = "Europe/London",
                                costMinor = 2600,
                                currency = "GBP",
                            ),
                            10,
                        ).text,
                )
        museumId = museum.id
        if (oneStop) {
            val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
            val root = harness.lists.first { it.parentListId == null }
            harness.items = mapOf(root.id to harness.items.getValue(london.id))
            harness.lists =
                listOf(
                    root.copy(
                        eventPlace = london.eventPlace,
                        place = london.place,
                        eventDate = london.eventDate,
                        eventEndDate = london.eventEndDate,
                    ),
                )
        }
        for (list in harness.lists) {
            var seeded = list.copy(backupAccountScope = ClearList.UNASSIGNED_SCOPE)
            if (list.parentListId == null) {
                seeded = checkNotNull(seeded.withTripTravellers(2).withTripBudget(TripHubMoney(100_000, "GBP")))
            }
            if (viewer) {
                seeded = seeded.copy(isSharedRemotely = true, sharedAccountScope = ME, shareRole = ShareRole.VIEWER)
            }
            store.put(
                seeded,
                *harness.items
                    .getValue(list.id)
                    .map { if (it.id == museum.id) museum else it }
                    .toTypedArray(),
            )
        }
        harness.readOnly = viewer
        refresh()
    }

    val facts: TripHubFacts get() = checkNotNull(ui.facts)

    fun plan(id: UUID): ListItem = facts.lists.flatMap(facts::plans).first { it.id == id }

    /** Reads the store again, and shows the trip's screens the same. */
    fun refresh() {
        val facts = runBlocking { repository.facts(harness.root.id) }
        ui = TripHubUi(facts, TripGallery.NOW, account = account)
        if (facts != null) {
            harness.lists = facts.lists
            harness.items =
                facts.lists.associate { list ->
                    list.id to
                        store.items.values
                            .filter { it.first == list.id }
                            .map { it.second }
                }
        }
    }

    /** Stores [draft] on the trip, as another phone would have. */
    fun holds(draft: StayDraft) {
        runBlocking { repository.saveStayDraft(harness.root.id, draft) }
        refresh()
    }

    val hasPackingList: Boolean get() = facts.lists.any { it.listType == ListType.PACKING }

    private suspend fun <T> did(
        call: String,
        change: suspend () -> T,
    ): T {
        calls += call
        return change().also { refresh() }
    }

    override suspend fun saveFacts(
        travellers: Int?,
        budget: TripHubMoney?,
    ): FactsSaved =
        did("saveFacts $travellers ${budget?.minor}") {
            when {
                !repository.setBudget(harness.root.id, budget) -> FactsSaved.TOO_LARGE
                !repository.setTravellers(harness.root.id, travellers) -> FactsSaved.FAILED
                else -> FactsSaved.OK
            }
        }

    override suspend fun addPacking(): Boolean = did("addPacking") { repository.addPackingList(harness.root.id) != null }

    private val reviews = HashMap<UUID, BookingReview>()

    override fun review(
        itemId: UUID,
        request: InboxBookingRequest?,
        answering: InboxBookingAnswering?,
    ): BookingReview? =
        reviews[itemId]
            ?: bookingPlan(facts, itemId)
                ?.let { item ->
                    item.bookingSaid?.let { said -> BookingReview(BookingPlan.compare(input(facts, item, said)), said) }
                }?.also { reviews[itemId] = it }

    override fun closeReview(itemId: UUID) {
        reviews.remove(itemId)
    }

    override suspend fun acceptBooking(
        itemId: UUID,
        change: BookingFieldChange,
        input: BookingPlanInput,
        remembers: Boolean,
    ): BookingEdit? =
        did("accept ${change.field}") {
            repository.acceptBooking(harness.root.id, itemId, listOf(change), input, null, remembers)
        }

    override suspend fun cancelBooking(itemId: UUID): Boolean = did("cancel") { repository.cancelBooking(harness.root.id, itemId) }

    override suspend fun copyPreview(
        newStartDay: String,
        parts: List<String>,
        token: UUID,
    ): TripCopyPreview? {
        calls += "preview $newStartDay"
        held?.await()
        return repository.copyPreview(harness.root.id, newStartDay, parts, token, 0, 0, emptyMap())
    }

    override suspend fun copy(result: TripCopyResult): UUID? = did("copy") { repository.copy(result, harness.root.id)?.id }

    override suspend fun planStays(input: StayInput): StayResult {
        held?.await()
        return StayPlanner.plan(input)
    }

    override suspend fun saveStay(draft: StayDraft): Boolean = did("saveStay") { repository.saveStayDraft(harness.root.id, draft) }

    override suspend fun acceptStay(
        draft: StayDraft,
        days: Map<String, String>,
    ): StayAcceptance? =
        did("acceptStay") {
            repository.saveStayDraft(harness.root.id, draft)
            repository.acceptStay(harness.root.id, days)?.takeIf { it.status == "ok" }
        }

    val screen: TripHubScreenState get() = TripHubScreenState(ui, this)

    /** One place to stay, chosen for two nights. */
    fun draft(): StayDraft =
        StayDraft(
            id = "0a1b2c3d-0000-4000-8000-00000000000f",
            activities = stayActivities(facts.stayTrip()).take(3).map { StayDraft.Activity(it.id) },
            bases = listOf(StayDraft.Base("b1", "Hotel Roma", 51.5136, -0.1365, "12 Frith Street, London")),
            stays = listOf(StayDraft.Stay("b1", TripGallery.day(0), 2)),
        )

    companion object {
        const val MUSEUM = "British Museum"
        private const val ME = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    }
}
