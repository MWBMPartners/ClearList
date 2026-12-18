package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.network.GroupAdminText
import com.mwbm.clearlist.core.network.TripAiPreferences
import com.mwbm.clearlist.core.network.TripAiQuestions
import com.mwbm.clearlist.core.network.TripAiRun
import com.mwbm.clearlist.core.network.TripAiRunStatus
import com.mwbm.clearlist.core.network.TripAiScope
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiText
import java.time.Instant
import java.util.UUID

// The rules of the Suggest Itinerary sheet and of the trip-admin rows (AI trips A3; iOS UtilitiesTripAISheet.swift), pure so the tests
// pass plain values in. No Compose and no store.
//
// • STEPS. scope, consent (skipped while the trip's consent is "always", or this run's consent is still in force), questions,
//   progress, done. The sheet never reaches the questions before consent: the model gets there only after the server accepted a
//   consent for the run.
// • SCOPE. What a run reads: the planning stops of the chosen part of the trip (the stops with no stop below them), at most 10,
//   and at most 7 days. A stop without dates can't be planned: it is named so it can be fixed. The days are the snapshot's own
//   (`Node.startDate..endDate`, in the stop's zone), so the app and the server agree on them.
// • PREFERENCES. Every control stays inside the bounds of §3.3, so the server's `invalid_preferences` can't happen from the form.
// • ADMINS. Which badge and which actions a member's row shows, by the viewer's role.

/** The steps of the sheet. */
public enum class TripAiSheetStep {
    SCOPE,
    CONSENT,
    QUESTIONS,
    PROGRESS,
    DONE,
    ;

    public companion object {
        /**
         * Whether the sheet asks for consent after the scope: not while the trip's consent is "always", nor while an earlier
         * questionnaire of this person still holds a consent in force.
         */
        public fun needsConsentStep(
            state: TripAiState?,
            now: Instant,
        ): Boolean {
            if (state == null) return true
            if (state.consent.always) return false
            return openQuestionnaire(state, now) == null
        }

        /** The caller's own questionnaire whose consent is still in force (`consentExpiresAt` is only there for the caller's run). */
        public fun openQuestionnaire(
            state: TripAiState,
            now: Instant,
        ): TripAiRun? {
            val run = state.run ?: return null
            val until = run.consentExpiresAt ?: return null
            return run.takeIf { it.mine && it.statusValue == TripAiRunStatus.QUESTIONS && until.isAfter(now) }
        }
    }
}

/** What the sheet starts as, from the trip's held state. */
public sealed interface TripAiSheetEntry {
    /** Nothing is running: choose a scope. */
    public data object Start : TripAiSheetEntry

    /** The caller's own generation is running (started on another device, or before the sheet was closed). */
    public data class Mine(
        val run: TripAiRun,
    ) : TripAiSheetEntry

    /** Another admin's run is live: the sheet shows it, with no Generate button. */
    public data class SomeoneElse(
        val runner: UUID,
        val run: TripAiRun,
    ) : TripAiSheetEntry

    public companion object {
        public fun of(state: TripAiState?): TripAiSheetEntry {
            val run = state?.run ?: return Start
            return when (run.statusValue) {
                TripAiRunStatus.GENERATING -> if (run.mine) Mine(run) else SomeoneElse(run.requestedBy, run)
                TripAiRunStatus.QUESTIONS -> if (run.mine) Start else SomeoneElse(run.requestedBy, run)
                else -> Start
            }
        }
    }
}

/** How a finished run reads in the done step. */
public sealed interface TripAiRunResult {
    public data class Ready(
        val count: Int,
    ) : TripAiRunResult

    public data object Cancelled : TripAiRunResult

    public data class Failed(
        val text: String,
    ) : TripAiRunResult
}

public enum class TripAiScopeKind(
    public val raw: String,
) {
    WHOLE_TRIP("wholeTrip"),
    THIS_STOP("thisStop"),
    THIS_DAY("thisDay"),
    SELECTED_DAYS("selectedDays"),
    ;

    public val title: String
        get() =
            when (this) {
                WHOLE_TRIP -> TripAiText.SCOPE_WHOLE_TRIP
                THIS_STOP -> TripAiText.SCOPE_THIS_STOP
                THIS_DAY -> TripAiText.SCOPE_THIS_DAY
                SELECTED_DAYS -> TripAiText.SCOPE_SELECTED_DAYS
            }
}

