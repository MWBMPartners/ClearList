package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.TripAiAdmins
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.network.TripAiConsentMode
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiPreferences
import com.mwbm.clearlist.core.network.TripAiQuestions
import com.mwbm.clearlist.core.network.TripAiScope
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiVote
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// AI trip suggestions' state, per account and trip (AI trips A1; iOS ServicesTripAIStore.swift; API_CONTRACT §3.22), modelled on
// [SharedVotes]: server state, not Room.
//
// • AVAILABILITY. Once per signed-in session the store asks the state RPC about the zero uuid: 200 (or a 403, which only an
//   existing function gives) means the server has the feature, 404 `PGRST202` means it doesn't and every AI control stays hidden.
//   An inconclusive answer is asked again.
// • STATE. The last state of each trip is held and cached in `cacheDir/trip-ai/<account>/<trip>.json` (the state object as the
//   server sent it, re-encoded), so a trip shows its suggestions offline. A reply older than the one held (`serverTime`) is
//   dropped, so a slow poll can't undo an action's answer.
// • POLLING. A trip on screen is polled through the cheap state RPC (no realtime): every 30 s while a run is generating or a poll
//   is open, else every 120 s. One poller per trip however many screens ask, none for a trip off screen, signed out, or on a server
//   without the feature.
// • ACTIONS. [TripAiStore.perform] is online-only (a mutation never queues). It decides from the trip's held `state.mode` whether
//   the trip's snapshot goes: only a local trip's, only for `questions`, `generate`, `accept` and `edit`, and the snapshot is built
//   only then, so nothing leaves the device before consent (`consent` and `cancel` carry none, whatever the mode). After a refusal
//   the state is read again instead of retrying.
// • LOCAL TRIPS. A fresh state of a local trip is handed to [TripAiStore.onLocalState] (the screens apply accepted drafts through
//   [TripAiLocalApply]).
// • ACCOUNT. Sign-out, an account switch or an account's deletion drops every state, the cache and the applied ledgers.

/** How often a visible trip is polled. */
public object TripAiPolling {
    public val active: Duration = 30.seconds
    public val idle: Duration = 120.seconds

    /** 30 s while a run is generating or a poll is open on the trip, else 120 s. */
    public fun interval(state: TripAiState?): Duration =
        if (state != null && (state.run?.isGenerating == true || state.polling)) active else idle
}

/** What a person can ask of a trip's AI planning (everything the screens do except reading). */
public sealed interface TripAiAction {
    /** The ops that take the trip's snapshot when the trip is local (§3.30). `consent` and `cancel` never do. */
    public val takesSnapshot: Boolean get() = this is Questions || this is Generate || this is Accept || this is Edit

    /**
     * The same request with the person's yes to unchecked places and travel times (`checks_required`, §3.30; iOS
     * `acknowledgingChecks`): only `accept` and `edit` carry it.
     */
    public val acknowledgingChecks: TripAiAction
        get() =
            when (this) {
                is Accept -> copy(acknowledgeChecks = true)
                is Edit -> copy(acknowledgeChecks = true)
                else -> this
            }

    public data class Vote(
        val suggestion: UUID,
        val revision: Int,
        val value: TripAiVote?,
    ) : TripAiAction

    public data class Poll(
        val suggestion: UUID,
        val revision: Int,
        val open: Boolean,
    ) : TripAiAction

    public data class Discard(
        val items: List<TripAiItem>,
    ) : TripAiAction

    public data class Restore(
        val suggestion: UUID,
        val revision: Int,
    ) : TripAiAction

    public data object RevokeConsent : TripAiAction

    public data class SetAdmin(
        val member: UUID,
        val enabled: Boolean,
    ) : TripAiAction

    public data class Consent(
        val mode: TripAiConsentMode,
    ) : TripAiAction

    public data class Questions(
        val run: UUID,
        val scope: TripAiScope,
    ) : TripAiAction

