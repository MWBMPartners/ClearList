package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.network.TripAiFixtures.adminId
import com.mwbm.clearlist.core.network.TripAiFixtures.draftId
import com.mwbm.clearlist.core.network.TripAiFixtures.emptyLocalState
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleRun
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleState
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleSuggestion
import com.mwbm.clearlist.core.network.TripAiFixtures.lower
import com.mwbm.clearlist.core.network.TripAiFixtures.meId
import com.mwbm.clearlist.core.network.TripAiFixtures.obj
import com.mwbm.clearlist.core.network.TripAiFixtures.runId
import com.mwbm.clearlist.core.network.TripAiFixtures.sameJson
import com.mwbm.clearlist.core.network.TripAiFixtures.stopId
import com.mwbm.clearlist.core.network.TripAiFixtures.tripId
import com.mwbm.clearlist.core.network.TripAiFixtures.with
import com.mwbm.clearlist.core.network.TripAiFixtures.without
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * AI trip itineraries, the wire (AI trips A1; iOS `TripAITests` wire cases, ClearlistTests/TripAITests.swift, under the same
 * names; API_CONTRACT §3.22-§3.28, §3.30): exactly the 13-key state and the 27-key Suggestion, whole-second UTC, lowercase ids,
 * the bodies and the refusals' mapping.
 */
class TripAiWireTest {
    private fun at(text: String): Instant = TripAiStamp.parse(text)!!

    private fun decode(state: JsonObject): TripAiState = TripAiWire.state(state.toString())

    private fun same(
        a: JsonObject,
        b: JsonObject,
        message: String? = null,
    ) = assertTrue(sameJson(a, b), message ?: "$a != $b")

    @Test
    fun `state decodes the contract example`() {
        val state = decode(exampleState())
        assertTrue(state.tripId == tripId && state.mode == TripAiMode.SHARED && state.available && state.policyVersion == 1)
        assertTrue(!state.isOwner && state.canManage && state.ownerId == meId && state.memberCount == 4)
        assertEquals(listOf(adminId), state.adminIds)
        assertTrue(!state.consent.always && state.consent.grantedAt == null)
        val run = assertNotNull(state.run)
        assertTrue(run.id == runId && run.statusValue == TripAiRunStatus.READY && run.stage == null && run.mine && run.requestedBy == meId)
        assertEquals(TripAiScope(listOf(stopId), listOf("2027-03-01")), run.scope)
        assertTrue(run.consentExpiresAt == at("2026-12-16T12:30:00Z") && run.error == null)
        val draft = state.suggestions.first()
        assertTrue(draft.id == draftId && draft.revision == 1 && draft.listId == stopId && draft.name == "Musée d'Orsay")
        assertTrue(draft.category == "culture" && draft.dayDate == "2027-03-01" && draft.zone == "Europe/Paris")
        assertTrue(draft.startAt == at("2027-03-01T09:00:00Z") && draft.endAt == at("2027-03-01T11:00:00Z"))
        val place = assertNotNull(draft.place)
        assertTrue(place.mapsId == "I1234" && place.lat == 48.86 && place.tz == "Europe/Paris")
        assertTrue(draft.travelMinutes == 12 && draft.travelMode == "walk" && draft.transport == "walk" && draft.routeSource == "apple")
        assertTrue(
            draft.validationValue == TripAiValidation.CURRENT && draft.statusValue == TripAiSuggestionStatus.SUGGESTED && !draft.pollOpen,
        )
        assertTrue(draft.interested == 2 && draft.notInterested == 1 && draft.myVoteValue == TripAiVote.YES && draft.acceptedItemId == null)
        assertEquals(1, state.notVoted(draft))
        assertEquals(at("2026-12-16T12:00:00Z"), state.serverTime)
    }

    @Test
    fun `decoding the exact key sets`() {
        val example = exampleState()
        assertTrue(example.keys == TripAiState.KEYS.toSet() && TripAiState.KEYS.size == 13)
        val draft = exampleSuggestion()
        assertTrue(draft.keys == TripAiSuggestion.KEYS.toSet() && TripAiSuggestion.KEYS.size == 27)
        // What's decoded prints back with exactly those keys (nothing dropped, nothing invented), lowercase and whole-second.
        val state = decode(example)
        val printed = state.toJson()
        assertEquals(TripAiState.KEYS.toSet(), printed.keys)
        assertEquals(TripAiSuggestion.KEYS.toSet(), state.suggestions[0].toJson().keys)
        same(printed, example)
        // A missing key refuses the object.
        assertFailsWith<TripAiError.MalformedReply> { TripAiWire.suggestion(draft.without("revision").toString()) }
        assertFailsWith<TripAiError.MalformedReply> { decode(example.without("memberCount")) }
    }

