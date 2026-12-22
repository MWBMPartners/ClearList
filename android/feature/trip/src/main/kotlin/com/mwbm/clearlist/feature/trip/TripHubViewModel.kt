package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripBookings
import com.mwbm.clearlist.core.data.TripCopyPreview
import com.mwbm.clearlist.core.data.TripHubRepository
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BookingComparison
import com.mwbm.clearlist.core.featureslogic.BookingEdit
import com.mwbm.clearlist.core.featureslogic.BookingFieldChange
import com.mwbm.clearlist.core.featureslogic.BookingPlan
import com.mwbm.clearlist.core.featureslogic.BookingPlanInput
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.StayAcceptance
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.StayInput
import com.mwbm.clearlist.core.featureslogic.StayPlanner
import com.mwbm.clearlist.core.featureslogic.StayResult
import com.mwbm.clearlist.core.featureslogic.TripCopyResult
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.featureslogic.tripTravellers
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.feature.listdetail.ListBillsSource
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What the trip hub and its sheets read. */
@Immutable
internal data class TripHubUi(
    /** The trip as stored now; null until it has been read, and once it has gone or the account has changed. */
    val facts: TripHubFacts?,
    val now: Instant,
    val bills: List<BillSnapshot> = emptyList(),
    /** The items' votes, by id: what a copy says it leaves behind. */
    val votes: Map<UUID, Int> = emptyMap(),
    val members: Int = 0,
    /** The account the screens were opened by: what another one had open is dropped. */
    val account: String = "",
)

internal enum class FactsSaved { OK, TOO_LARGE, FAILED }

/** A booking compared with what its last message said, kept while its sheet is open (rotation included). */
internal class BookingReview(
    /** The first comparison: its fields are the rows, and only it can tell what the person edited. */
    val first: BookingComparison,
    val said: BookingSaid,
) {
    var done by mutableStateOf(emptyMap<String, ChangeState>())
    var cleared by mutableStateOf(false)
    var cancelled by mutableStateOf(false)
    var failed by mutableStateOf(false)
}

/**
 * What the trip hub and its sheets ask for. Each write is one save or nothing (`TripHubRepository`), is refused for a
 * view-only copy, a trip or booking that has gone and another account than the one the screen opened on, and says so.
 */
internal interface TripHubActions {
    suspend fun saveFacts(
        travellers: Int?,
        budget: TripHubMoney?,
    ): FactsSaved

    suspend fun addPacking(): Boolean

    /** The review of the booking [itemId] ends (a stay's check-out stands for its check-in); null when nothing was said of it. */
    fun review(itemId: UUID): BookingReview?

    fun closeReview(itemId: UUID)

    suspend fun acceptBooking(
        itemId: UUID,
        change: BookingFieldChange,
        input: BookingPlanInput,
    ): BookingEdit?

    suspend fun cancelBooking(itemId: UUID): Boolean

    suspend fun copyPreview(
        newStartDay: String,
        parts: List<String>,
        token: UUID,
    ): TripCopyPreview?

    /** The copy's id; null when nothing was made. */
    suspend fun copy(result: TripCopyResult): UUID?

    suspend fun planStays(input: StayInput): StayResult

    suspend fun saveStay(draft: StayDraft): Boolean

    /** Saves [draft] and writes its stays; null when nothing was written. */
    suspend fun acceptStay(
        draft: StayDraft,
        days: Map<String, String>,
    ): StayAcceptance?
}

/** The hub as a trip's screen takes it. */
internal class TripHubScreenState(
    val ui: TripHubUi,
    val actions: TripHubActions,
)