    public data class Generate(
        val run: UUID,
        val preferences: TripAiPreferences,
        val replaceIds: List<UUID>,
    ) : TripAiAction

    public data class Cancel(
        val run: UUID,
    ) : TripAiAction

    public data class Accept(
        val items: List<TripAiItem>,
        val acknowledgeChecks: Boolean,
    ) : TripAiAction

    public data class Edit(
        val suggestion: UUID,
        val revision: Int,
        val changes: TripAiChanges,
        val acknowledgeChecks: Boolean,
    ) : TripAiAction
}

/** What an action returned besides the state, which the store holds. */
public data class TripAiOutcome(
    val questions: TripAiQuestions? = null,
    /** Suggestion id → the new plan's id (`accept`). */
    val acceptedItemIds: Map<UUID, UUID> = emptyMap(),
    val revoked: Boolean? = null,
    val admins: TripAiAdmins? = null,
)

/**
 * The state cache (`cacheDir/trip-ai/<account>/<trip>.json`; iOS `writeCache`/`loadCache`): `{"v":1,"scope","fetchedAt","state":{…}}`,
 * the state as the server sent it (13 keys), written after each held state and read when a trip opens with nothing in memory.
 * Another account's cache, another trip's, or another version's is never read.
 */
public class TripAiCache(
    private val directory: File,
) {
    public fun file(
        scope: String,
        trip: UUID,
    ): File = File(File(directory, scope), "${TripAiStamp.lower(trip)}.json")

    public fun write(
        scope: String,
        trip: UUID,
        fetchedAt: Long,
        state: TripAiState,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("fetchedAt", fetchedAt)
                put("state", state.toJson())
            }
        writeAtomically(file(scope, trip), json.toString())
    }

    public fun read(
        scope: String,
        trip: UUID,
    ): TripAiState? {
        if (scope == ClearList.GUEST_SCOPE) return null
        val json = readJson(file(scope, trip)) ?: return null
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return null
        val state = json["state"] as? JsonObject ?: return null
        return try {
            TripAiState.from(state).takeIf { it.tripId == trip }
        } catch (_: TripAiError) {
            null
        }
    }

    /** Every account's cache (sign-out, an account switch, account deletion). */
    public fun clear() {
        directory.deleteRecursively()
    }

    public companion object {
        public const val VERSION: Long = 1
        public const val DIRECTORY_NAME: String = "trip-ai"
    }
}

/**
 * The ids of the plans already inserted for a local trip's accepted drafts, per account and trip (iOS `TripAILedger`): the
 * preference `clearlist.trip-ai.<account>.<trip>.applied`, a JSON array of lowercase ids.
 */
public object TripAiLedger {
    public const val PREFIX: String = "clearlist.trip-ai."

    public fun key(
        scope: String,
        trip: UUID,
    ): String = "$PREFIX$scope.${TripAiStamp.lower(trip)}.applied"

    public fun load(
        prefs: PreferenceStore,
        scope: String,
        trip: UUID,
    ): Set<String> =
        try {
            (prefs.getString(key(scope, trip))?.let(SyncJson::parseToJsonElement) as? JsonArray)
                .orEmpty()
                .mapNotNull { BillWire.string(it) }
                .toSet()
        } catch (_: IllegalArgumentException) {
            emptySet()
        }

    public fun save(
        prefs: PreferenceStore,
        scope: String,
        trip: UUID,
        ledger: Set<String>,
    ) {
        val elements: List<JsonElement> = ledger.sorted().map(::JsonPrimitive)
        prefs.putString(key(scope, trip), JsonArray(elements).toString())
    }

    /** Every ledger of every account (sign-out and account switches). */
    public fun removeAll(prefs: PreferenceStore) {
        prefs.keys(PREFIX).forEach(prefs::remove)
    }
}

/**
 * The AI trip suggestions of each trip (iOS `TripAIStore`): the held state, its cache, the availability probe, the polling and
 * what a person asks. One per process ([SharedListSyncEngine] resets it with the account). Confine [scope] to one dispatcher (the
 * main one), as iOS keeps it on the main actor.
 */