    @Test
    fun `times are whole second UTC and parse with fractions too`() {
        assertEquals("2027-01-15T08:00:00Z", TripAiStamp.string(Instant.ofEpochSecond(1_800_000_000, 999_000_000)))
        assertEquals(at("2027-03-01T09:00:00Z"), TripAiStamp.parse("2027-03-01T09:00:00.750Z"))
        assertEquals(at("2027-03-01T09:00:00Z"), TripAiStamp.parse("2027-03-01T09:00:00.999999+00:00"))
        assertEquals(at("2027-03-01T09:00:00Z"), TripAiStamp.parse("2027-03-01T10:00:00+01:00"))
        assertTrue(TripAiStamp.parse("infinity") == null && TripAiStamp.parse("soon") == null)
        val draft = exampleSuggestion().with("startAt" to "2027-03-01T09:00:00.750Z", "createdAt" to "2027-02-27T10:00:00.5Z")
        val decoded = TripAiWire.suggestion(draft.toString())
        assertEquals(at("2027-03-01T09:00:00Z"), decoded.startAt)
        val printed = decoded.toJson()
        assertTrue(
            printed["startAt"] == JsonPrimitive("2027-03-01T09:00:00Z") && printed["createdAt"] == JsonPrimitive("2027-02-27T10:00:00Z"),
        )
        // Before 1970 a fraction still drops down, never up.
        assertEquals(at("1969-12-31T23:59:59Z"), TripAiStamp.parse("1969-12-31T23:59:59.900Z"))
        // Ids print in lowercase whatever case they came in.
        val shouting = exampleState().with("tripId" to lower(tripId).uppercase())
        assertEquals(JsonPrimitive(lower(tripId)), decode(shouting).toJson()["tripId"])
    }

    @Test
    fun `unknown keys and statuses are ignored`() {
        val extra = exampleSuggestion().with("somethingNew" to mapOf("a" to 1))
        val future = exampleSuggestion(id = UUID.randomUUID(), status = "archived").with("alsoNew" to true)
        val broken = exampleSuggestion(id = UUID.randomUUID()).with("createdAt" to "not a time")
        val superseded = exampleSuggestion(id = UUID.randomUUID(), status = "superseded").with("extra" to 1)
        val run = exampleRun(status = "paused").with("newRunKey" to 1)
        val state = exampleState(suggestions = listOf(extra, future, broken, superseded), run = run).with("newTopLevel" to "x")
        val decoded = decode(state)
        // The unreadable draft is dropped; the unknown and superseded statuses are held but hidden.
        assertEquals(3, decoded.suggestions.size)
        assertEquals(listOf(draftId), decoded.shownSuggestions.map { it.id })
        assertEquals("paused", decoded.run?.status)
        assertNull(decoded.run?.statusValue)
        // A run of someone else's carries no expiry, as a key or as null.
        val absent = exampleRun(mine = false).without("consentExpiresAt")
        assertNull(decode(exampleState(run = absent)).run?.consentExpiresAt)
        assertNull(decode(exampleState(run = exampleRun(mine = false))).run?.consentExpiresAt)
        // Someone else's run prints no expiry at all; the requester's does.
        assertFalse("consentExpiresAt" in decode(exampleState(run = absent)).run!!.toJson())
        assertTrue("consentExpiresAt" in decode(exampleState()).run!!.toJson())
        // A wrongly typed value is no quiet default.
        assertFailsWith<TripAiError.MalformedReply> { decode(exampleState().with("memberCount" to "4")) }
        assertFailsWith<TripAiError.MalformedReply> { decode(exampleState().with("mode" to "elsewhere")) }
    }

