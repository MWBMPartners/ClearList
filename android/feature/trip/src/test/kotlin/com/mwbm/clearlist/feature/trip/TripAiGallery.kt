package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.data.TripAiOutcome
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiPlace
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * AI suggestions as the trip screens' tests draw them (AI trips A2; iOS `UITestTripAISeed`, ServicesTripSeed.swift): drafts on the
 * seeded "Spring tour"'s London stop, around its day-one plans (British Museum 10:30, lunch 13:00, the Tower 15:00).
 */
internal object TripAiGallery {
    val SERVER_TIME: Instant = Instant.parse("2026-11-12T05:00:00Z")
    private val london: ZoneId = ZoneId.of("Europe/London")
    private val created: Instant = Instant.parse("2026-11-12T04:55:00Z")

    /** The seed's ids, as iOS's `UITestTripAISeed`: ...a1 the walk, ...a2 the Idea, ...a3 the poll (and ...a4, ...a5 for the tests' own). */
    fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-c000-%012x".format(0xa0 + n))

    fun uuid(n: Int): String = TripAiStamp.lower(id(n))

    /** A draft on [stop]'s [dayOffset]th day at [startMinute] for [minutes] (an Idea when [startMinute] is null), in London. */
    fun draft(
        n: Int,
        name: String,
        stop: UUID,
        dayOffset: Int? = 0,
        startMinute: Int? = null,
        minutes: Int = 60,
        status: String = "suggested",
        validation: String = "current",
        pollOpen: Boolean = false,
        interested: Int = 0,
        notInterested: Int = 0,
        myVote: String? = null,
        place: TripAiPlace? = null,
        reason: String = "",
        travelMinutes: Int? = null,
        travelMode: String = "walk",
        routeCheckedAt: Instant? = null,
    ): TripAiSuggestion {
        val day = dayOffset?.let { TripGallery.day(it) }
        val start = if (day != null && startMinute != null) TripTime.instant(day, startMinute, london) else null
        return TripAiSuggestion(
            id = id(n),
            listId = stop,
            name = name,
            dayDate = day,
            startAt = start,
            endAt = start?.plusSeconds(minutes * 60L),
            zone = "Europe/London",
            place = place,
            reason = reason,
            travelMinutes = travelMinutes,
            travelMode = travelMode,
            routeCheckedAt = routeCheckedAt,
            validation = validation,
            status = status,
            pollOpen = pollOpen,
            interested = interested,
            notInterested = notInterested,
            myVote = myVote,
            createdAt = created,
        )
    }

    val park: TripAiPlace = TripAiPlace("Hyde Park", "London W2", 51.5073, -0.1657, "Europe/London", null)

    /**
     * iOS's seed (`UITestTripAISeed.seed`): a timed draft on the first day between the museum and lunch, an unchecked Idea, and on the
     * second day Sky Garden, with a poll open and votes when the trip is [shared].
     */
    fun londonDrafts(
        stop: UUID,
        shared: Boolean = false,
    ): List<TripAiSuggestion> =
        listOf(
            draft(
                1,
                "Walk in Hyde Park",
                stop,
                startMinute = 720,
                minutes = 45,
                place = park,
                reason = "A green break between the museum and lunch",
                travelMinutes = 10,
                routeCheckedAt = SERVER_TIME,
            ),
            draft(2, "Greenwich Market", stop, dayOffset = null, validation = "needs_checking", reason = "Food stalls by the river"),
            draft(
                3,
                "Sky Garden",
                stop,
                dayOffset = 1,
                startMinute = 600,
                reason = "Views over the city",
                travelMinutes = 15,
                pollOpen = shared,
                interested = if (shared) 2 else 0,
                notInterested = if (shared) 1 else 0,
            ),
        )

    fun state(
        trip: UUID,
        drafts: List<TripAiSuggestion>,
        mode: TripAiMode = TripAiMode.SHARED,
        canManage: Boolean = true,
        available: Boolean = true,
        members: Int = 4,
    ): TripAiState =
        TripAiState(
            tripId = trip,
            mode = mode,
            available = available,
            canManage = canManage,
            ownerId = UUID.fromString("00000000-0000-4000-8000-0000000000a1"),
            memberCount = members,
            suggestions = drafts,
            serverTime = SERVER_TIME,
        )

