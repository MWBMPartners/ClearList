package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.TripAiAdmins
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.network.TripAiConflict
import com.mwbm.clearlist.core.network.TripAiConsentMode
import com.mwbm.clearlist.core.network.TripAiError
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
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiPreferences
import com.mwbm.clearlist.core.network.TripAiQuestions
import com.mwbm.clearlist.core.network.TripAiScope
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.network.TripAiVote
import com.mwbm.clearlist.core.network.TripAiWire
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * AI trip suggestions' store (AI trips A1; iOS `TripAITests` store cases, ClearlistTests/TripAITests.swift, under the same names):
 * the probe, the cache, the polling and what it sends and when, over a scripted PostgREST and Edge function ([TripAiServer], a fake
 * [HttpTransport] under a real [AuthClient] and [SupabaseRest]): no network, no waiting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripAiStoreTest {
    private fun decode(state: JsonObject): TripAiState = TripAiWire.state(state.toString())

    private fun shared(
        device: TripAiDevice,
        run: JsonObject? = exampleRun(),
    ) {
        device.server.states = mutableListOf(exampleState(mode = "shared", run = run))
    }

    private fun local(
        device: TripAiDevice,
        suggestions: List<JsonObject> = emptyList(),
        run: JsonObject? = exampleRun(),
    ) {
        device.server.states = mutableListOf(exampleState(mode = "local", suggestions = suggestions, run = run))
    }

    // The availability probe

    @Test
    fun `a server without the feature hides it`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                device.server.probe =
                    404 to obj("code" to "PGRST202", "message" to "Could not find the function public.clearlist_trip_ai_state")
                device.store.probeIfNeeded()
                assertEquals(false, device.store.isAvailable.value)
                device.store.probeIfNeeded()
                assertEquals(1, device.server.requests(TripAiWire.STATE_PATH).size, "asked once per session")
                device.store.refresh(tripId)
                device.store.open(tripId)
                assertEquals(0, device.server.stateReads, "a server without the feature is never asked for a trip's state")
                // The probe is the zero uuid, as a bare RPC.
                assertEquals(
                    JsonPrimitive("00000000-0000-0000-0000-000000000000"),
                    device.server.log
                        .first()
                        .body["p_trip"],
                )
                // 200 and 403 mean it's there; anything else asks again next time.
                val cases: List<Pair<Int, Boolean?>> = listOf(200 to true, 403 to true, 503 to null, 500 to null)
                for ((status, expected) in cases) {
                    val other = TripAiDevice(this)
                    try {
                        other.server.probe =
                            status to
                            when (status) {
                                200 -> emptyLocalState()
                                403 -> obj("code" to "42501", "message" to "Not a member of this trip", "hint" to "forbidden")
                                else -> obj("message" to "down")
                            }
                        other.store.probeIfNeeded()
                        assertEquals(expected, other.store.isAvailable.value, "status $status")
                    } finally {
                        other.remove()
                    }
                }
                val offline = TripAiDevice(this)
                try {
                    offline.server.offline = true
                    offline.store.probeIfNeeded()
                    assertNull(offline.store.isAvailable.value)
                    offline.server.offline = false
                    offline.store.probeIfNeeded()
                    assertEquals(true, offline.store.isAvailable.value, "an inconclusive answer is asked again")
                } finally {
                    offline.remove()
                }
            } finally {
                device.remove()
            }
        }

    // The store: what it sends and when

    @Test
    fun `local snapshot is sent only for unshared trips`() =
        runTest {
            val scope = TripAiScope(listOf(stopId), listOf("2027-03-01"))
            val prefs = TripAiPreferences(listOf("food"), listOf("walk"), "relaxed", "low", 9, 17, 30, emptyList())
            var built = 0
            val empty = obj("nodes" to emptyList<Any>(), "plans" to emptyList<Any>())
            val provider: suspend () -> JsonObject? = {
                built += 1
                empty
            }

            // A shared trip: the snapshot is never built, never sent, on any op.
            val sharedDevice = TripAiDevice(this)
            try {
                shared(sharedDevice)
                sharedDevice.server.answers["edge:questions"] =
                    200 to exampleState().with("questions" to mapOf("interests" to listOf("food"), "avoid" to listOf("crowds")))
                sharedDevice.server.answers["edge:generate"] = 202 to exampleState(run = exampleRun(status = "generating", stage = "model"))
                sharedDevice.server.answers["edge:accept"] =
                    200 to exampleState().with("acceptedItemIds" to mapOf(lower(draftId) to lower(UUID.randomUUID())))
                sharedDevice.server.answers["edge:edit"] = 200 to exampleState()
                val questions = sharedDevice.store.perform(TripAiAction.Questions(runId, scope), tripId, provider)
                assertEquals(TripAiQuestions(listOf("food"), listOf("crowds")), questions?.questions)
                sharedDevice.store.perform(TripAiAction.Generate(runId, prefs, emptyList()), tripId, provider)
                sharedDevice.store.perform(TripAiAction.Accept(listOf(TripAiItem(draftId, 1)), false), tripId, provider)
                sharedDevice.store.perform(TripAiAction.Edit(draftId, 1, TripAiChanges(name = "x"), false), tripId, provider)
                assertEquals(0, built)
                assertEquals(4, sharedDevice.server.log.count { it.path == TripAiWire.EDGE_PATH })
                assertTrue(sharedDevice.server.log.all { it.body["localSnapshot"] == null })
            } finally {
                sharedDevice.remove()
            }

            // A local trip: consent and cancel carry none (nothing leaves before consent); the others carry it.
            val localDevice = TripAiDevice(this)
            try {
                local(localDevice)
                localDevice.server.answers["edge:consent"] =
                    200 to exampleState(mode = "local", run = exampleRun(status = "questions", mine = true))
                localDevice.server.answers["edge:questions"] =
                    200 to
                    exampleState(mode = "local").with(
                        "questions" to mapOf("interests" to listOf("food"), "avoid" to emptyList<String>()),
                    )
                localDevice.server.answers["edge:generate"] =
                    202 to exampleState(mode = "local", run = exampleRun(status = "generating", stage = "model"))
                localDevice.server.answers["edge:cancel"] = 200 to exampleState(mode = "local", run = exampleRun(status = "cancelled"))
                built = 0
                localDevice.store.perform(TripAiAction.Consent(TripAiConsentMode.ONCE), tripId, provider)
                assertTrue(
                    built == 0 &&
                        localDevice.server.edge("consent").size == 1 &&
                        localDevice.server.edge("consent")[0].body["localSnapshot"] == null,
                    "no trip data before consent",
                )
                localDevice.store.perform(TripAiAction.Cancel(runId), tripId, provider)
                assertTrue(built == 0 && localDevice.server.edge("cancel")[0].body["localSnapshot"] == null)
                localDevice.store.perform(TripAiAction.Questions(runId, scope), tripId, provider)
                localDevice.store.perform(TripAiAction.Generate(runId, prefs, listOf(draftId)), tripId, provider)
                assertEquals(2, built)
                assertTrue(sameJson(assertNotNull(localDevice.server.edge("questions")[0].body["localSnapshot"]), empty))
                assertNotNull(localDevice.server.edge("generate")[0].body["localSnapshot"])
            } finally {
                localDevice.remove()
            }

            // A local trip with no snapshot to give sends nothing at all.
            val none = TripAiDevice(this)
            try {
                local(none)
                val outcome = none.store.perform(TripAiAction.Questions(runId, scope), tripId) { null }
                assertTrue(
                    outcome == null && none.store.error(tripId) == TripAiError.SnapshotRequired && none.server.edge("questions").isEmpty(),
                )
            } finally {
                none.remove()
            }
            // Without the mode known (the state can't be read) nothing is sent either.
            val blind = TripAiDevice(this)
            try {
                blind.server.offline = true
                val unknown = blind.store.perform(TripAiAction.Questions(runId, scope), tripId, provider)
                assertTrue(unknown == null && blind.store.error(tripId) == TripAiError.Offline && blind.server.edge("questions").isEmpty())
            } finally {
                blind.remove()
            }
        }

    @Test
    fun `a refusal reads the state again instead of retrying`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                shared(device)
                device.server.answers["edge:accept"] =
                    409 to
                    obj(
                        "error" to "x",
                        "code" to "conflict",
                        "conflicts" to listOf(mapOf("suggestionId" to lower(draftId), "reason" to "overlap")),
                    )
                val before = device.server.stateReads
                val outcome = device.store.perform(TripAiAction.Accept(listOf(TripAiItem(draftId, 1)), false), tripId)
                assertNull(outcome)
                assertEquals(TripAiError.Conflict(listOf(TripAiConflict(draftId, "overlap"))), device.store.error(tripId))
                assertEquals(1, device.server.edge("accept").size, "never retried")
                assertEquals(before + 2, device.server.stateReads, "the state is read once to learn the mode and once after the refusal")
                assertTrue(device.store.state(tripId) != null && !device.store.isBusy(tripId))
            } finally {
                device.remove()
            }
            // Trouble reaching the server is not a refusal: no refresh.
            val offline = TripAiDevice(this)
            try {
                shared(offline)
                offline.store.refresh(tripId)
                offline.server.offline = true
                val reads = offline.server.stateReads
                offline.store.perform(TripAiAction.Discard(listOf(TripAiItem(draftId, 1))), tripId)
                assertTrue(
                    offline.store.error(tripId) == TripAiError.Offline && offline.server.stateReads == reads,
                    "no refresh after trouble reaching the server",
                )
            } finally {
                offline.remove()
            }
        }

    @Test
    fun `a vote replaces one suggestion and other replies replace the state`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                val other = UUID.fromString("00000000-0000-4000-c000-000000000002")
                device.server.states =
                    mutableListOf(
                        exampleState(
                            suggestions = listOf(exampleSuggestion(pollOpen = true), exampleSuggestion(id = other, name = "Louvre")),
                        ),
                    )
                device.store.refresh(tripId)
                val voted = exampleSuggestion(pollOpen = true).with("myVote" to "no", "interested" to 1, "notInterested" to 2)
                device.server.answers[TripAiWire.VOTE_PATH] = 200 to voted
                device.store.perform(TripAiAction.Vote(draftId, 1, TripAiVote.NO), tripId)
                val held = assertNotNull(device.store.state(tripId))
                assertEquals(2, held.suggestions.size)
                assertEquals(TripAiVote.NO, held.suggestions[0].myVoteValue)
                assertEquals(2, held.suggestions[0].notInterested)
                assertEquals("Louvre", held.suggestions[1].name)
                assertTrue(
                    sameJson(
                        device.server.requests(TripAiWire.VOTE_PATH)[0].body,
                        obj("p_suggestion" to lower(draftId), "p_revision" to 1, "p_value" to "no"),
                    ),
                )
                // Discard answers the whole state.
                device.server.answers[TripAiWire.DISCARD_PATH] =
                    200 to exampleState(suggestions = listOf(exampleSuggestion(status = "discarded")), serverTime = "2026-12-16T12:05:00Z")
                device.store.perform(TripAiAction.Discard(listOf(TripAiItem(draftId, 1))), tripId)
                assertTrue(
                    device.store
                        .state(tripId)
                        ?.suggestions
                        ?.size == 1 &&
                        device.store
                            .state(tripId)
                            ?.suggestions
                            ?.get(0)
                            ?.statusValue == TripAiSuggestionStatus.DISCARDED,
                )
                // revoke answers `{"revoked": bool}`.
                device.server.answers[TripAiWire.REVOKE_PATH] = 200 to obj("revoked" to true)
                val revoked = device.store.perform(TripAiAction.RevokeConsent, tripId)
                assertEquals(true, revoked?.revoked)
                device.server.answers[TripAiWire.ADMIN_PATH] =
                    200 to obj("tripId" to lower(tripId), "adminIds" to listOf(lower(meId)), "memberRole" to "editor")
                val admin = device.store.perform(TripAiAction.SetAdmin(meId, true), tripId)
                assertEquals(TripAiAdmins(tripId, listOf(meId), "editor"), admin?.admins)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `an older reply never replaces a newer state`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                device.server.states = mutableListOf(exampleState(suggestions = emptyList(), serverTime = "2026-12-16T12:10:00Z"))
                device.store.refresh(tripId)
                device.server.states = mutableListOf(exampleState(serverTime = "2026-12-16T12:00:00Z"))
                device.store.refresh(tripId)
                assertEquals(
                    true,
                    device.store
                        .state(tripId)
                        ?.suggestions
                        ?.isEmpty(),
                )
                device.server.states = mutableListOf(exampleState(serverTime = "2026-12-16T12:20:00Z"))
                device.store.refresh(tripId)
                assertEquals(
                    1,
                    device.store
                        .state(tripId)
                        ?.suggestions
                        ?.size,
                )
            } finally {
                device.remove()
            }
        }

    // Cache and the account

    @Test
    fun `cached state is readable offline`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                shared(device)
                device.store.refresh(tripId)
                val file = File(File(device.directory, device.auth.accountScope), "${lower(tripId)}.json")
                val stored = Json.parseToJsonElement(file.readText()).jsonObject
                assertTrue(
                    stored.getValue("v").jsonPrimitive.int == 1 &&
                        stored.getValue("scope").jsonPrimitive.content == device.auth.accountScope,
                )
                assertEquals(1_800_000_000, stored.getValue("fetchedAt").jsonPrimitive.int)
                assertEquals(TripAiState.KEYS.toSet(), stored.getValue("state").jsonObject.keys)
                // The app launches again with no network: the trip still shows its suggestions.
                val relaunched = device.makeStore()
                device.server.offline = true
                assertNull(relaunched.state(tripId))
                relaunched.open(tripId)
                assertEquals(listOf(draftId), relaunched.state(tripId)?.suggestions?.map { it.id })
                assertNull(relaunched.error(tripId))
                // Another trip's file is never read for this one.
                file.copyTo(File(file.parentFile, "${lower(stopId)}.json"))
                relaunched.open(stopId)
                assertNull(relaunched.state(stopId))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `account change drops state cache and ledger`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                shared(device)
                device.store.probeIfNeeded()
                device.store.refresh(tripId)
                TripAiLedger.save(device.prefs, device.auth.accountScope, tripId, setOf(lower(UUID.randomUUID())))
                TripAiLedger.save(device.prefs, "someone-else", stopId, setOf(lower(UUID.randomUUID())))
                assertTrue(device.store.state(tripId) != null && device.store.isAvailable.value == true)
                device.store.resetForAccountTransition()
                assertTrue(device.store.state(tripId) == null && device.store.isAvailable.value == null && !device.store.isPolling(tripId))
                assertFalse(device.directory.exists())
                assertTrue(TripAiLedger.load(device.prefs, device.auth.accountScope, tripId).isEmpty())
                assertTrue(TripAiLedger.load(device.prefs, "someone-else", stopId).isEmpty())
                // Account deletion only for the account's own scope.
                shared(device)
                device.store.refresh(tripId)
                device.store.removeDeletedAccountData("someone-else")
                assertNotNull(device.store.state(tripId))
                device.store.removeDeletedAccountData(device.auth.accountScope)
                assertNull(device.store.state(tripId))
            } finally {
                device.remove()
            }
        }

    // Polling

    @Test
    fun `polling is fast only while a run or poll is active`() {
        assertTrue(TripAiPolling.active == 30.seconds && TripAiPolling.idle == 120.seconds)
        assertEquals(120.seconds, TripAiPolling.interval(null))
        assertEquals(120.seconds, TripAiPolling.interval(decode(exampleState())))
        assertEquals(30.seconds, TripAiPolling.interval(decode(exampleState(run = exampleRun(status = "generating", stage = "places")))))
        assertEquals(120.seconds, TripAiPolling.interval(decode(exampleState(run = exampleRun(status = "questions")))))
        assertEquals(30.seconds, TripAiPolling.interval(decode(exampleState(suggestions = listOf(exampleSuggestion(pollOpen = true))))))
        assertEquals(
            120.seconds,
            TripAiPolling.interval(decode(exampleState(suggestions = listOf(exampleSuggestion(status = "accepted", pollOpen = true))))),
        )
        // Someone else's generating run counts too.
        assertEquals(
            30.seconds,
            TripAiPolling.interval(decode(exampleState(run = exampleRun(status = "generating", stage = "model", mine = false)))),
        )
    }

    @Test
    fun `polling stops when the trip leaves the screen`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                shared(device, run = exampleRun(status = "generating", stage = "model"))
                val store = device.store
                store.startPolling(tripId)
                store.startPolling(tripId) // a second screen of the same trip shares the one poller
                runCurrent()
                assertTrue(device.server.stateReads == 1 && device.gate.isWaiting, "first read")
                assertEquals(listOf(30.seconds), device.gate.durations, "a generating run is polled every 30 s")
                device.server.states = mutableListOf(exampleState(mode = "shared", serverTime = "2026-12-16T12:01:00Z"))
                device.gate.tick()
                runCurrent()
                assertTrue(device.server.stateReads == 2 && device.gate.isWaiting, "second read")
                assertEquals(listOf(30.seconds, 120.seconds), device.gate.durations, "a ready run is polled every 120 s")
                store.stopPolling(tripId)
                assertTrue(store.isPolling(tripId), "one screen still shows the trip")
                device.gate.tick()
                runCurrent()
                assertTrue(device.server.stateReads == 3 && device.gate.isWaiting, "third read")
                store.stopPolling(tripId)
                assertFalse(store.isPolling(tripId))
                runCurrent()
                assertTrue(device.server.stateReads == 3 && !device.gate.isWaiting, "off screen, nothing is read and nothing is waiting")
                device.gate.tick()
                runCurrent()
                assertEquals(3, device.server.stateReads)
                // Back on screen, it starts again, and a server without the feature is never polled.
                store.startPolling(tripId)
                runCurrent()
                assertEquals(4, device.server.stateReads)
                store.stopPolling(tripId)
                val absent = TripAiDevice(this)
                try {
                    absent.server.probe = 404 to obj("code" to "PGRST202", "message" to "no")
                    absent.store.startPolling(tripId)
                    runCurrent()
                    assertTrue(absent.store.isAvailable.value == false && !absent.store.isPolling(tripId), "probe")
                    assertEquals(0, absent.server.stateReads)
                } finally {
                    absent.remove()
                }
            } finally {
                device.remove()
            }
        }

    // Local trips: the store hands accepted drafts on

    @Test
    fun `the store hands a fresh local state to the applier`() =
        runTest {
            val device = TripAiDevice(this)
            try {
                val seen = mutableListOf<TripAiState>()
                device.store.onLocalState = { seen += it }
                local(device, suggestions = listOf(exampleSuggestion(status = "accepted", acceptedItem = UUID.randomUUID())))
                device.store.refresh(tripId)
                assertTrue(seen.size == 1 && seen[0].mode == com.mwbm.clearlist.core.network.TripAiMode.LOCAL)
                // Not for a shared trip, and not for a copy read from the cache.
                val sharedDevice = TripAiDevice(this)
                try {
                    var sharedSeen = 0
                    sharedDevice.store.onLocalState = { sharedSeen += 1 }
                    shared(sharedDevice)
                    sharedDevice.store.refresh(tripId)
                    assertEquals(0, sharedSeen)
                } finally {
                    sharedDevice.remove()
                }
                val relaunched = device.makeStore()
                var cachedSeen = 0
                relaunched.onLocalState = { cachedSeen += 1 }
                device.server.offline = true
                relaunched.open(tripId)
                assertTrue(relaunched.state(tripId) != null && cachedSeen == 0)
            } finally {
                device.remove()
            }
        }

    // The fakes

    /** A polling clock the test ticks by hand: `sleep` waits until [tick] (or a cancel). */
    private class PollGate {
        val durations = mutableListOf<Duration>()
        private var waiter: CompletableDeferred<Boolean>? = null

        suspend fun sleep(duration: Duration): Boolean {
            durations += duration
            val own = CompletableDeferred<Boolean>()
            waiter = own
            try {
                return own.await()
            } finally {
                if (waiter === own) waiter = null
            }
        }

        val isWaiting: Boolean get() = waiter != null

        fun tick() {
            waiter?.complete(true)
        }
    }

    /** A stub of PostgREST and the `trip-ai` function: scripted answers by path, every request logged. */
    private class TripAiServer : HttpTransport {
        data class Sent(
            val path: String,
            val body: JsonObject,
        ) {
            val op: String? get() = (body["op"] as? JsonPrimitive)?.content
        }

        val log = mutableListOf<Sent>()
        var offline = false

        /** Answers by path (and `op` for the Edge function, as `edge:<op>`): status and JSON. */
        val answers = HashMap<String, Pair<Int, JsonElement>>()
        var probe: Pair<Int, JsonElement> = 200 to emptyLocalState(UUID.fromString(TripAiWire.ZERO_ID))

        /** The next states the state RPC answers with (the last one repeats). */
        var states: MutableList<JsonObject> = mutableListOf()

        fun requests(path: String): List<Sent> = log.filter { it.path == path }

        fun edge(op: String): List<Sent> = log.filter { it.path == TripAiWire.EDGE_PATH && it.op == op }

        val stateReads: Int
            get() = requests(TripAiWire.STATE_PATH).count { (it.body["p_trip"] as? JsonPrimitive)?.content != TripAiWire.ZERO_ID }

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val path = request.url.encodedPath
            val text = request.body?.let { body -> Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()
            val body = text.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it) as? JsonObject } ?: JsonObject(emptyMap())
            log += Sent(path, body)
            if (offline) throw IOException("The Internet connection appears to be offline.")
            val op = (body["op"] as? JsonPrimitive)?.content
            val answer: Pair<Int, JsonElement> =
                when {
                    path == TripAiWire.STATE_PATH && (body["p_trip"] as? JsonPrimitive)?.content == TripAiWire.ZERO_ID -> probe
                    path == TripAiWire.EDGE_PATH && op != null && answers["edge:$op"] != null -> answers.getValue("edge:$op")
                    path == TripAiWire.STATE_PATH && states.isNotEmpty() -> 200 to (if (states.size > 1) states.removeAt(0) else states[0])
                    answers[path] != null -> answers.getValue(path)
                    else -> 404 to obj("code" to "PGRST202", "message" to "Not found")
                }
            return HttpResponse(answer.first, answer.second.toString())
        }
    }

    private class TripAiDevice(
        private val test: TestScope,
    ) {
        val server = TripAiServer()
        val gate = PollGate()
        val prefs = InMemoryPreferenceStore()
        val directory: File = File(createTempDirectory("trip-ai").toFile(), "trip-ai")
        private val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(
                config,
                server,
                InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, lower(meId))),
                test.backgroundScope,
            )
        private val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        val store: TripAiStore = makeStore()

        /** A fresh store on the same files: the app launched again. */
        fun makeStore(): TripAiStore =
            TripAiStore(
                auth,
                TripAiClient(rest),
                test.backgroundScope,
                TripAiCache(directory),
                prefs,
                now = { Instant.ofEpochSecond(1_800_000_000) },
                sleep = gate::sleep,
            )

        fun remove() {
            directory.parentFile.deleteRecursively()
        }
    }
}