/** The trip hub on its data (iOS `TripHubSection` and its sheets). Made only with the V2 shell on. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = TripHubViewModel.Factory::class)
public class TripHubViewModel
    @AssistedInject
    constructor(
        @Assisted private val rootId: UUID,
        store: ListStore,
        private val repository: TripHubRepository,
        private val engine: SharedListSyncEngine,
        private val places: PlaceSearch,
        billsSource: ListBillsSource,
        votesSource: TripVotesSource,
        private val auth: AuthClient,
        private val clock: Clock,
        private val deviceZone: DeviceZone,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(rootId: UUID): TripHubViewModel
        }

        private val account: String = auth.accountScope
        private val tree = store.observeTree(rootId, account)

        private val bills: Flow<List<BillSnapshot>> =
            tree
                .distinctUntilChanged { old, new -> shape(old) == shape(new) }
                .flatMapLatest { lists ->
                    val root = lists.firstOrNull { it.id == rootId } ?: return@flatMapLatest flowOf(emptyList())
                    val each = TripBills.scope(root, lists).map { billsSource.bills(it.id, it.isSharedRemotely) }
                    combine(each) { held -> held.toList().flatten() }
                }

        private val votes: Flow<Map<UUID, Int>> =
            tree
                .distinctUntilChanged { old, new -> shape(old) == shape(new) }
                .flatMapLatest { lists ->
                    val shared = lists.filter { it.isSharedRemotely }.map { votesSource.tallies(it.id) }
                    if (shared.isEmpty()) {
                        flowOf(emptyMap())
                    } else {
                        combine(shared) { tallies -> tallies.flatMap { it.entries }.associate { it.key to it.value.count } }
                    }
                }

        private val members: Flow<Int> = engine.membersOf(rootId).map { it.size }.distinctUntilChanged()

        private val trip: Flow<TripHubUi> =
            combine(tree, store.observeTreeItems(rootId, account), bills, votes, members) { lists, items, held, tallies, count ->
                val root = lists.firstOrNull { it.id == rootId }
                TripHubUi(
                    facts = root?.let { TripHubFacts(it, lists, items, deviceZone.current()) },
                    now = clock.instant(),
                    bills = held,
                    votes = tallies,
                    members = if (root?.isSharedRemotely == true) count else 0,
                    account = account,
                )
            }

        internal val state: StateFlow<TripHubUi> =
            combine(trip, auth.account) { ui, current ->
                if (current.lease.scope == account) ui else TripHubUi(null, ui.now, account = current.lease.scope)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, TripHubUi(null, clock.instant(), account = account))

        private val reviews = HashMap<UUID, BookingReview>()

        internal val actions: TripHubActions = Actions()

        private inner class Actions : TripHubActions {
            override suspend fun saveFacts(
                travellers: Int?,
                budget: TripHubMoney?,
            ): FactsSaved =
                write(FactsSaved.FAILED) {
                    val root = repository.facts(rootId)?.root ?: return@write FactsSaved.FAILED
                    if (root.isSharedViewer) return@write FactsSaved.FAILED
                    // The budget first: it is the one that can be refused, and then nothing is written.
                    if (budget != root.tripBudget && !repository.setBudget(rootId, budget)) return@write FactsSaved.TOO_LARGE
                    if (travellers != root.tripTravellers && !repository.setTravellers(rootId, travellers)) return@write FactsSaved.FAILED
                    FactsSaved.OK
                }

            override suspend fun addPacking(): Boolean = write(false) { repository.addPackingList(rootId) != null }

            override fun review(itemId: UUID): BookingReview? =
                reviews[itemId]
                    ?: state.value.facts?.let { facts ->
                        val item = bookingPlan(facts, itemId) ?: return null
                        val said = item.bookingSaid ?: return null
                        BookingReview(BookingPlan.compare(input(facts, item, said)), said).also { reviews[itemId] = it }
                    }

            override fun closeReview(itemId: UUID) {
                reviews.remove(itemId)
            }

            override suspend fun acceptBooking(
                itemId: UUID,
                change: BookingFieldChange,
                input: BookingPlanInput,
            ): BookingEdit? =
                write(null) {
                    var place: com.mwbm.clearlist.core.model.Place? = null
                    if (change.field == "place") {
                        // A new place is looked up first, so that it has a point on the map.
                        val facts = repository.facts(rootId) ?: return@write null
                        val near =
                            facts.lists.firstOrNull { list -> facts.plans(list).any { it.id == itemId } }?.let(EventPlace::effective)
                        place = withTimeoutOrNull(LOOKUP_MILLIS) { places.lookup(change.new, near) }
                    }
                    repository.acceptBooking(rootId, itemId, listOf(change), input, place, remembers = true)
                }

            override suspend fun cancelBooking(itemId: UUID): Boolean = write(false) { repository.cancelBooking(rootId, itemId) }

            override suspend fun copyPreview(
                newStartDay: String,
                parts: List<String>,
                token: UUID,
            ): TripCopyPreview? =
                write(null) {
                    val ui = state.value
                    repository.copyPreview(rootId, newStartDay, parts, token, ui.members, ui.bills.size, ui.votes)
                }

            override suspend fun copy(result: TripCopyResult): UUID? = write(null) { repository.copy(result, rootId)?.id }

            override suspend fun planStays(input: StayInput): StayResult = withContext(Dispatchers.Default) { StayPlanner.plan(input) }

            override suspend fun saveStay(draft: StayDraft): Boolean = write(false) { repository.saveStayDraft(rootId, draft) }

            override suspend fun acceptStay(
                draft: StayDraft,
                days: Map<String, String>,
            ): StayAcceptance? =
                write(null) {
                    if (!repository.saveStayDraft(rootId, draft)) {
                        null
                    } else {
                        repository.acceptStay(rootId, days)?.takeIf { it.status == "ok" }
                    }
                }
        }

        /**
         * A change under way is finished even if its sheet goes. [refused] when the account is no longer the one the screen
         * opened on, or the storage failed.
         */
        private suspend fun <T> write(
            refused: T,
            change: suspend () -> T,
        ): T =
            viewModelScope
                .async {
                    if (auth.accountScope != account) return@async refused
                    try {
                        change()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        refused
                    }
                }.await()

        private fun shape(lists: List<ClearList>): List<Any?> = lists.map { listOf(it.id, it.parentListId, it.isSharedRemotely) }

        private companion object {
            /** iOS `PlanPlaceResolver.timeout`. */
            const val LOOKUP_MILLIS = 5_000L
        }
    }

/** The plan [itemId] of the trip, a stay's check-out standing for its check-in; null when it has left the trip. */
internal fun bookingPlan(
    facts: TripHubFacts,
    itemId: UUID,
): ListItem? =
    facts.lists
        .flatMap(facts::plans)
        .firstOrNull { it.id == itemId }
        ?.let { TripBookings.checkIn(it, facts) }

/** The plan against what [said] says. */
internal fun input(
    facts: TripHubFacts,
    item: ListItem,
    said: BookingSaid,
): BookingPlanInput = TripBookings.input(item, facts, said.facts, said.sentAt, said)

/** The trip's plan or checklist item [id], with the list it is on. */
internal fun TripHubFacts.find(id: String): Pair<ClearList, ListItem>? =
    TripTree.tree(root.id, lists).firstNotNullOfOrNull { list ->
        plans(list).firstOrNull { it.id.toString() == id }?.let { list to it }
    }