    /**
     * The server's answers to a decision on [state], as iOS's `seededPerform` gives them (a vote, a poll, a discard, an undo, an edit, an
     * accept), so a test drives the screens end to end without one. The accepted ids are returned.
     */
    fun after(
        state: TripAiState,
        action: TripAiAction,
    ): Pair<TripAiState, TripAiOutcome> {
        val at = state.serverTime.plusSeconds(1)
        var suggestions = state.suggestions

        fun change(
            id: UUID,
            edit: (TripAiSuggestion) -> TripAiSuggestion,
        ) {
            suggestions = suggestions.map { if (it.id == id) edit(it) else it }
        }
        var outcome = TripAiOutcome()
        when (action) {
            is TripAiAction.Vote ->
                change(action.suggestion) { draft ->
                    val before = draft.myVoteValue
                    draft.copy(
                        interested = draft.interested - (if (before?.raw == "yes") 1 else 0) + (if (action.value?.raw == "yes") 1 else 0),
                        notInterested =
                            draft.notInterested - (if (before?.raw == "no") 1 else 0) + (if (action.value?.raw == "no") 1 else 0),
                        myVote = action.value?.raw,
                    )
                }
            is TripAiAction.Poll -> change(action.suggestion) { it.copy(pollOpen = action.open) }
            is TripAiAction.Discard ->
                action.items.forEach { item ->
                    change(item.suggestionId) { it.copy(status = "discarded", pollOpen = false, decidedAt = at) }
                }
            is TripAiAction.Restore ->
                change(action.suggestion) { it.copy(status = "suggested", validation = "stale", decidedAt = null) }
            is TripAiAction.Accept ->
                action.items.forEach { item ->
                    val itemId = UUID.nameUUIDFromBytes("accepted/${item.suggestionId}".toByteArray())
                    change(item.suggestionId) { it.copy(status = "accepted", pollOpen = false, decidedAt = at, acceptedItemId = itemId) }
                    outcome = outcome.copy(acceptedItemIds = outcome.acceptedItemIds + (item.suggestionId to itemId))
                }
            is TripAiAction.Edit ->
                change(action.suggestion) { draft ->
                    val c = action.changes
                    var next = draft
                    c.name?.let { next = next.copy(name = it) }
                    c.listId?.let { next = next.copy(listId = it) }
                    c.travelMode?.let { next = next.copy(travelMode = it) }
                    c.time?.let { next = next.copy(dayDate = it.dayDate, startAt = it.startAt, endAt = it.endAt) }
                    if (c.time != null || c.listId != null || c.travelMode != null) {
                        next = next.copy(revision = next.revision + 1, pollOpen = false, interested = 0, notInterested = 0, myVote = null)
                    }
                    next
                }
            else -> Unit
        }
        return state.copy(suggestions = suggestions, serverTime = at) to outcome
    }
}

/**
 * The AI store, scripted (AI trips A2): the state it holds, whether the probe found the feature, what the screens asked of it
 * (polling, the actions with their snapshot) and what it answers. Its [perform] is the server's: [TripAiGallery.after] unless a test
 * gives an [outcome] or an [error] for the next call.
 */
internal class FakeTripAi(
    state: TripAiState? = null,
    available: Boolean? = true,
) : TripAiSource {
    val availability = MutableStateFlow(available)
    val held = MutableStateFlow(state?.let { mapOf(it.tripId to it) } ?: emptyMap())
    val busy = MutableStateFlow(emptySet<UUID>())
    val polling = mutableListOf<String>()
    val opened = mutableListOf<UUID>()
    val performed = mutableListOf<TripAiAction>()
    val snapshots = mutableListOf<JsonObject?>()

    /** The refusal the next calls answer with (the state is "read again": unchanged here). */
    var error: TripAiError? = null
    var failWith: TripAiError? = null

    /** What a local trip's snapshot closure is asked for: true makes [perform] call it, as the store does for a local trip. */
    var local = false

    override val isAvailable: Flow<Boolean?> get() = availability

    override fun state(trip: UUID): Flow<TripAiState?> = held.map { it[trip] }.distinctUntilChanged()

    override fun isBusy(trip: UUID): Flow<Boolean> = busy.map { trip in it }.distinctUntilChanged()

    override fun startPolling(trip: UUID) {
        polling += "start $trip"
    }

    override fun stopPolling(trip: UUID) {
        polling += "stop $trip"
    }

    override suspend fun open(trip: UUID) {
        opened += trip
    }

    override suspend fun perform(
        action: TripAiAction,
        trip: UUID,
        localSnapshot: suspend () -> JsonObject?,
    ): TripAiOutcome? {
        performed += action
        if (local && action.takesSnapshot) snapshots += localSnapshot()
        failWith?.let {
            error = it
            return null
        }
        error = null
        val current = held.value[trip] ?: return null
        val (next, outcome) = TripAiGallery.after(current, action)
        held.value = held.value + (trip to next)
        return outcome
    }

    override fun error(trip: UUID): TripAiError? = error
}