public class TripAiStore(
    private val auth: AuthClient,
    private val client: TripAiClient,
    private val scope: CoroutineScope,
    private val cache: TripAiCache,
    private val prefs: PreferenceStore,
    private val now: () -> Instant = Instant::now,
    /** Waits [Duration] and answers whether to go on (false once cancelled); tests pass their own to run the polling without waiting. */
    private val sleep: suspend (Duration) -> Boolean = {
        delay(it)
        true
    },
) {
    private val available = MutableStateFlow<Boolean?>(null)
    private val held = MutableStateFlow<Map<UUID, TripAiState>>(emptyMap())
    private val busyTrips = MutableStateFlow<Set<UUID>>(emptySet())
    private val failures = MutableStateFlow<Map<UUID, TripAiError>>(emptyMap())

    /** Whether the server has the feature: null until the probe answers (or after an inconclusive one). */
    public val isAvailable: StateFlow<Boolean?> = available.asStateFlow()

    /** The held state of each trip (from the server this session, or its cache). */
    public val states: StateFlow<Map<UUID, TripAiState>> = held.asStateFlow()
    public val busy: StateFlow<Set<UUID>> = busyTrips.asStateFlow()
    public val errors: StateFlow<Map<UUID, TripAiError>> = failures.asStateFlow()

    /** A fresh state of a local trip: the screens apply its accepted drafts ([TripAiLocalApply]). Never called for a state read from the cache. */
    public var onLocalState: ((TripAiState) -> Unit)? = null

    private var probeJob: Job? = null
    private val refreshing = HashSet<UUID>()
    private val visible = HashMap<UUID, Int>()

    private class Poller(
        val token: UUID,
        val job: Job,
    )

    private val pollers = HashMap<UUID, Poller>()

    private val accountScope: String get() = auth.accountScope
    private val canRun: Boolean get() = auth.isAuthenticated && !auth.hasPendingAccountDeletion

    /** Whether the AI controls count the person as signed in (iOS `isSignedIn`). */
    public val isSignedIn: Boolean get() = canRun

    // Reading

    /** The trip's held state (null before the first answer or a cached copy). */
    public fun state(trip: UUID): TripAiState? = held.value[trip]

    /** [state], after every change. */
    public fun observeState(trip: UUID): Flow<TripAiState?> = held.map { it[trip] }.distinctUntilChanged()

    /** Whether an action on the trip is waiting for the server. */
    public fun isBusy(trip: UUID): Boolean = trip in busyTrips.value

    /** The last action's refusal, until the next one starts. */
    public fun error(trip: UUID): TripAiError? = failures.value[trip]

    public fun clearError(trip: UUID) {
        failures.value -= trip
    }

    // Availability

    /** Asks the server once per signed-in session whether it has the feature (again after an inconclusive answer). */
    public suspend fun probeIfNeeded() {
        if (available.value != null || !canRun) return
        probeJob?.let {
            it.join()
            return
        }
        val lease = auth.accountLease
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val answer = client.probe()
                if (lease != auth.accountLease) return@launch
                available.value = answer
            }
        probeJob = job
        job.join()
        if (probeJob === job) probeJob = null
    }

    // Opening, reading and polling

    /** A trip's screen opened: its cached state shows at once when nothing is held, then it's read. */
    public suspend fun open(trip: UUID) {
        loadCacheIfNeeded(trip)
        probeIfNeeded()
        refresh(trip)
    }

    /**
     * Reads the trip's state (also after a foreground or an action elsewhere). A failure keeps what's held: polling and opening are
     * quiet about trouble.
     */
    public suspend fun refresh(trip: UUID) {
        if (!canRun || available.value == false || trip in busyTrips.value || !refreshing.add(trip)) return
        try {
            loadCacheIfNeeded(trip)
            fetchState(trip)
        } catch (_: TripAiError.Unavailable) {
            available.value = false
        } catch (_: TripAiError) {
            // Offline or refused: the held state stays.
        } finally {
            refreshing.remove(trip)
        }
    }

    /** A screen of the trip appeared: one poller runs for the trip while any screen shows it. */
    public fun startPolling(trip: UUID) {
        visible[trip] = (visible[trip] ?: 0) + 1
        if (pollers.containsKey(trip)) return
        val token = UUID.randomUUID()
        val job = scope.launch(start = CoroutineStart.LAZY) { pollLoop(trip, token) }
        pollers[trip] = Poller(token, job)
        job.start()
    }

    /** A screen of the trip went away: the poller stops with the last one. */
    public fun stopPolling(trip: UUID) {
        val remaining = (visible[trip] ?: 1) - 1
        if (remaining > 0) {
            visible[trip] = remaining
            return
        }
        visible.remove(trip)
        pollers.remove(trip)?.job?.cancel()
    }

    public fun isPolling(trip: UUID): Boolean = pollers.containsKey(trip)

    private suspend fun pollLoop(
        trip: UUID,
        token: UUID,
    ) {
        try {
            while (currentCoroutineContext().isActive && canRun) {
                probeIfNeeded()
                if (available.value == false) return
                refresh(trip)
                if (!sleep(TripAiPolling.interval(held.value[trip])) ||
                    !currentCoroutineContext().isActive ||
                    (visible[trip] ?: 0) <= 0
                ) {
                    return
                }
            }
        } finally {
            if (pollers[trip]?.token == token) pollers.remove(trip)
        }
    }

    private suspend fun fetchState(trip: UUID) {
        val lease = auth.accountLease
        val state = client.state(trip)
        if (lease != auth.accountLease) throw TripAiError.Cancelled
        hold(state, trip)
    }

    // Acting

    /**
     * Does [action] on [trip] and holds the state it returns. Null when it didn't happen: the reason is [error] (offline, a refusal)
     * or nothing at all (another action on the trip is under way, or no account). [localSnapshot] builds the trip's snapshot; it's
     * called only for a local trip's `questions`, `generate`, `accept` or `edit`, after the trip's mode is known.
     */
    public suspend fun perform(
        action: TripAiAction,
        trip: UUID,
        localSnapshot: (suspend () -> JsonObject?)? = null,
    ): TripAiOutcome? {
        if (!canRun || trip in busyTrips.value) return null
        busyTrips.value += trip
        failures.value -= trip
        val lease = auth.accountLease
        try {
            var snapshot: JsonObject? = null
            if (action.takesSnapshot) {
                if (held.value[trip] == null) fetchState(trip)
                val mode = held.value[trip]?.mode ?: throw TripAiError.Offline
                if (mode == TripAiMode.LOCAL) snapshot = localSnapshot?.invoke() ?: throw TripAiError.SnapshotRequired
            }
            val outcome = run(action, trip, snapshot)
            return if (lease == auth.accountLease) outcome else null
        } catch (e: CancellationException) {
            // The caller's own cancellation goes on; the account changing under a call just ends it.
            if (!currentCoroutineContext().isActive) throw e
            return null
        } catch (e: Exception) {
            if (lease != auth.accountLease) return null
            val failure = TripAiError.from(e)
            if (failure == TripAiError.Cancelled) return null
            failures.value += (trip to failure)
            if (failure == TripAiError.Unavailable) available.value = false
            if (failure is TripAiError.RunActive) failure.state?.let { hold(it, trip) }
            if (failure.refreshesState) {
                try {
                    fetchState(trip)
                } catch (_: TripAiError) {
                    // The refusal stands; the state read again is a courtesy.
                }
            }
            return null
        } finally {
            busyTrips.value -= trip
        }
    }

    private suspend fun run(
        action: TripAiAction,
        trip: UUID,
        snapshot: JsonObject?,
    ): TripAiOutcome {
        var outcome = TripAiOutcome()
        when (action) {
            is TripAiAction.Vote -> merge(client.vote(action.suggestion, action.revision, action.value), trip)
            is TripAiAction.Poll -> merge(client.poll(action.suggestion, action.revision, action.open), trip)
            is TripAiAction.Discard -> hold(client.discard(action.items), trip)
            is TripAiAction.Restore -> hold(client.restore(action.suggestion, action.revision), trip)
            TripAiAction.RevokeConsent -> {
                outcome = outcome.copy(revoked = client.revokeConsent(trip))
                readAgain(trip)
            }
            is TripAiAction.SetAdmin -> {
                outcome = outcome.copy(admins = client.setAdmin(trip, action.member, action.enabled))
                readAgain(trip)
            }
            is TripAiAction.Consent -> hold(client.consent(trip, action.mode), trip)
            is TripAiAction.Questions -> {
                val reply = client.questions(trip, action.run, action.scope, snapshot)
                hold(reply.state, trip)
                outcome = outcome.copy(questions = reply.questions)
            }
            is TripAiAction.Generate -> hold(client.generate(trip, action.run, action.preferences, action.replaceIds, snapshot), trip)
            is TripAiAction.Cancel -> hold(client.cancel(trip, action.run), trip)
            is TripAiAction.Accept -> {
                val reply = client.accept(trip, action.items, action.acknowledgeChecks, snapshot)
                hold(reply.state, trip)
                outcome = outcome.copy(acceptedItemIds = reply.acceptedItemIds)
            }
            is TripAiAction.Edit ->
                hold(client.edit(trip, action.suggestion, action.revision, action.changes, action.acknowledgeChecks, snapshot), trip)
        }
        return outcome
    }

    private suspend fun readAgain(trip: UUID) {
        try {
            fetchState(trip)
        } catch (_: TripAiError) {
            // What the action answered stands; the state read again is a courtesy.
        }
    }

    /** A vote's or a poll's reply is one Suggestion: it takes its place in the held state. */
    private fun merge(
        draft: TripAiSuggestion,
        trip: UUID,
    ) {
        val current = held.value[trip] ?: return
        held.value += (trip to current.replacing(draft))
        writeCache(trip)
    }

    /** Holds a state from the server unless it's older than the one held. */
    private fun hold(
        new: TripAiState,
        trip: UUID,
    ) {
        if (new.tripId != trip) return
        val old = held.value[trip]
        if (old != null && new.serverTime.isBefore(old.serverTime)) return
        held.value += (trip to new)
        writeCache(trip)
        if (new.mode == TripAiMode.LOCAL) onLocalState?.invoke(new)
    }

    // Cache

    private fun writeCache(trip: UUID) {
        val state = held.value[trip] ?: return
        cache.write(accountScope, trip, now().epochSecond, state)
    }

    private fun loadCacheIfNeeded(trip: UUID) {
        if (held.value[trip] != null) return
        val state = cache.read(accountScope, trip) ?: return
        held.value += (trip to state)
    }

    // Account lifecycle

    /** Stops polling (an account transition is starting). */
    public fun suspend() {
        pollers.values.forEach { it.job.cancel() }
        pollers.clear()
        visible.clear()
    }

    /**
     * Sign-out or an account switch: every state, the cache and the applied ledgers go, nothing of the old account stays in memory,
     * and the next account probes again.
     */
    public fun resetForAccountTransition() {
        suspend()
        probeJob?.cancel()
        probeJob = null
        available.value = null
        held.value = emptyMap()
        failures.value = emptyMap()
        busyTrips.value = emptySet()
        refreshing.clear()
        cache.clear()
        TripAiLedger.removeAll(prefs)
    }

    /** The deleted account's state, cache and ledgers (the server deleted its drafts by cascade). */
    public fun removeDeletedAccountData(scope: String) {
        if (scope == accountScope) resetForAccountTransition()
    }
}
