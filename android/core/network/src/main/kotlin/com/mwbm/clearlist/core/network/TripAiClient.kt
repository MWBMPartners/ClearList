package com.mwbm.clearlist.core.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What `accept` answers: the state, and each accepted draft's plan id. */
public data class TripAiAccepted(
    val state: TripAiState,
    val acceptedItemIds: Map<UUID, UUID>,
)

/** What `questions` answers: the state, and the server's ordered question ids. */
public data class TripAiAsked(
    val state: TripAiState,
    val questions: TripAiQuestions,
)

/**
 * The AI trip calls (AI trips A1; iOS `TripAIClient`, ServicesTripAIClient.swift; API_CONTRACT §3.22-§3.28 RPCs and §3.30 Edge
 * ops), each through [SupabaseRest.billRequest] so a test's fake transport answers them. A call returns what the server returned,
 * decoded, or throws a [TripAiError] (a refusal's code and hint, or trouble reaching the server). Nothing here decides what to
 * send: the store does (`state.mode` says whether a `localSnapshot` goes, and `consent` and `cancel` have no parameter for one
 * at all, so no trip data can leave before consent).
 */
public class TripAiClient(
    private val rest: SupabaseRest,
) {
    // Plumbing

    private suspend fun call(
        path: String,
        body: JsonObject,
        timeout: Duration,
    ): String {
        val reply =
            try {
                rest.billRequest(path, "POST", body, timeout = timeout)
            } catch (e: CancellationException) {
                // The caller's own cancellation goes on; the account changing under a call is the call's [TripAiError.Cancelled].
                currentCoroutineContext().ensureActive()
                throw TripAiError.Cancelled
            } catch (e: Exception) {
                throw TripAiError.from(e)
            }
        if (reply.status !in 200..299) throw TripAiError.from(reply.status, reply.body)
        return reply.body
    }

    private suspend fun rpc(
        path: String,
        body: JsonObject,
    ): String = call(path, body, RPC_TIMEOUT)

    private suspend fun edge(body: JsonObject): String = call(TripAiWire.EDGE_PATH, body, EDGE_TIMEOUT)

    // Availability (§3.22)

    /**
     * Once per signed-in session: the state of the zero uuid. True when the server has the feature, false for `PGRST202`, null
     * when the answer says nothing (offline, a 5xx).
     */
    public suspend fun probe(): Boolean? {
        val reply =
            try {
                rest.billRequest(TripAiWire.STATE_PATH, "POST", TripAiWire.probeBody, timeout = RPC_TIMEOUT)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                return null
            } catch (_: Exception) {
                return null
            }
        return TripAiWire.availability(reply.status, reply.body)
    }

    // RPCs (§3.22-§3.28)

    public suspend fun state(trip: UUID): TripAiState = TripAiWire.state(rpc(TripAiWire.STATE_PATH, TripAiWire.stateBody(trip)))

    public suspend fun vote(
        suggestion: UUID,
        revision: Int,
        value: TripAiVote?,
    ): TripAiSuggestion = TripAiWire.suggestion(rpc(TripAiWire.VOTE_PATH, TripAiWire.voteBody(suggestion, revision, value)))

    public suspend fun poll(
        suggestion: UUID,
        revision: Int,
        open: Boolean,
    ): TripAiSuggestion = TripAiWire.suggestion(rpc(TripAiWire.POLL_PATH, TripAiWire.pollBody(suggestion, revision, open)))

    public suspend fun discard(items: List<TripAiItem>): TripAiState =
        TripAiWire.state(rpc(TripAiWire.DISCARD_PATH, TripAiWire.discardBody(items)))

    public suspend fun restore(
        suggestion: UUID,
        revision: Int,
    ): TripAiState = TripAiWire.state(rpc(TripAiWire.RESTORE_PATH, TripAiWire.restoreBody(suggestion, revision)))

    /** True when anything was still in force. */
    public suspend fun revokeConsent(trip: UUID): Boolean = TripAiWire.revoked(rpc(TripAiWire.REVOKE_PATH, TripAiWire.revokeBody(trip)))

    public suspend fun setAdmin(
        trip: UUID,
        member: UUID,
        enabled: Boolean,
    ): TripAiAdmins = TripAiWire.admins(rpc(TripAiWire.ADMIN_PATH, TripAiWire.adminBody(trip, member, enabled)))

    // Edge ops (§3.30)

    /** Records consent and opens a questionnaire session. Never carries trip data. */
    public suspend fun consent(
        trip: UUID,
        mode: TripAiConsentMode,
    ): TripAiState = TripAiWire.state(edge(TripAiWire.consentBody(trip, mode)))

    public suspend fun questions(
        trip: UUID,
        run: UUID,
        scope: TripAiScope,
        localSnapshot: JsonObject?,
    ): TripAiAsked {
        val body = edge(TripAiWire.questionsBody(trip, run, scope, localSnapshot))
        return TripAiAsked(TripAiWire.state(body), TripAiWire.questions(body))
    }

    /** 202 while generating, 200 when ready: either way the state. */
    public suspend fun generate(
        trip: UUID,
        run: UUID,
        preferences: TripAiPreferences,
        replaceIds: List<UUID>,
        localSnapshot: JsonObject?,
    ): TripAiState = TripAiWire.state(edge(TripAiWire.generateBody(trip, run, preferences, replaceIds, localSnapshot)))

    /** Ends a questionnaire or a generation. Never carries trip data. */
    public suspend fun cancel(
        trip: UUID,
        run: UUID,
    ): TripAiState = TripAiWire.state(edge(TripAiWire.cancelBody(trip, run)))

    public suspend fun accept(
        trip: UUID,
        items: List<TripAiItem>,
        acknowledgeChecks: Boolean,
        localSnapshot: JsonObject?,
    ): TripAiAccepted {
        val body = edge(TripAiWire.acceptBody(trip, items, acknowledgeChecks, localSnapshot))
        return TripAiAccepted(TripAiWire.state(body), TripAiWire.acceptedItemIds(body))
    }

    public suspend fun edit(
        trip: UUID,
        suggestion: UUID,
        revision: Int,
        changes: TripAiChanges,
        acknowledgeChecks: Boolean,
        localSnapshot: JsonObject?,
    ): TripAiState = TripAiWire.state(edge(TripAiWire.editBody(trip, suggestion, revision, changes, acknowledgeChecks, localSnapshot)))

    public companion object {
        /** RPCs are quick reads and small writes; Edge ops answer at once now that generation is asynchronous. */
        public val RPC_TIMEOUT: Duration = 30.seconds
        public val EDGE_TIMEOUT: Duration = 45.seconds
    }
}
