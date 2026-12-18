package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Find a Place on Android over the `places` function (holiday plan M4, docs/plans/designs/M4-places-weather.md §5, §6):
 * the debounce, cancellation and memory that keep the quota, the states iOS's `PlaceSearch` has, resolving a tapped
 * suggestion, and the gate. On virtual time; the function is a stub.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceSearchTest {
    private class Stub {
        var now: Instant = Instant.parse("2026-11-07T10:00:00Z")
        var signedIn = true
        val prefs = InMemoryPreferenceStore()
        var autocomplete: (String) -> Pair<Int, String> = { q -> 200 to results(q, 3) }
        var geocode: Pair<Int, String> = 200 to """{"results":[]}"""
        var delay = kotlin.time.Duration.ZERO

        /** The `q` of each autocomplete sent (and its whole body), and each geocode's completion. */
        val queries = mutableListOf<String>()
        val bodies = mutableListOf<JsonObject>()
        val completions = mutableListOf<String>()
        var cancelled = 0

        val signInChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        fun search(scope: TestScope): PlaceSearch =
            PlaceSearch(
                scope = scope.backgroundScope,
                fetch = ::answer,
                isSignedIn = { signedIn },
                gate = ServiceGate(prefs, PlaceSearch.GATE_KEY) { now },
                clock = { now },
                language = { "en-GB" },
                signInChanges = signInChanges,
            )

        private suspend fun answer(body: JsonObject): HttpResponse {
            val op = body["op"]?.jsonPrimitive?.content
            try {
                if (delay > kotlin.time.Duration.ZERO) delay(delay)
            } catch (e: CancellationException) {
                cancelled++
                throw e
            }
            return if (op == "autocomplete") {
                val q = body["q"]!!.jsonPrimitive.content
                queries += q
                bodies += body
                autocomplete(q).let { HttpResponse(it.first, it.second) }
            } else {
                completions += body["completion"]!!.jsonPrimitive.content
                HttpResponse(geocode.first, geocode.second)
            }
        }
    }

    private companion object {
        fun results(
            q: String,
            count: Int,
        ) = """{"results":[""" +
            (0 until count).joinToString(",") { """{"title":"Place $it","subtitle":"Somewhere $it","completion":"/v1/search?q=$q$it"}""" } +
            "]}"
    }

    private fun TestScope.pause() {
        advanceTimeBy(PlaceSearch.DEBOUNCE + 1.milliseconds)
        runCurrent()
    }

    /**
     * Port of iOS `PlaceTests.placeSearchShowsTheFirstEightSuggestionsAndResolvesTheTappedOne` (PlaceTests.swift:470-504),
     * with Android's `places` function standing in for MapKit's completer.
     */
    @Test
    fun `place search shows the first eight suggestions and resolves the tapped one`() =
        runTest {
            val stub = Stub()
            val search = stub.search(this)
            search.setQuery("s")
            pause()
            assertTrue(stub.queries.isEmpty()) // under 2 characters: nothing asked
            stub.autocomplete = { q -> 200 to results(q, 10) }
            search.setQuery("  sa  ")
            assertTrue(search.state.value.isSearching && !search.state.value.showsNoResults)
            pause()
            assertEquals(listOf("sa"), stub.queries)
            val state = search.state.value
            assertEquals(8, state.suggestions.size)
            assertEquals(PlaceSearch.Suggestion(3, "Place 3", "Somewhere 3"), state.suggestions[3])
            assertFalse(state.isSearching || state.failed)

            stub.geocode = 200 to """{"results":[{"name":"  Place 3 ","lat":41.40362949,"lng":2.17435551,"tz":"Europe/Madrid"}]}"""
            val place = search.resolve(state.suggestions[3])
            assertEquals("Place 3", place?.name)
            assertEquals(41.403629, place?.latitude)
            assertEquals(listOf("/v1/search?q=sa3"), stub.completions)
            assertFalse(search.state.value.isResolving || search.state.value.resolveFailed)

            stub.geocode = 200 to """{"results":[]}"""
            assertNull(search.resolve(state.suggestions[0]))
            assertTrue(search.state.value.resolveFailed)

            // No results, then a failure, then a short query clears everything.
            stub.autocomplete = { 200 to """{"results":[]}""" }
            search.setQuery("sag")
            pause()
            assertTrue(search.state.value.showsNoResults)
            stub.autocomplete = { 500 to """{"code":"upstream_failed"}""" }
            search.setQuery("saga")
            pause()
            assertTrue(
                search.state.value.failed &&
                    search.state.value.suggestions
                        .isEmpty() &&
                    !search.state.value.showsNoResults,
            )
            search.setQuery("s")
            assertTrue(
                search.state.value.suggestions
                    .isEmpty() &&
                    !search.state.value.failed,
            )

            // A late answer for a query that has since been cleared is ignored.
            stub.autocomplete = { q -> 200 to results(q, 2) }
            stub.delay = 200.milliseconds
            search.setQuery("sagr")
            pause()
            search.setQuery("s")
            advanceTimeBy(250)
            runCurrent()
            assertEquals("sagr", stub.queries.last())
            assertTrue(
                search.state.value.suggestions
                    .isEmpty(),
            )
        }

    @Test
    fun `queries are debounced and the previous request cancelled`() =
        runTest {
            val stub = Stub()
            val search = stub.search(this)
            // Typing without a pause asks once, for the last text.
            search.setQuery("ba")
            advanceTimeBy(200)
            search.setQuery("bar")
            advanceTimeBy(200)
            search.setQuery("barc")
            pause()
            assertEquals(listOf("barc"), stub.queries)

            // A newer pause cancels the request in flight: only its answer shows.
            stub.delay = 1000.milliseconds
            search.setQuery("barce")
            pause()
            search.setQuery("barcel")
            pause()
            assertEquals(1, stub.cancelled)
            advanceTimeBy(1001)
            runCurrent()
            assertEquals(listOf("barc", "barcel"), stub.queries)
            assertEquals(3, search.state.value.suggestions.size)
            assertFalse(search.state.value.isSearching)
        }

    @Test
    fun `short and repeated queries aren't sent`() =
        runTest {
            // The server's form of a query: trimmed, spaces folded; 2 characters to 100 scalars.
            assertEquals("sagrada familia", PlaceSearch.normalized("  sagrada \n\t familia "))
            assertNull(PlaceSearch.normalized("s"))
            assertNull(PlaceSearch.normalized("   "))
            assertNull(PlaceSearch.normalized("é")) // one character, two scalars
            assertEquals("ée", PlaceSearch.normalized("ée"))
            assertEquals(100, PlaceSearch.normalized("a".repeat(100))?.length)
            assertNull(PlaceSearch.normalized("a".repeat(101)))

            val stub = Stub()
            val search = stub.search(this)
            for (text in listOf("s", "  ", "é", "a".repeat(101))) {
                search.setQuery(text)
                pause()
            }
            assertTrue(stub.queries.isEmpty())

            // Backspacing and retyping is answered from memory for 10 minutes.
            search.setQuery("sag")
            pause()
            search.setQuery("sa")
            pause()
            search.setQuery("sag")
            pause()
            assertEquals(listOf("sag", "sa"), stub.queries)
            assertEquals(3, search.state.value.suggestions.size)
            assertFalse(search.state.value.isSearching)
            // The same text again changes nothing and asks nothing.
            search.setQuery("sag")
            pause()
            assertFalse(search.state.value.isSearching)
            stub.now = stub.now.plusSeconds(10 * 60)
            search.setQuery("sa")
            pause()
            assertEquals(listOf("sag", "sa", "sa"), stub.queries)
        }

    /**
     * Port of iOS `PlaceTests.placeSearchLooksNearTheStaysStop` (F7 §3, docs/plans/designs/F7-suggest-dont-decide.md): a
     * search centred on a point sends it as `near`. Android also remembers answers: the same words with no point, or near
     * another town, are another question; a point in the same tenth of a degree (the server's rounding) is the same one.
     */
    @Test
    fun `place search looks near the stay's stop`() =
        runTest {
            val stub = Stub()
            val search = stub.search(this)
            search.setQuery("table bay", TravelPoint(-33.9249, 18.4241))
            pause()
            val near = stub.bodies.single()["near"]!!.jsonObject
            assertEquals(-33.9249, near["lat"]!!.jsonPrimitive.double)
            assertEquals(18.4241, near["lng"]!!.jsonPrimitive.double)
            assertEquals(3, search.state.value.suggestions.size)

            search.setQuery("table bay")
            pause()
            assertNull(stub.bodies[1]["near"], "No point, no hint")
            search.setQuery("table bay", TravelPoint(-26.2041, 28.0473))
            pause()
            assertEquals(3, stub.bodies.size, "Near another town is asked again")
            search.setQuery("table bay", TravelPoint(-33.93, 18.42))
            pause()
            assertEquals(3, stub.bodies.size, "The same tenth of a degree is answered from memory")
            assertEquals(3, search.state.value.suggestions.size)
            assertFalse(search.state.value.isSearching)
        }

    @Test
    fun `a suggestion without a place is resolved by geocode`() =
        runTest {
            val stub = Stub()
            stub.autocomplete = {
                200 to
                    """{"results":[{"title":"Sagrada Família","subtitle":"Barcelona","completion":"/v1/search?q=s",""" +
                    """"place":{"name":"Sagrada Família","address":"Barcelona","lat":41.403629,"lng":2.174356,"tz":"Europe/Madrid"}},""" +
                    """{"title":"BCN Airport","subtitle":"El Prat","completion":"/v1/search?q=b"}]}"""
            }
            stub.geocode =
                200 to
                """{"results":[{"name":"BCN Airport","address":"El Prat","lat":41.2974,"lng":2.0833,"mapsID":"IABC","tz":"Europe/Madrid"}]}"""
            val search = stub.search(this)
            search.setQuery("barcelona")
            pause()
            val (sagrada, airport) = search.state.value.suggestions
            // Its answer carried the place: no second call.
            assertEquals(Place("Sagrada Família", "Barcelona", 41.403629, 2.174356, null, "Europe/Madrid"), search.resolve(sagrada))
            assertTrue(stub.completions.isEmpty())
            // Without one, the completion is geocoded: the Maps ID comes with it.
            assertEquals(Place("BCN Airport", "El Prat", 41.2974, 2.0833, "IABC", "Europe/Madrid"), search.resolve(airport))
            assertEquals(listOf("/v1/search?q=b"), stub.completions)
            // A suggestion from another answer isn't resolved.
            assertNull(search.resolve(PlaceSearch.Suggestion(1, "Someplace else", "El Prat")))
        }

    @Test
    fun `a cancelled resolve (back, close, rotate) leaves nothing spinning and is not a failure`() =
        runTest {
            val stub = Stub()
            stub.autocomplete = { 200 to """{"results":[{"title":"BCN Airport","subtitle":"El Prat","completion":"/v1/search?q=b"}]}""" }
            val search = stub.search(this)
            search.setQuery("barcelona")
            pause()
            val airport =
                search.state.value.suggestions
                    .single()
            stub.delay = 5_000.milliseconds
            val resolving = launch { search.resolve(airport) }
            runCurrent()
            assertTrue(search.state.value.isResolving)
            resolving.cancel()
            runCurrent()
            assertFalse(search.state.value.isResolving)
            assertFalse(search.state.value.resolveFailed)
            // The next Find a Place resolves as usual.
            stub.delay = kotlin.time.Duration.ZERO
            stub.geocode =
                200 to """{"results":[{"name":"BCN Airport","address":"El Prat","lat":41.2974,"lng":2.0833,"tz":"Europe/Madrid"}]}"""
            assertEquals("BCN Airport", search.resolve(airport)?.name)
        }

    @Test
    fun `availability follows sign-in and a closed gate coming back at its expiry`() =
        runTest {
            val stub = Stub()
            val search = stub.search(this)
            val seen = mutableListOf<Boolean>()
            backgroundScope.launch { search.availability.toList(seen) }
            runCurrent()
            assertEquals(listOf(true), seen)
            // A 503 closes the gate for 60 s: hidden now, and back at the expiry with nothing else changing.
            search.gate.close(60.0)
            runCurrent()
            assertEquals(listOf(true, false), seen)
            stub.now = stub.now.plusSeconds(61)
            advanceTimeBy(61_000)
            runCurrent()
            assertEquals(listOf(true, false, true), seen)
            // Signing out hides it, signing in brings it back.
            stub.signedIn = false
            stub.signInChanges.emit(Unit)
            runCurrent()
            stub.signedIn = true
            stub.signInChanges.emit(Unit)
            runCurrent()
            assertEquals(listOf(true, false, true, false, true), seen)
        }

    @Test
    fun `unconfigured place search hides find on map`() =
        runTest {
            val stub = Stub()
            stub.signedIn = false
            val search = stub.search(this)
            assertFalse(search.isAvailable) // signed out: no place search
            search.setQuery("sagrada")
            pause()
            assertTrue(stub.queries.isEmpty())
            assertTrue(search.state.value.failed)

            stub.signedIn = true
            assertTrue(search.isAvailable)
            stub.autocomplete = { 503 to """{"error":"Place search isn't available yet.","code":"maps_unconfigured","retryAfter":21600}""" }
            search.setQuery("sagrada f")
            pause()
            assertEquals(listOf("sagrada f"), stub.queries)
            assertTrue(search.state.value.failed)
            assertFalse(search.isAvailable)
            // Nothing more is asked while the gate is closed, by this search or a new one on the device.
            search.setQuery("sagrada fa")
            pause()
            assertEquals(1, stub.queries.size)
            assertFalse(stub.search(this).isAvailable)
            stub.now = stub.now.plusSeconds(21_601)
            assertTrue(search.isAvailable)
        }
}
