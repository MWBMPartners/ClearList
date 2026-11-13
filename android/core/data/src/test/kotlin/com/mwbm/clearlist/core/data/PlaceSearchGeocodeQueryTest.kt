package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `PlaceSearch.geocodeQuery` (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.8): a booking's airport or hotel
 * asked by free text through `places`' `geocode` with `q`, one call, behind the same gate and limits as every request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceSearchGeocodeQueryTest {
    private class Stub {
        var signedIn = true
        var reply: HttpResponse =
            HttpResponse(200, """{"results":[{"name":" BCN Airport ","lat":41.2974,"lng":2.0833,"tz":"Europe/Madrid"}]}""")
        val bodies = mutableListOf<JsonObject>()
        val prefs = InMemoryPreferenceStore()
        val now: Instant = Instant.parse("2026-11-07T10:00:00Z")

        fun search(scope: TestScope) =
            PlaceSearch(
                scope = scope.backgroundScope,
                fetch = {
                    bodies += it
                    reply
                },
                isSignedIn = { signedIn },
                gate = ServiceGate(prefs, PlaceSearch.GATE_KEY) { now },
                clock = { now },
                language = { "en-GB" },
            )
    }

    @Test
    fun `a booking's place is asked with q, once, and read back with its zone`() =
        runTest {
            val stub = Stub()
            val place = stub.search(this).geocodeQuery("  BCN   airport ")
            assertEquals("BCN Airport", place?.name)
            assertEquals("Europe/Madrid", place?.timeZoneId)
            assertEquals(1, stub.bodies.size)
            val body = stub.bodies.single()
            assertEquals(setOf("op", "q", "lang"), body.keys, "q, never a completion")
            assertEquals("geocode", body["op"]?.jsonPrimitive?.content)
            assertEquals("BCN airport", body["q"]?.jsonPrimitive?.content)
            assertEquals("en-GB", body["lang"]?.jsonPrimitive?.content)
        }

    @Test
    fun `a query too short or too long asks nothing, and a long one is cut to 100 scalars`() =
        runTest {
            val stub = Stub()
            val search = stub.search(this)
            assertNull(search.geocodeQuery("x"))
            assertTrue(stub.bodies.isEmpty())
            search.geocodeQuery("a".repeat(150))
            assertEquals(
                100,
                stub.bodies
                    .single()["q"]
                    ?.jsonPrimitive
                    ?.content
                    ?.length,
            )
        }

    @Test
    fun `signed out, a closed gate and a failed answer give no place`() =
        runTest {
            val stub = Stub()
            stub.signedIn = false
            assertNull(stub.search(this).geocodeQuery("BCN airport"))
            assertTrue(stub.bodies.isEmpty())
            stub.signedIn = true
            stub.reply =
                HttpResponse(503, """{"error":"Place search isn't available yet.","code":"maps_unconfigured","retryAfter":21600}""")
            val search = stub.search(this)
            assertNull(search.geocodeQuery("BCN airport"))
            assertNull(search.geocodeQuery("Hotel Arts"))
            assertEquals(1, stub.bodies.size, "nothing more is asked while the gate is closed")
            stub.reply = HttpResponse(200, """{"results":[]}""")
            assertNull(stub.search(this).geocodeQuery("Nowhere at all"))
        }
}