    @Test
    fun `rpc bodies are exact`() {
        val suggestion = UUID.fromString("AAAAAAAA-0000-4000-8000-000000000001")
        val lowered = "aaaaaaaa-0000-4000-8000-000000000001"
        same(TripAiWire.stateBody(tripId), obj("p_trip" to lower(tripId)))
        same(TripAiWire.probeBody, obj("p_trip" to "00000000-0000-0000-0000-000000000000"))
        same(TripAiWire.voteBody(suggestion, 2, TripAiVote.YES), obj("p_suggestion" to lowered, "p_revision" to 2, "p_value" to "yes"))
        same(TripAiWire.voteBody(suggestion, 2, null), obj("p_suggestion" to lowered, "p_revision" to 2, "p_value" to null))
        same(TripAiWire.pollBody(suggestion, 2, true), obj("p_suggestion" to lowered, "p_revision" to 2, "p_open" to true))
        same(
            TripAiWire.discardBody(listOf(TripAiItem(suggestion, 2))),
            obj("p_items" to listOf(mapOf("suggestionId" to lowered, "revision" to 2))),
        )
        same(TripAiWire.restoreBody(suggestion, 3), obj("p_suggestion" to lowered, "p_revision" to 3))
        same(TripAiWire.revokeBody(tripId), obj("p_trip" to lower(tripId)))
        same(TripAiWire.adminBody(tripId, suggestion, false), obj("p_trip" to lower(tripId), "p_member" to lowered, "p_enabled" to false))
        assertTrue(TripAiWire.STATE_PATH == "/rest/v1/rpc/clearlist_trip_ai_state" && TripAiWire.EDGE_PATH == "/functions/v1/trip-ai")
    }

    @Test
    fun `edge bodies are exact`() {
        val snapshot = obj("nodes" to emptyList<Any>(), "plans" to emptyList<Any>())
        val prefs =
            TripAiPreferences(
                interests = listOf("food", "culture"),
                transport = listOf("walk", "transit"),
                pace = "balanced",
                budget = "medium",
                startHour = 9,
                endHour = 18,
                maxWalkMinutes = 45,
                avoid = listOf("crowds"),
                children = false,
                stepFree = true,
                meals = true,
            )
        assertTrue(prefs.isValid)
        same(TripAiWire.consentBody(tripId, TripAiConsentMode.ONCE), obj("op" to "consent", "tripId" to lower(tripId), "mode" to "once"))
        same(
            TripAiWire.consentBody(tripId, TripAiConsentMode.ALWAYS),
            obj("op" to "consent", "tripId" to lower(tripId), "mode" to "always"),
        )
        same(
            TripAiWire.questionsBody(tripId, runId, TripAiScope(listOf(stopId, stopId), listOf("2027-03-01", "2027-03-01")), null),
            obj(
                "op" to "questions",
                "tripId" to lower(tripId),
                "runId" to lower(runId),
                "scope" to mapOf("listIds" to listOf(lower(stopId)), "days" to listOf("2027-03-01")),
            ),
        )
        same(
            TripAiWire.questionsBody(tripId, runId, TripAiScope(listOf(stopId), listOf("2027-03-01")), snapshot),
            obj(
                "op" to "questions",
                "tripId" to lower(tripId),
                "runId" to lower(runId),
                "scope" to mapOf("listIds" to listOf(lower(stopId)), "days" to listOf("2027-03-01")),
                "localSnapshot" to snapshot,
            ),
        )
        val generate = TripAiWire.generateBody(tripId, runId, prefs, listOf(draftId, draftId), null)
        same(
            generate,
            obj(
                "op" to "generate",
                "tripId" to lower(tripId),
                "runId" to lower(runId),
                "replaceIds" to listOf(lower(draftId)),
                "preferences" to
                    mapOf(
                        "interests" to listOf("food", "culture"),
                        "transport" to listOf("walk", "transit"),
                        "pace" to "balanced",
                        "budget" to "medium",
                        "startHour" to 9,
                        "endHour" to 18,
                        "maxWalkMinutes" to 45,
                        "avoid" to listOf("crowds"),
                        "needs" to mapOf("children" to false, "stepFree" to true, "meals" to true),
                    ),
            ),
        )
        assertNull(TripAiWire.generateBody(tripId, runId, prefs, emptyList(), null)["replaceIds"])
        same(TripAiWire.cancelBody(tripId, runId), obj("op" to "cancel", "tripId" to lower(tripId), "runId" to lower(runId)))
        same(
            TripAiWire.acceptBody(tripId, listOf(TripAiItem(draftId, 1)), acknowledgeChecks = true, localSnapshot = null),
            obj(
                "op" to "accept",
                "tripId" to lower(tripId),
                "items" to listOf(mapOf("suggestionId" to lower(draftId), "revision" to 1)),
                "acknowledgeChecks" to true,
            ),
        )
        assertNull(TripAiWire.acceptBody(tripId, emptyList(), acknowledgeChecks = false, localSnapshot = null)["acknowledgeChecks"])
        val changes =
            TripAiChanges(
                name = "Louvre",
                listId = stopId,
                travelMode = "transit",
                time = TripAiChanges.Time("2027-03-02", at("2027-03-02T09:00:00Z"), at("2027-03-02T10:30:00Z")),
            )
        same(
            TripAiWire.editBody(tripId, draftId, 2, changes, acknowledgeChecks = false, localSnapshot = null),
            obj(
                "op" to "edit",
                "tripId" to lower(tripId),
                "suggestionId" to lower(draftId),
                "revision" to 2,
                "changes" to
                    mapOf(
                        "name" to "Louvre",
                        "listId" to lower(stopId),
                        "travelMode" to "transit",
                        "dayDate" to "2027-03-02",
                        "startAt" to "2027-03-02T09:00:00Z",
                        "endAt" to "2027-03-02T10:30:00Z",
                    ),
            ),
        )
        val idea = TripAiChanges(time = TripAiChanges.Time(null, null, null))
        same(idea.body, obj("dayDate" to null, "startAt" to null, "endAt" to null))
        assertEquals(listOf("name"), TripAiChanges(name = "Only a name").body.keys.sorted())
        // Preferences outside the bounds are the server's `invalid_preferences`.
        assertFalse(prefs.copy(maxWalkMinutes = 50).isValid)
        assertFalse(prefs.copy(endHour = 10).isValid)
        assertFalse(prefs.copy(interests = emptyList()).isValid)
        assertFalse(prefs.copy(transport = listOf("walk", "walk")).isValid)
    }

