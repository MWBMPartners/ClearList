package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The `places` function's requests and replies (supabase/functions/places/handler.ts:70-110, maps.ts toSuggestion and
 * toPlace; M4 design §2.2). The Android counterpart of iOS `PlaceTests.placeFromAMapItemUsesItsNameCoordinatesAndZone`:
 * where iPhone maps an `MKMapItem`, Android maps the server's answers, through the same bounds.
 */
class PlacesReplyTest {
    /**
     * The add bar's lookup is centred on the stop's place: `near` is an object of two JSON numbers, which is all the server takes
     * (handler.ts `coordinate`), in the contract's order (API_CONTRACT §3.15, `autocomplete`).
     */
    @Test
    fun `an autocomplete centred on a place sends it as near`() {
        val london = Place("London", "England, United Kingdom", 51.5074, -0.1278, null, "Europe/London")
        assertEquals(
            """{"op":"autocomplete","q":"tapas","near":{"lat":51.5074,"lng":-0.1278},"lang":"en-GB"}""",
            PlacesReply.autocompleteBody("tapas", "en-GB", london).toString(),
        )
    }

    @Test
    fun `suggestions and places decode`() {
        assertEquals(
            """{"op":"autocomplete","q":"sagrada fam","lang":"en-GB"}""",
            PlacesReply.autocompleteBody("sagrada fam", "en-GB").toString(),
        )
        assertEquals(JsonPrimitive("/v1/search?q=x"), PlacesReply.geocodeBody("/v1/search?q=x", "en-GB")["completion"])

        val rows =
            (0 until 10).joinToString(",") { """{"title":"Place $it","subtitle":"Somewhere $it","completion":"/v1/search?q=p$it"}""" }
        val many = assertIs<PlacesOutcome.Suggestions>(PlacesReply.suggestions(200, """{"results":[$rows]}""")).suggestions
        assertEquals(8, many.size)
        assertEquals(PlaceSuggestion("Place 3", "Somewhere 3", "/v1/search?q=p3"), many[3])

        // A suggestion with Apple's location carries its place (6 decimals, the server's zone, no Maps ID); one without
        // a title or completion is dropped; a missing subtitle reads as empty.
        val reply =
            """{"results":[""" +
                """{"title":"Sagrada Família","subtitle":"Carrer de Mallorca, 401, Barcelona, Spain","completion":"/v1/search?q=s",""" +
                """"place":{"name":"Sagrada Família","address":"Carrer de Mallorca, 401, Barcelona, Spain","lat":41.40362949,""" +
                """"lng":2.17435551,"tz":"Europe/Madrid","mapsID":"ignored"}},""" +
                """{"subtitle":"No title","completion":"/v1/search?q=n"},{"title":"No completion"},""" +
                """{"title":"Big Ben","completion":"/v1/search?q=b","place":{"name":"Big Ben","lat":95,"lng":0,"tz":"Europe/London"}}]}"""
        val found = assertIs<PlacesOutcome.Suggestions>(PlacesReply.suggestions(200, reply)).suggestions
        assertEquals(listOf("Sagrada Família", "Big Ben"), found.map { it.title })
        assertEquals(
            Place("Sagrada Família", "Carrer de Mallorca, 401, Barcelona, Spain", 41.403629, 2.174356, null, "Europe/Madrid"),
            found[0].place,
        )
        assertEquals("", found[1].subtitle)
        assertEquals(null, found[1].place) // out of range: no place, so it's geocoded

        // Geocode: the Maps ID when valid, the bounds on every field.
        val geocoded =
            """{"results":[{"name":"  Sagrada Família ","address":"Carrer de Mallorca, 401","lat":41.403629,"lng":2.174356,""" +
                """"mapsID":"I6FD7B6A1B8C2D3E4","tz":"Europe/Madrid"},""" +
                """{"name":"Bad id","lat":1,"lng":2,"mapsID":"has space","tz":"Etc/GMT"},""" +
                """{"name":"No coordinates"}]}"""
        val places = assertIs<PlacesOutcome.Places>(PlacesReply.places(200, geocoded)).places
        assertEquals(
            listOf(
                Place("Sagrada Família", "Carrer de Mallorca, 401", 41.403629, 2.174356, "I6FD7B6A1B8C2D3E4", "Europe/Madrid"),
                Place("Bad id", null, 1.0, 2.0, null, "Etc/GMT"),
            ),
            places,
        )

        // The gate and the account's limit, as for weather; anything else fails.
        assertEquals(
            PlacesOutcome.Unavailable(21_600.0),
            PlacesReply.suggestions(503, """{"code":"maps_unconfigured","retryAfter":21600}"""),
        )
        assertEquals(PlacesOutcome.Unavailable(120.0), PlacesReply.places(503, """{"code":"maps_unavailable","retryAfter":120}"""))
        assertEquals(PlacesOutcome.RetryAfter(60.0), PlacesReply.suggestions(429, """{"retryAfter":1}"""))
        for (status in listOf(400, 422, 500, 502, 504)) assertEquals(PlacesOutcome.Failed, PlacesReply.suggestions(status, "{}"))
        assertEquals(PlacesOutcome.Failed, PlacesReply.places(200, """{"results":{}}"""))
    }

    /** The `eta` op (API_CONTRACT §3.15; holiday plan M6): the body, the entries in order with null for no route, and each status. */
    @Test
    fun `eta requests and replies`() {
        assertEquals(
            """{"op":"eta","from":{"lat":51.519413,"lng":-0.126957},"to":[{"lat":51.5,"lng":-0.1}],"mode":"walk"}""",
            PlacesReply.etaBody(51.519413 to -0.126957, listOf(51.5 to -0.1), "walk", null).toString(),
        )
        assertEquals(
            JsonPrimitive("2026-11-21T09:30:00Z"),
            PlacesReply.etaBody(1.0 to 2.0, listOf(3.0 to 4.0), "drive", "2026-11-21T09:30:00Z")["departAt"],
        )
        assertEquals(
            EtaOutcome.Etas(listOf(PlacesEta(840, 1100), null)),
            PlacesReply.etas(200, """{"etas":[{"seconds":840,"meters":1100},null]}""", 2),
        )
        assertEquals(EtaOutcome.Failed, PlacesReply.etas(200, """{"etas":[null]}""", 2), "one entry per destination")
        assertEquals(EtaOutcome.Failed, PlacesReply.etas(200, """{"etas":[{"seconds":-1,"meters":1}]}""", 1))
        assertEquals(EtaOutcome.Failed, PlacesReply.etas(200, """{"results":[]}""", 1))
        assertEquals(
            EtaOutcome.Unavailable(21_600.0, true),
            PlacesReply.etas(503, """{"code":"maps_unconfigured","retryAfter":21600}""", 1),
        )
        assertEquals(EtaOutcome.Unavailable(120.0, false), PlacesReply.etas(503, """{"code":"maps_unavailable","retryAfter":120}""", 1))
        assertEquals(EtaOutcome.RetryAfter(75.0), PlacesReply.etas(429, """{"retryAfter":75}""", 1))
        assertEquals(EtaOutcome.RetryAfter(60.0), PlacesReply.etas(429, """{"retryAfter":1}""", 1))
        assertEquals(EtaOutcome.Invalid, PlacesReply.etas(422, "{}", 1))
        for (status in listOf(400, 403, 500, 502, 504)) assertEquals(EtaOutcome.Failed, PlacesReply.etas(status, "{}", 1))
    }
}