public sealed interface TripAiScopeProblem {
    /** More than 7 days. */
    public data class TooManyDays(
        val count: Int,
    ) : TripAiScopeProblem

    /** More than 10 stops. */
    public data class TooManyStops(
        val count: Int,
    ) : TripAiScopeProblem

    /** Nothing with dates to plan. */
    public data object NoDays : TripAiScopeProblem

    /** Stops in scope without dates (or a place to read them in): they have to be fixed first. */
    public data class Incomplete(
        val ids: List<UUID>,
    ) : TripAiScopeProblem

    /** "Selected Days" with no day chosen. */
    public data object NothingChosen : TripAiScopeProblem
}

/** What a scope choice resolves to: the scope to send, or why it can't be sent. */
public sealed interface TripAiScopeResult {
    public data class Success(
        val scope: TripAiScope,
    ) : TripAiScopeResult

    public data class Failure(
        val problem: TripAiScopeProblem,
    ) : TripAiScopeResult

    public val isSuccess: Boolean get() = this is Success
}

/** The planning stops and days of one trip's snapshot, and what each scope choice resolves to. */
public class TripAiScopePlanner(
    public val trip: UUID,
    snapshot: TripAiSnapshot.Snapshot,
) {
    public val nodes: List<TripAiSnapshot.Node> = snapshot.nodes

    private val byId: Map<UUID, TripAiSnapshot.Node> = nodes.associateByFirst()

    private fun List<TripAiSnapshot.Node>.associateByFirst(): Map<UUID, TripAiSnapshot.Node> {
        val out = LinkedHashMap<UUID, TripAiSnapshot.Node>()
        for (node in this) out.putIfAbsent(node.id, node)
        return out
    }

    public fun name(id: UUID): String = byId[id]?.name ?: ""

    /** The stops a run plans: nodes with nothing below them (the trip itself when it has no stops). */
    public val planningStops: List<TripAiSnapshot.Node> =
        run {
            val parents = nodes.mapNotNull { it.parentId }.toSet()
            nodes.filter { it.id !in parents }
        }

    /** The planning stops at or below [id]. */
    public fun planningStops(id: UUID): List<TripAiSnapshot.Node> {
        val below = mutableSetOf(id)
        var grew = true
        while (grew) {
            grew = false
            for (node in nodes) if (node.parentId?.let(below::contains) == true && below.add(node.id)) grew = true
        }
        return planningStops.filter { it.id in below }
    }

    /** The days of a node: its first to its last date ([TripTime.DAY_LIMIT] at most); none without a start. */
    public fun days(node: TripAiSnapshot.Node): List<String> {
        val start = node.startDate?.takeIf { TripTime.parseDay(it) != null } ?: return emptyList()
        val end = node.endDate?.takeIf { TripTime.parseDay(it) != null } ?: start
        val out = ArrayList<String>()
        var day = start
        while (day <= end && out.size < TripTime.DAY_LIMIT) {
            out += day
            day = TripCalendar.addingDays(1, day) ?: break
        }
        return out
    }

    /** Every day the planning stops cover, sorted. */
    public val tripDays: List<String> = days(planningStops)

    /** The days a stop-scoped or whole-trip run covers. */
    public fun days(stops: List<TripAiSnapshot.Node>): List<String> = stops.flatMap(::days).toSet().sorted()

    /** Whether "Whole Trip" can be chosen at all: no more than 7 days and 10 stops. */
    public val wholeTripFits: Boolean =
        tripDays.isNotEmpty() && tripDays.size <= TripAiTaxonomy.MAX_SCOPE_DAYS && planningStops.size <= TripAiTaxonomy.MAX_SCOPE_STOPS

    /** The scope kinds on offer: "This Stop" only from a stop. */
    public fun kinds(openedAtStop: UUID?): List<TripAiScopeKind> =
        TripAiScopeKind.entries.filter { it != TripAiScopeKind.THIS_STOP || (openedAtStop != null && openedAtStop != trip) }

    /** What a choice sends, or why it can't. */
    public fun resolve(
        kind: TripAiScopeKind,
        stop: UUID?,
        day: String?,
        selected: Set<String>,
    ): TripAiScopeResult =
        when (kind) {
            TripAiScopeKind.WHOLE_TRIP -> fromStops(planningStops)
            TripAiScopeKind.THIS_STOP -> if (stop == null) failure(TripAiScopeProblem.NoDays) else fromStops(planningStops(stop))
            TripAiScopeKind.THIS_DAY -> if (day == null) failure(TripAiScopeProblem.NoDays) else fromDays(listOf(day))
            TripAiScopeKind.SELECTED_DAYS ->
                if (selected.isEmpty()) failure(TripAiScopeProblem.NothingChosen) else fromDays(selected.sorted())
        }

    private fun failure(problem: TripAiScopeProblem): TripAiScopeResult = TripAiScopeResult.Failure(problem)

    private fun fromStops(stops: List<TripAiSnapshot.Node>): TripAiScopeResult {
        val missing = stops.filter { days(it).isEmpty() }.map { it.id }
        if (missing.isNotEmpty()) return failure(TripAiScopeProblem.Incomplete(missing))
        val days = days(stops)
        if (days.isEmpty()) return failure(TripAiScopeProblem.NoDays)
        if (days.size > TripAiTaxonomy.MAX_SCOPE_DAYS) return failure(TripAiScopeProblem.TooManyDays(days.size))
        if (stops.size > TripAiTaxonomy.MAX_SCOPE_STOPS) return failure(TripAiScopeProblem.TooManyStops(stops.size))
        return TripAiScopeResult.Success(TripAiScope(stops.map { it.id }, days))
    }

    private fun fromDays(chosen: List<String>): TripAiScopeResult {
        if (chosen.size > TripAiTaxonomy.MAX_SCOPE_DAYS) return failure(TripAiScopeProblem.TooManyDays(chosen.size))
        val covering = planningStops.filter { stop -> days(stop).any(chosen::contains) }
        if (covering.isEmpty()) {
            // Days no stop has: stops without dates are the reason when there are any.
            val missing = planningStops.filter { days(it).isEmpty() }.map { it.id }
            return failure(if (missing.isEmpty()) TripAiScopeProblem.NoDays else TripAiScopeProblem.Incomplete(missing))
        }
        if (covering.size > TripAiTaxonomy.MAX_SCOPE_STOPS) return failure(TripAiScopeProblem.TooManyStops(covering.size))
        return TripAiScopeResult.Success(TripAiScope(covering.map { it.id }, chosen))
    }

    /** Whether another day can be added to a "Selected Days" choice: at most 7, each a day the trip has. */
    public fun canSelect(
        day: String,
        selected: Set<String>,
    ): Boolean = day in selected || selected.size < TripAiTaxonomy.MAX_SCOPE_DAYS
}

