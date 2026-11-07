package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.WeatherReply.number
import com.mwbm.clearlist.core.network.WeatherReply.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One autocomplete suggestion (`places` `autocomplete`, API_CONTRACT §3.15): what the row shows, the completion that
 * `geocode` resolves, and the place itself when Apple gave its location (which saves the geocode call; M4 design §8.12).
 */
public data class PlaceSuggestion(
    val title: String,
    val subtitle: String,
    val completion: String,
    val place: Place? = null,
)

/** How one `places` request ended. */
public sealed interface PlacesOutcome {
    public data class Suggestions(
        val suggestions: List<PlaceSuggestion>,
    ) : PlacesOutcome

    public data class Places(
        val places: List<Place>,
    ) : PlacesOutcome

    /** 503 (`maps_unconfigured`, `maps_unavailable`): don't ask for this many seconds (60 s…6 h, as for weather). */
    public data class Unavailable(
        val seconds: Double,
    ) : PlacesOutcome

    /** 429, the account's rate limit: wait this many seconds (60 s…24 h). */
    public data class RetryAfter(
        val seconds: Double,
    ) : PlacesOutcome

    /** Anything else (a bad reply, 4xx, 5xx). */
    public data object Failed : PlacesOutcome

    /** No answer at all. */
    public data object Offline : PlacesOutcome
}

/**
 * The `places` function's requests and replies (supabase/functions/places/handler.ts; M4 design §2.2, §5). Android only:
 * iPhone searches with MapKit. Every place passes [ServerBounds.place], so what the server's lookup gives is what a list
 * stores.
 */
public object PlacesReply {
    /** Autocomplete shows at most this many suggestions (the server's own cap, as iOS shows the completer's first 8). */
    public const val MAX_SUGGESTIONS: Int = 8

    /** `{"op":"autocomplete","q","lang"}`; [q] already trimmed, its spaces folded, 2-100 scalars. */
    public fun autocompleteBody(
        q: String,
        language: String,
    ): JsonObject =
        buildJsonObject {
            put("op", "autocomplete")
            put("q", q)
            put("lang", language)
        }

    /** `{"op":"geocode","completion","lang"}`: a suggestion's completion, resolved to its places. */
    public fun geocodeBody(
        completion: String,
        language: String,
    ): JsonObject =
        buildJsonObject {
            put("op", "geocode")
            put("completion", completion)
            put("lang", language)
        }

    /** An `autocomplete` reply: `{ "results": [ { "title", "subtitle"?, "completion", "place"?: {…} } ] }`. */
    public fun suggestions(response: HttpResponse): PlacesOutcome = suggestions(response.status, response.body)

    public fun suggestions(
        status: Int,
        body: String,
    ): PlacesOutcome =
        read(status, body) { results ->
            PlacesOutcome.Suggestions(results.mapNotNull(::suggestion).take(MAX_SUGGESTIONS))
        }

    /** A `geocode` reply: `{ "results": [ { "name", "address"?, "lat", "lng", "mapsID"?, "tz" } ] }`. */
    public fun places(response: HttpResponse): PlacesOutcome = places(response.status, response.body)

    public fun places(
        status: Int,
        body: String,
    ): PlacesOutcome = read(status, body) { results -> PlacesOutcome.Places(results.mapNotNull { place(it, mapsIdKey = "mapsID") }) }

    private fun read(
        status: Int,
        body: String,
        results: (JsonArray) -> PlacesOutcome,
    ): PlacesOutcome {
        val json = WeatherReply.parse(body)
        when (status) {
            503 ->
                return PlacesOutcome.Unavailable(
                    WeatherReply.retryAfter(
                        json,
                        WeatherReply.UNAVAILABLE_MAX_SECONDS,
                        WeatherReply.UNAVAILABLE_MIN_SECONDS,
                        WeatherReply.UNAVAILABLE_MAX_SECONDS,
                    ),
                )
            429 ->
                return PlacesOutcome.RetryAfter(
                    WeatherReply.retryAfter(
                        json,
                        WeatherReply.RATE_LIMIT_MIN_SECONDS,
                        WeatherReply.RATE_LIMIT_MIN_SECONDS,
                        WeatherReply.RATE_LIMIT_MAX_SECONDS,
                    ),
                )
        }
        if (status != 200) return PlacesOutcome.Failed
        val rows = json?.get("results") as? JsonArray ?: return PlacesOutcome.Failed
        return results(rows)
    }

    private fun suggestion(element: JsonElement): PlaceSuggestion? {
        val json = element as? JsonObject ?: return null
        val title = json.string("title")?.takeIf { it.isNotBlank() } ?: return null
        val completion = json.string("completion")?.takeIf { it.isNotEmpty() } ?: return null
        return PlaceSuggestion(title, json.string("subtitle").orEmpty(), completion, json["place"]?.let { place(it, mapsIdKey = null) })
    }

    /** A reply's place, bounded; null without a name or both coordinates. */
    private fun place(
        element: JsonElement,
        mapsIdKey: String?,
    ): Place? {
        val json = element as? JsonObject ?: return null
        val name = json.string("name") ?: return null
        val latitude = number(json["lat"]) ?: return null
        val longitude = number(json["lng"]) ?: return null
        return ServerBounds.place(
            Place(
                name = name,
                address = json.string("address"),
                latitude = latitude,
                longitude = longitude,
                appleMapsId = mapsIdKey?.let { json.string(it) },
                timeZoneId = json.string("tz"),
            ),
        )
    }
}