    @Test
    fun `refusals map to their codes`() {
        fun map(
            status: Int,
            body: JsonObject,
        ): TripAiError = TripAiError.from(status, body.toString())

        fun rest(
            code: String,
            message: String,
            hint: String? = null,
            status: Int = 400,
        ): TripAiError =
            map(
                status,
                obj("code" to code, "message" to message, "details" to null, "hint" to hint).let {
                    if (hint ==
                        null
                    ) {
                        it.without("hint")
                    } else {
                        it
                    }
                },
            )
        // PostgREST (§3.2)
        assertEquals(TripAiError.Forbidden, rest("42501", "Not a member of this trip", hint = "forbidden", status = 403))
        assertEquals(TripAiError.AccountUnavailable, rest("42501", "Not a member of this trip", hint = "account_unavailable", status = 403))
        assertEquals(TripAiError.AdminsOnly, rest("42501", "Only trip admins can do this", hint = "forbidden", status = 403))
        assertEquals(TripAiError.InvalidRequest, rest("22023", "Invalid trip AI request", hint = "invalid_request"))
        val hints =
            listOf(
                "revision_changed" to TripAiError.RevisionChanged,
                "not_suggested" to TripAiError.NotSuggested,
                "poll_closed" to TripAiError.PollClosed,
                "local_draft" to TripAiError.LocalDraft,
                "not_restorable" to TripAiError.NotRestorable,
                "owner" to TripAiError.Owner,
                "not_member" to TripAiError.NotMember,
                "not_trip" to TripAiError.NotTrip,
                "too_many" to TripAiError.TooMany,
            )
        for ((hint, expected) in hints) assertEquals(expected, rest("23514", "clearlist_trip_ai: $hint", hint = hint))
        // A CHECK of another table isn't an AI refusal.
        assertEquals(TripAiError.Unknown(400, "23514"), rest("23514", "new row violates check constraint \"x\"", hint = "revision_changed"))
        assertEquals(TripAiError.Unavailable, rest("PGRST202", "Could not find the function", status = 404))
        assertEquals(TripAiError.Unauthorized, map(401, obj("error" to "Invalid JWT")))
        assertEquals(TripAiError.Server(503), map(503, obj("message" to "down")))

        // The Edge function (§3.30): read `code`, never `error`.
        fun edge(
            status: Int,
            code: String,
            extra: Map<String, Any?> = emptyMap(),
        ): TripAiError = map(status, obj("error" to "text we never read", "code" to code).with(*extra.toList().toTypedArray()))
        assertTrue(edge(400, "invalid_body") == TripAiError.InvalidBody && edge(413, "body_too_large") == TripAiError.BodyTooLarge)
        assertTrue(edge(403, "account_unavailable") == TripAiError.AccountUnavailable && edge(403, "forbidden") == TripAiError.Forbidden)
        assertEquals(TripAiError.ConsentRequired, edge(403, "consent_required"))
        assertEquals(TripAiError.TripChanged, edge(409, "trip_changed"))
        assertTrue(
            edge(422, "invalid_request") == TripAiError.InvalidRequest && edge(422, "invalid_snapshot") == TripAiError.InvalidSnapshot,
        )
        assertTrue(
            edge(422, "snapshot_required") == TripAiError.SnapshotRequired &&
                edge(422, "snapshot_not_allowed") == TripAiError.SnapshotNotAllowed,
        )
        assertTrue(
            edge(422, "invalid_preferences") == TripAiError.InvalidPreferences && edge(422, "run_not_found") == TripAiError.RunNotFound,
        )
        assertEquals(TripAiError.ScopeInvalid("day_outside"), edge(422, "scope_invalid", mapOf("reason" to "day_outside")))
        assertEquals(TripAiError.TripIncomplete(listOf(stopId)), edge(422, "trip_incomplete", mapOf("listIds" to listOf(lower(stopId)))))
        assertEquals(
            TripAiError.ChecksRequired(listOf(draftId)),
            edge(
                422,
                "checks_required",
                mapOf(
                    "suggestionIds" to listOf(lower(draftId)),
                ),
            ),
        )
        assertEquals(TripAiError.RateLimited(120), edge(429, "rate_limited", mapOf("retryAfter" to 120)))
        assertEquals(TripAiError.GenerationUnavailable(3600), edge(503, "generation_unavailable", mapOf("retryAfter" to 3600)))
        assertEquals(TripAiError.BudgetExhausted(600), edge(503, "budget_exhausted", mapOf("retryAfter" to 600)))
        assertEquals(
            TripAiError.Conflict(listOf(TripAiConflict(draftId, "overlap"))),
            edge(
                409,
                "conflict",
                mapOf(
                    "conflicts" to
                        listOf(
                            mapOf("suggestionId" to lower(draftId), "reason" to "overlap"),
                            mapOf(
                                "suggestionId" to "junk",
                                "reason" to "x",
                            ),
                        ),
                ),
            ),
        )
        assertTrue(edge(418, "teapot") == TripAiError.Unknown(418, "teapot") && edge(502, "teapot") == TripAiError.Server(502))
        // run_active carries the other admin's run.
        val active =
            edge(
                409,
                "run_active",
                mapOf(
                    "state" to exampleState(run = exampleRun(status = "generating", stage = "places", mine = false)),
                ),
            )
        val other = (active as? TripAiError.RunActive)?.state
        assertNotNull(other, "run_active lost its state")
        assertEquals(false, other.run?.mine)
        assertEquals(TripAiStage.PLACES, other.run?.stageValue)
        // A body that isn't JSON at all.
        assertEquals(TripAiError.Server(500), TripAiError.from(500, "<html>"))
        assertEquals(TripAiError.Unknown(400, null), TripAiError.from(400, ""))
        // Trouble reaching the server, and the words people read.
        assertEquals(TripAiError.Offline, TripAiError.from(IOException("down")))
        assertEquals(TripAiError.Cancelled, TripAiError.from(CancellationException("gone")))
        assertEquals(TripAiError.Unauthorized, TripAiError.from(SupabaseError.NotAuthenticated()))
        assertTrue(
            TripAiError.RevisionChanged.refreshesState &&
                TripAiError.Conflict(emptyList()).refreshesState &&
                !TripAiError.Offline.refreshesState,
        )
        assertTrue(TripAiError.Offline.message.isNotEmpty() && TripAiError.AdminsOnly.message == "Only trip admins can do this.")
        assertNotNull(emptyLocalState())
        assertEquals(JsonNull, emptyLocalState()["run"])
    }
}