public object TripAiRegenerate {
    /**
     * The suggested drafts a new run for [scope] would replace: still waiting for a decision, on a stop of the scope, untimed or on
     * one of its days. Accepted drafts are plans now and are never replaced. At most 50 (the server's `replaceIds` bound), oldest first.
     */
    public fun replaceable(
        state: TripAiState?,
        scope: TripAiScope,
    ): List<TripAiSuggestion> {
        if (state == null) return emptyList()
        val stops = scope.listIds.toSet()
        val days = scope.days.toSet()
        val drafts =
            state.suggestions.filter { draft ->
                draft.statusValue == TripAiSuggestionStatus.SUGGESTED &&
                    draft.listId in stops &&
                    (draft.dayDate?.let(days::contains) ?: true)
            }
        return drafts
            .sortedWith(compareBy<TripAiSuggestion>({ it.createdAt }, { it.id.toString().uppercase() }))
            .take(TripAiTaxonomy.MAX_REPLACE_IDS)
    }
}

/** The form's answers, kept inside the server's bounds by construction (`preferences.isValid`). */
public data class TripAiPreferenceDraft(
    val interests: Set<String> = emptySet(),
    val transport: Set<String> = setOf("walk"),
    val pace: String = "balanced",
    val budget: String = "medium",
    val startHour: Int = 9,
    val endHour: Int = 18,
    val maxWalkMinutes: Int = 60,
    val avoid: Set<String> = emptySet(),
    val children: Boolean = false,
    val stepFree: Boolean = false,
    val meals: Boolean = false,
) {
    /** The latest end of the day this start allows: from two hours after the start to 23. */
    public val endHours: IntRange get() = endHours(startHour)

    public fun withStartHour(hour: Int): TripAiPreferenceDraft {
        val start = hour.coerceIn(START_HOURS.first, START_HOURS.last)
        val ends = endHours(start)
        return copy(startHour = start, endHour = endHour.coerceIn(ends.first, ends.last))
    }

    public fun withEndHour(hour: Int): TripAiPreferenceDraft = copy(endHour = hour.coerceIn(endHours.first, endHours.last))

    public fun withMaxWalk(minutes: Int): TripAiPreferenceDraft = copy(maxWalkMinutes = (minutes.coerceIn(0, 240) / 15) * 15)

    /** Transport needs at least one way to get around. */
    public fun toggleTransport(id: String): TripAiPreferenceDraft =
        when {
            id in transport -> if (transport.size > 1) copy(transport = transport - id) else this
            id in TripAiTaxonomy.transports -> copy(transport = transport + id)
            else -> this
        }

    public fun toggleInterest(id: String): TripAiPreferenceDraft =
        when {
            id in interests -> copy(interests = interests - id)
            id in TripAiTaxonomy.interests -> copy(interests = interests + id)
            else -> this
        }

    public fun toggleAvoid(id: String): TripAiPreferenceDraft =
        when {
            id in avoid -> copy(avoid = avoid - id)
            id in TripAiTaxonomy.avoids && avoid.size < MAX_AVOID -> copy(avoid = avoid + id)
            else -> this
        }

    /** Drops an answer the server's questions no longer offer. */
    public fun restrictedTo(questions: TripAiQuestions): TripAiPreferenceDraft =
        copy(interests = interests.intersect(questions.interests.toSet()), avoid = avoid.intersect(questions.avoid.toSet()))

    /** The wire form, each list in the taxonomy's order. */
    public val preferences: TripAiPreferences
        get() =
            TripAiPreferences(
                interests = TripAiTaxonomy.interests.filter(interests::contains),
                transport = TripAiTaxonomy.transports.filter(transport::contains),
                pace = pace,
                budget = budget,
                startHour = startHour,
                endHour = endHour,
                maxWalkMinutes = maxWalkMinutes,
                avoid = TripAiTaxonomy.avoids.filter(avoid::contains),
                children = children,
                stepFree = stepFree,
                meals = meals,
            )

    /** At least one interest, and everything else is within bounds already. */
    public val canGenerate: Boolean get() = preferences.isValid

    public companion object {
        public val START_HOURS: IntRange = 6..20
        public val WALK_STEPS: List<Int> = (0..240 step 15).toList()
        public const val MAX_AVOID: Int = 5

        /** The longest a day may run is from the start to 23; the shortest is two hours. */
        public fun endHours(start: Int): IntRange = (start + 2)..23
    }
}

