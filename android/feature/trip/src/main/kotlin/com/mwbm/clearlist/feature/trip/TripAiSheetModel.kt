package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.featureslogic.TripAiPreferenceDraft
import com.mwbm.clearlist.core.featureslogic.TripAiRegenerate
import com.mwbm.clearlist.core.featureslogic.TripAiRunResult
import com.mwbm.clearlist.core.featureslogic.TripAiScopeKind
import com.mwbm.clearlist.core.featureslogic.TripAiScopePlanner
import com.mwbm.clearlist.core.featureslogic.TripAiScopeProblem
import com.mwbm.clearlist.core.featureslogic.TripAiScopeResult
import com.mwbm.clearlist.core.featureslogic.TripAiSheetEntry
import com.mwbm.clearlist.core.featureslogic.TripAiSheetStep
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.network.TripAiConsentMode
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiPreferences
import com.mwbm.clearlist.core.network.TripAiQuestions
import com.mwbm.clearlist.core.network.TripAiRunStatus
import com.mwbm.clearlist.core.network.TripAiScope
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The Suggest Itinerary sheet's state machine (AI trips A3; iOS `TripAISheetModel`, ServicesTripAISheetModel.swift; the rules are
 * pure, in `:core:features-logic`'s `TripAiSheet.kt`). [step] goes scope, consent, questions, progress, done, and the model never
 * reaches the questions before the server has recorded a consent for the run ([consentGiven]), so the questions request (which carries
 * a local trip's snapshot) can't go out first. Every request goes through [TripAiSource.perform].
 *
 * - A person who already allowed this trip "always", or whose own questionnaire still holds a consent in force, skips the consent
 *   step; "always" sends the consent op quietly (a run needs one).
 * - Another admin's live run shows as progress with no way to start one ([runner]); Cancel Generation works for any admin.
 * - Closing the sheet during the questions cancels the questionnaire, so it doesn't block the trip's other admins.
 */
@Stable
internal class TripAiSheetModel(
    val trip: UUID,
    val openedAtStop: UUID?,
    private val source: TripAiSource,
    private val makeSnapshot: () -> TripAiSnapshot.Snapshot,
    private val hasUnsent: () -> Boolean = { false },
    private val memberName: (UUID) -> String? = { null },
    private val now: () -> Instant = Instant::now,
    /** How often the progress step reads the state (the store's own 30 s poll runs on top of it). */
    var pollInterval: Duration = PROGRESS_INTERVAL,
) {
    var snapshot: TripAiSnapshot.Snapshot by mutableStateOf(makeSnapshot())
        private set
    var planner: TripAiScopePlanner by mutableStateOf(TripAiScopePlanner(trip, snapshot))
        private set
    var waitingToSync: Boolean by mutableStateOf(hasUnsent())
        private set

    var step: TripAiSheetStep by mutableStateOf(TripAiSheetStep.SCOPE)
        private set
    var kind: TripAiScopeKind by mutableStateOf(TripAiScopeKind.WHOLE_TRIP)
    var day: String? by mutableStateOf(null)
    var selectedDays: Set<String> by mutableStateOf(emptySet())
        private set

    var runId: UUID? by mutableStateOf(null)
        private set
    var consentGiven: Boolean by mutableStateOf(false)
        private set
    var questions: TripAiQuestions? by mutableStateOf(null)
        private set
    var answers: TripAiPreferenceDraft by mutableStateOf(TripAiPreferenceDraft())
    var replace: Boolean by mutableStateOf(false)

    /** Stops the server named in `trip_incomplete`. */
    var incompleteFromServer: List<UUID> by mutableStateOf(emptyList())
        private set
    var result: TripAiRunResult? by mutableStateOf(null)
        private set
    var failure: String? by mutableStateOf(null)
        private set
    var working: Boolean by mutableStateOf(false)
        private set

    /** Another admin's live run (their account id), when there is one. */
    var runner: UUID? by mutableStateOf(null)
        private set

    private var lastGenerate: Pair<TripAiPreferences, List<UUID>>? = null

    /** Bumped whenever the store's state for the trip changes, so a screen reading [state] draws again. */
    private var held by mutableIntStateOf(0)

    init {
        val atStop = openedAtStop != null && openedAtStop != trip
        kind =
            if (atStop) {
                TripAiScopeKind.THIS_STOP
            } else if (planner.wholeTripFits) {
                TripAiScopeKind.WHOLE_TRIP
            } else {
                TripAiScopeKind.SELECTED_DAYS
            }
        day = planner.tripDays.firstOrNull()
        applyEntry()
    }

    // Reading

    val state: TripAiState? get() = held.let { source.held(trip) }

    /** Follows the store's state for the trip while the sheet shows (the sheet's own effect). */
    suspend fun follow() {
        source.state(trip).collect { held++ }
    }

    val scopeKinds: List<TripAiScopeKind> get() = planner.kinds(openedAtStop)

    val scopeResult: TripAiScopeResult get() = planner.resolve(kind, openedAtStop, day, selectedDays)

    val scope: TripAiScope? get() = (scopeResult as? TripAiScopeResult.Success)?.scope

    val problem: TripAiScopeProblem? get() = (scopeResult as? TripAiScopeResult.Failure)?.problem

    /** The stops to fix: the server's `trip_incomplete` ones, else the ones the scope itself lacks dates for. */
    val incompleteStops: List<UUID>
        get() {
            if (incompleteFromServer.isNotEmpty()) return incompleteFromServer
            return (problem as? TripAiScopeProblem.Incomplete)?.ids.orEmpty()
        }

    val canContinue: Boolean get() = scope != null && !waitingToSync && !working

    /** The drafts the new run would replace, for the scope chosen. */
    val replacements: List<TripAiSuggestion> get() = scope?.let { TripAiRegenerate.replaceable(state, it) }.orEmpty()

    val needsConsent: Boolean get() = TripAiSheetStep.needsConsentStep(state, now())

    /** "Sam is generating suggestions" (or the nameless words). */
    val otherRunText: String
        get() = runner?.let(memberName)?.let(TripAiText::someoneIsGenerating) ?: TripAiText.SOMEONE_ELSE_IS_GENERATING

    /** The trip as it stands now (also after the person fixed a stop): the days, the stops and the sync state. */
    fun refreshTrip() {
        snapshot = makeSnapshot()
        planner = TripAiScopePlanner(trip, snapshot)
        waitingToSync = hasUnsent()
        incompleteFromServer = emptyList()
        if (kind == TripAiScopeKind.WHOLE_TRIP && !planner.wholeTripFits && planner.tripDays.size > TripAiTaxonomy.MAX_SCOPE_DAYS) {
            kind = TripAiScopeKind.SELECTED_DAYS
        }
        if (day == null || day !in planner.tripDays) day = planner.tripDays.firstOrNull()
        selectedDays = selectedDays.intersect(planner.tripDays.toSet())
    }

    /** Only whether the trip's changes have reached the server (the scope step checks this every couple of seconds). */
    fun refreshSync() {
        waitingToSync = hasUnsent()
    }

    /** "Selected Days": add or take away a day (at most 7). */
    fun toggle(day: String) {
        if (day in selectedDays) {
            selectedDays = selectedDays - day
        } else if (planner.canSelect(day, selectedDays)) {
            selectedDays = selectedDays + day
        }
    }

    // Moving on

    /** The scope step's Next. */
    suspend fun next() {
        val scope = scope
        if (step != TripAiSheetStep.SCOPE || scope == null || waitingToSync || working) return
        failure = null
        incompleteFromServer = emptyList()
        if (needsConsent) {
            step = TripAiSheetStep.CONSENT
            return
        }
        val open = state?.let { TripAiSheetStep.openQuestionnaire(it, now()) }
        if (open != null) {
            runId = open.id
            consentGiven = true
            askQuestions(scope)
        } else {
            record(TripAiConsentMode.ALWAYS, scope)
        }
    }

    /** Allow Once / Always Allow for This Trip. */
    suspend fun allow(mode: TripAiConsentMode) {
        val scope = scope
        if (step != TripAiSheetStep.CONSENT || scope == null || working) return
        failure = null
        record(mode, scope)
    }

    /** Records the consent (which opens the run), then asks for the questions. */
    private suspend fun record(
        mode: TripAiConsentMode,
        scope: TripAiScope,
    ) {
        working = true
        try {
            if (source.perform(TripAiAction.Consent(mode), trip) { null } == null) return fail()
            held++
            val run = state?.run
            if (run == null || !run.mine || run.statusValue != TripAiRunStatus.QUESTIONS) return fail()
            runId = run.id
            consentGiven = true
            askQuestions(scope)
        } finally {
            working = false
        }
    }

    private suspend fun askQuestions(scope: TripAiScope) {
        // Never before a consent recorded for this run.
        val id = runId
        if (!consentGiven || id == null) return
        working = true
        try {
            val snapshot = makeSnapshot
            val outcome = source.perform(TripAiAction.Questions(id, scope), trip) { snapshot().json }
            held++
            val found = outcome?.questions ?: return fail()
            questions = found
            answers = answers.restrictedTo(found)
            step = TripAiSheetStep.QUESTIONS
        } finally {
            working = false
        }
    }

    /** Generate Suggestions. */
    suspend fun generate() {
        val id = runId
        if (step != TripAiSheetStep.QUESTIONS || !consentGiven || id == null || scope == null || !answers.canGenerate || working) return
        failure = null
        val preferences = answers.preferences
        val ids = if (replace) replacements.map { it.id } else emptyList()
        working = true
        try {
            val snapshot = makeSnapshot
            val outcome = source.perform(TripAiAction.Generate(id, preferences, ids), trip) { snapshot().json }
            held++
            if (outcome == null) return fail()
            lastGenerate = preferences to ids
            result = null
            step = TripAiSheetStep.PROGRESS
            syncFromState()
        } finally {
            working = false
        }
    }

    /** Cancel Generation (the caller's own run or another admin's). */
    suspend fun cancelGeneration() {
        if (step != TripAiSheetStep.PROGRESS || working) return
        val id = runId ?: state?.run?.id ?: return
        working = true
        try {
            if (source.perform(TripAiAction.Cancel(id), trip) { null } == null) return fail()
            held++
            syncFromState(cancelled = true)
        } finally {
            working = false
        }
    }

    /** The sheet closes: a questionnaire nobody will answer stops blocking the trip's other admins. */
    suspend fun abandon() {
        val id = runId
        if ((step != TripAiSheetStep.QUESTIONS && step != TripAiSheetStep.CONSENT) || !consentGiven || id == null) return
        source.perform(TripAiAction.Cancel(id), trip) { null }
    }

    /** Try Again after a failed run: the same answers when this sheet has them and the consent still holds, else from the start. */
    suspend fun retry() {
        if (step != TripAiSheetStep.DONE || result !is TripAiRunResult.Failed) return
        val last = lastGenerate
        val id = runId
        if (last == null || !consentGiven || id == null) return restart()
        working = true
        try {
            val snapshot = makeSnapshot
            val outcome = source.perform(TripAiAction.Generate(id, last.first, last.second), trip) { snapshot().json }
            held++
            if (outcome == null) {
                if (source.error(trip) is TripAiError.ConsentRequired) restart()
                return fail()
            }
            result = null
            step = TripAiSheetStep.PROGRESS
            syncFromState()
        } finally {
            working = false
        }
    }

    /** Back to the scope with nothing carried over. */
    fun restart() {
        step = TripAiSheetStep.SCOPE
        runId = null
        consentGiven = false
        questions = null
        result = null
        lastGenerate = null
        runner = null
        refreshTrip()
        applyEntry()
    }

    // Progress

    /** Reads the state again and follows the run (the progress step's loop). */
    suspend fun poll() {
        source.refresh(trip)
        held++
        syncFromState()
    }

    /** The progress step's loop: reads the state until the run ends or the step changes. */
    suspend fun watch() {
        while (step == TripAiSheetStep.PROGRESS && currentCoroutineContext().isActive) {
            delay(pollInterval)
            poll()
        }
    }

    private fun applyEntry() {
        when (val entry = TripAiSheetEntry.of(state)) {
            TripAiSheetEntry.Start -> runner = null
            is TripAiSheetEntry.Mine -> {
                runner = null
                runId = entry.run.id
                consentGiven = true
                step = TripAiSheetStep.PROGRESS
            }
            is TripAiSheetEntry.SomeoneElse -> {
                runner = entry.runner
                step = TripAiSheetStep.PROGRESS
            }
        }
    }

    /**
     * Follows the held state on the progress step: a ready run ends in the done step with what it made; another admin's run that has
     * ended returns to the scope.
     */
    private fun syncFromState(cancelled: Boolean = false) {
        if (step != TripAiSheetStep.PROGRESS) return
        val run = state?.run
        if (runner != null) {
            val live = run?.statusValue == TripAiRunStatus.GENERATING || run?.statusValue == TripAiRunStatus.QUESTIONS
            if (run != null && live && !run.mine) return
            runner = null
            restart()
            return
        }
        if (run == null || run.id != runId) {
            if (cancelled) {
                result = TripAiRunResult.Cancelled
                step = TripAiSheetStep.DONE
            }
            return
        }
        result =
            when (run.statusValue) {
                TripAiRunStatus.GENERATING, TripAiRunStatus.QUESTIONS, null -> return
                TripAiRunStatus.READY -> {
                    val fresh =
                        state?.suggestions.orEmpty().count {
                            it.statusValue == TripAiSuggestionStatus.SUGGESTED && !it.createdAt.isBefore(run.createdAt)
                        }
                    TripAiRunResult.Ready(fresh)
                }
                TripAiRunStatus.CANCELLED -> TripAiRunResult.Cancelled
                TripAiRunStatus.FAILED -> TripAiRunResult.Failed(TripAiText.runError(run.error))
                TripAiRunStatus.EXPIRED -> TripAiRunResult.Failed(TripAiText.runError("consent_revoked"))
            }
        step = TripAiSheetStep.DONE
    }

    private fun fail() {
        val error = source.error(trip)
        failure = error?.message ?: TripAiText.TRY_AGAIN
        when (error) {
            is TripAiError.TripIncomplete -> {
                incompleteFromServer = error.listIds
                step = TripAiSheetStep.SCOPE
            }
            TripAiError.ConsentRequired, is TripAiError.ScopeInvalid, TripAiError.RunNotFound -> {
                restart()
                failure = error.message
            }
            is TripAiError.RunActive -> applyEntry()
            TripAiError.TripChanged -> refreshTrip()
            // A questions request that failed after the consent went through: back to the scope, where Next picks the same
            // questionnaire up.
            else -> if (step == TripAiSheetStep.CONSENT && consentGiven) step = TripAiSheetStep.SCOPE
        }
    }

    companion object {
        val PROGRESS_INTERVAL: Duration = 4.seconds

        /** How often the scope step checks that the trip's changes have reached the server. */
        val SYNC_INTERVAL: Duration = 2.seconds
    }
}
