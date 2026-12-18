package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.TripAiConflict
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.core.network.TripAiValidation
import com.mwbm.clearlist.core.network.TripAiVote
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

// What the trip screens show of AI suggestions, as pure rules (AI trips A2; iOS UtilitiesTripAIPlacement.swift,
// `TripAIPlacement`, `TripAIDecisions`, `TripAIDraftText`): whether to show anything at all, which drafts belong on a stop and a
// day, where a draft sits among the day's plans, the words on a card, and what each decision sends. No Compose and no store:
// tests pass states in (`TripAiPlacementTest` ports iOS's `TripAIPresentationTests`).
//
// • NOTHING UNLESS PRESENT. The probe must say the server has the feature and the state must be `available` (the server's
//   switch lets this caller generate), or already hold drafts to show (a switch turned off later keeps reading, voting and
//   deciding working). Off, an ordinary user sees no change at all.
// • WHICH DRAFTS. Only `suggested` drafts, plus `discarded` ones (for Undo) when the person can decide; never an accepted
//   draft (it is an ordinary plan now), a `superseded` one, or a status this build doesn't know.
// • WHERE. A timed draft sits before the first plan that starts after it, on its stop and its day; an untimed draft goes to the
//   stop's Ideas.

/** A row of a day or of Ideas: a plan (by its [TimedPlan.id]) or a draft. */
public sealed interface TripAiRow {
    public data class Plan(
        val id: String,
    ) : TripAiRow

    public data class Draft(
        val draft: TripAiSuggestion,
    ) : TripAiRow
}

public object TripAiPlacement {
    /** Whether AI suggestions show at all (see the file header). */
    public fun shows(
        isAvailable: Boolean?,
        state: TripAiState?,
    ): Boolean {
        if (isAvailable != true || state == null) return false
        return state.available || state.shownSuggestions.isNotEmpty()
    }

    /** The drafts on [stop]: suggested ones, and discarded ones for someone who can decide (their Undo). */
    public fun visible(
        state: TripAiState?,
        stop: UUID,
    ): List<TripAiSuggestion> {
        if (state == null) return emptyList()
        return state.shownSuggestions.filter { draft ->
            draft.listId == stop &&
                when (draft.statusValue) {
                    TripAiSuggestionStatus.SUGGESTED -> true
                    TripAiSuggestionStatus.DISCARDED -> state.canManage
                    else -> false
                }
        }
    }

    /** The stop's drafts that belong in Ideas: the untimed ones, and any whose day the stop no longer has. */
    public fun ideaDrafts(
        drafts: List<TripAiSuggestion>,
        days: List<String>,
    ): List<TripAiSuggestion> = drafts.filter { it.startAt == null || it.dayDate == null || it.dayDate !in days }

    /**
     * The rows of [day] (null: Ideas) from the plans in the order shown and the stop's visible drafts. On a day, drafts of another
     * day or without a time are left out and a draft sits before the first timed plan that starts after it (several before the
     * same plan by start, then id); Ideas shows the plans first, then the drafts it is given ([ideaDrafts]).
     */
    public fun rows(
        plans: List<TimedPlan>,
        drafts: List<TripAiSuggestion>,
        day: String?,
    ): List<TripAiRow> {
        if (day == null) return plans.map { TripAiRow.Plan(it.id) } + drafts.sortedWith(order).map { TripAiRow.Draft(it) }
        val mine = drafts.filter { it.startAt != null && it.dayDate == day }.sortedWith(order)
        val before = HashMap<Int, MutableList<TripAiSuggestion>>()
        for (draft in mine) {
            val start = draft.startAt ?: continue
            val index = plans.indexOfFirst { plan -> plan.start?.let { it > start } ?: false }.let { if (it < 0) plans.size else it }
            before.getOrPut(index) { ArrayList() } += draft
        }
        val rows = ArrayList<TripAiRow>()
        plans.forEachIndexed { index, plan ->
            before[index]?.forEach { rows += TripAiRow.Draft(it) }
            rows += TripAiRow.Plan(plan.id)
        }
        before[plans.size]?.forEach { rows += TripAiRow.Draft(it) }
        return rows
    }

    /** Start, then creation, then id: the server's own order (an untimed draft last). */
    public val order: Comparator<TripAiSuggestion> =
        Comparator { a, b ->
            val byStart = (a.startAt ?: Instant.MAX).compareTo(b.startAt ?: Instant.MAX)
            if (byStart != 0) return@Comparator byStart
            val byCreated = a.createdAt.compareTo(b.createdAt)
            if (byCreated != 0) return@Comparator byCreated
            a.id.toString().compareTo(b.id.toString())
        }
}

public object TripAiDecisions {
    /** Owner or delegated admin (a local trip: the person): only they see Accept, Edit, Discard and the day actions. */
    public fun showsDecisions(state: TripAiState): Boolean = state.canManage

    /** A poll can be opened and closed on a shared trip by someone who can decide; a local draft has none. */
    public fun canPoll(state: TripAiState): Boolean = state.canManage && state.mode == TripAiMode.SHARED