public object TripAiAdminRules {
    public enum class Action { MAKE, REMOVE, STEP_DOWN }

    /**
     * The member rows' badges, actions and the privacy row show when the server has the feature and either the switch is on for
     * this person or some admin already exists (so a switch turned off later keeps admins removable).
     */
    public fun shows(
        isAvailable: Boolean?,
        state: TripAiState?,
    ): Boolean {
        if (isAvailable != true || state == null) return false
        return state.available || delegatedAdmins(state).isNotEmpty()
    }

    /** The admins other than the owner (who always is one). */
    public fun delegatedAdmins(state: TripAiState): List<UUID> = state.adminIds.filter { it != state.ownerId }

    public fun isAdmin(
        userId: String,
        state: TripAiState,
    ): Boolean {
        val id = userId.lowercase()
        return id == TripAiStamp.lower(state.ownerId) || state.adminIds.any { TripAiStamp.lower(it) == id }
    }

    /** "Owner · Admin" for the owner, "Admin" for the others, nothing for a member who isn't one. */
    public fun badge(
        userId: String,
        state: TripAiState,
    ): String? {
        if (userId.lowercase() == TripAiStamp.lower(state.ownerId)) return TripAiText.OWNER_ADMIN
        return if (isAdmin(userId, state)) TripAiText.ADMIN else null
    }

    /**
     * What the viewer ([me]) can do to a member's row. The owner is never changed; an admin steps down on their own row; only the owner
     * makes and removes admins (since `20261217120000`; a delegated admin touches no admin); editors and viewers get nothing.
     */
    public fun actions(
        member: String,
        role: String,
        me: String?,
        state: TripAiState,
    ): List<Action> {
        val id = member.lowercase()
        if (id == TripAiStamp.lower(state.ownerId)) return emptyList()
        val isMe = id == (me ?: "").lowercase()
        val admin = isAdmin(id, state)
        if (isMe) return if (admin) listOf(Action.STEP_DOWN) else emptyList()
        if (TripAiStamp.lower(state.ownerId) != (me ?: "").lowercase()) return emptyList()
        if (admin) return listOf(Action.REMOVE)
        return if (state.available && (role == "editor" || role == "viewer")) listOf(Action.MAKE) else emptyList()
    }

    public fun title(action: Action): String =
        when (action) {
            Action.MAKE -> TripAiText.MAKE_TRIP_ADMIN
            Action.REMOVE -> TripAiText.REMOVE_ADMIN
            Action.STEP_DOWN -> TripAiText.STEP_DOWN_AS_ADMIN
        }

    /** A confirmation's words. */
    public data class Confirmation(
        val title: String,
        val message: String,
    )

    /** The confirmation: its title and its message. Promoting a viewer says they'll also edit plans. */
    public fun confirmation(
        action: Action,
        name: String,
        role: String,
    ): Confirmation =
        when (action) {
            Action.MAKE -> {
                val note = if (role == "viewer") " " + TripAiText.VIEWER_BECOMES_EDITOR else ""
                Confirmation(TripAiText.makeAdminTitle(name), TripAiText.ADMIN_POWERS + note)
            }
            Action.REMOVE -> Confirmation(TripAiText.removeAdminTitle(name), TripAiText.REMOVE_ADMIN_NOTE)
            Action.STEP_DOWN -> Confirmation(TripAiText.STEP_DOWN_TITLE, TripAiText.STEP_DOWN_NOTE)
        }

    /** The confirmation on a plain shared list or a group, where admins aren't about AI planning (iOS `GroupText.confirmation`, P2). */
    public fun groupConfirmation(
        action: Action,
        name: String,
        role: String,
    ): Confirmation =
        when (action) {
            Action.MAKE ->
                Confirmation(
                    GroupAdminText.makeAdminTitle(name),
                    GroupAdminText.ADMIN_POWERS + if (role == "viewer") " " + GroupAdminText.VIEWER_BECOMES_EDITOR else "",
                )
            Action.REMOVE -> Confirmation(GroupAdminText.removeAdminTitle(name), GroupAdminText.REMOVE_ADMIN_NOTE)
            Action.STEP_DOWN -> Confirmation(GroupAdminText.STEP_DOWN_TITLE, GroupAdminText.STEP_DOWN_NOTE)
        }

    /** The "AI Planning Privacy" row: the caller's own permission for this trip, shown while it is "always". */
    public fun showsPrivacyRow(
        isAvailable: Boolean?,
        state: TripAiState?,
    ): Boolean = isAvailable == true && state?.consent?.always == true
}

public object TripAiSheetRules {
    /**
     * Signed in, the server has the feature, the switch is on for this person and they can manage (owner or admin) a trip they can
     * edit.
     */
    public fun showsSparkle(
        signedIn: Boolean,
        isAvailable: Boolean?,
        state: TripAiState?,
        readOnly: Boolean,
    ): Boolean {
        if (!signedIn || readOnly || isAvailable != true || state == null) return false
        return state.available && state.canManage
    }

    /** The words under a scope that can't be chosen. */
    public fun message(problem: TripAiScopeProblem): String =
        when (problem) {
            is TripAiScopeProblem.TooManyDays -> TripAiText.SCOPE_TOO_MANY_DAYS
            is TripAiScopeProblem.TooManyStops -> TripAiText.SCOPE_TOO_MANY_STOPS
            TripAiScopeProblem.NoDays -> TripAiText.SCOPE_NO_DAYS
            is TripAiScopeProblem.Incomplete -> TripAiText.FIX_STOPS_TITLE
            TripAiScopeProblem.NothingChosen -> TripAiText.SCOPE_NOTHING_CHOSEN
        }
}