    /** Members vote while a poll is open on a suggested shared draft, viewers too. */
    public fun canVote(
        state: TripAiState,
        draft: TripAiSuggestion,
    ): Boolean = state.mode == TripAiMode.SHARED && draft.pollOpen && draft.statusValue == TripAiSuggestionStatus.SUGGESTED

    /** The tallies line, only when there's a poll or a vote to report. */
    public fun tallies(
        state: TripAiState,
        draft: TripAiSuggestion,
    ): String? {
        if (state.mode != TripAiMode.SHARED || !(draft.pollOpen || draft.interested + draft.notInterested > 0)) return null
        return TripAiText.tallies(draft.interested, draft.notInterested, state.notVoted(draft))
    }

    /** A draft whose place or route isn't confirmed (or that went stale) asks before it is accepted. */
    public fun needsChecking(drafts: List<TripAiSuggestion>): Boolean = drafts.any { it.validationValue != TripAiValidation.CURRENT }

    /** Accept Day: every suggested draft of the stop on that day, at most the server's batch (the caller cuts it with [items]). */
    public fun dayDrafts(
        state: TripAiState,
        stop: UUID,
        day: String,
    ): List<TripAiSuggestion> =
        TripAiPlacement
            .visible(state, stop)
            .filter { it.statusValue == TripAiSuggestionStatus.SUGGESTED && it.dayDate == day }
            .sortedWith(TripAiPlacement.order)

    /** The discarded drafts of [day] a person who can decide may undo. */
    public fun discardedOn(
        state: TripAiState,
        stop: UUID,
        day: String,
    ): List<TripAiSuggestion> =
        TripAiPlacement.visible(state, stop).filter {
            it.statusValue == TripAiSuggestionStatus.DISCARDED &&
                it.dayDate == day
        }

    public fun items(
        drafts: List<TripAiSuggestion>,
        limit: Int,
    ): List<TripAiItem> = drafts.take(limit).map { TripAiItem(it.id, it.revision) }

    /** The conflict reply in words: each draft named with its reason, so the person knows which to move. */
    public fun conflictMessage(
        conflicts: List<TripAiConflict>,
        drafts: List<TripAiSuggestion>,
    ): String {
        val lines =
            conflicts.map { conflict ->
                val name = drafts.firstOrNull { it.id == conflict.suggestionId }?.name
                "${name ?: TripAiText.AI_SUGGESTION} ${TripAiText.conflictReason(conflict.reason)}"
            }
        return if (lines.isEmpty()) TripAiText.message(TripAiError.Conflict(emptyList())) else lines.joinToString("\n")
    }

    /** The vote a button sets: its own value, or none (taking the vote back) when it is the one already chosen. */
    public fun voteAfterTap(
        draft: TripAiSuggestion,
        tapped: TripAiVote,
    ): TripAiVote? = if (draft.myVoteValue == tapped) null else tapped
}

/** The words and times on a card. Names, places and reasons are the server's plain text: they are shown as typed. */
public object TripAiDraftText {
    /** "09:00 – 11:00" in the stop's zone (the reader's 12 or 24 hour clock); null for an Idea. */
    public fun timeRange(
        draft: TripAiSuggestion,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String? {
        val start = draft.startAt ?: return null
        val first = DueText.time(start, zone, locale, use24Hour)
        val end = draft.endAt ?: return first
        return "$first – ${DueText.time(end, zone, locale, use24Hour)}"
    }

    /** "Musée d'Orsay, 1 Rue de la Légion d'Honneur"; null without a place. */
    public fun placeLine(draft: TripAiSuggestion): String? {
        val place = draft.place ?: return null
        return listOfNotNull(place.name, place.address).filter { it.isNotEmpty() }.joinToString(", ")
    }

    /** "About 12 min walk, estimated at 10:00"; null without a travel time. */
    public fun travel(
        draft: TripAiSuggestion,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String? {
        val minutes = draft.travelMinutes ?: return null
        val checked = draft.routeCheckedAt?.let { DueText.time(it, zone, locale, use24Hour) }
        return TripAiText.travelEstimate(minutes, draft.travelMode, checked)
    }

    /** What TalkBack reads for the card: it says the draft isn't confirmed. */
    public fun accessibilityLabel(
        draft: TripAiSuggestion,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = TripAiText.cardLabel(draft.name, timeRange(draft, zone, locale, use24Hour))

    /** What follows the label: place, travel, reason, the unchecked notes (iOS `spoken`). */
    public fun spoken(
        draft: TripAiSuggestion,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val parts = ArrayList<String>()
        placeLine(draft)?.let(parts::add)
        travel(draft, zone, locale, use24Hour)?.let(parts::add)
        if (draft.reason.isNotEmpty()) parts += draft.reason
        if (draft.validationValue != TripAiValidation.CURRENT) parts += TripAiText.NEEDS_CHECKING
        parts += TripAiText.OPENING_HOURS_NOT_CHECKED
        return parts.joinToString(". ")
    }
}
