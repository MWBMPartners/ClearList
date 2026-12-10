package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.PlaceSuggestion
import com.mwbm.clearlist.core.network.PlacesOutcome
import com.mwbm.clearlist.core.network.PlacesReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

/**
 * Find a Place on Android: search as you type through the `places` function (iPhone uses MapKit's completer on the
 * device, iOS `PlaceSearch`, ServicesPlaceSearch.swift:94-188; M4 design §5, §6). The same states as iOS, read from
 * [state]; type into [setQuery], show [State.suggestions] (the first 8) and [resolve] the one tapped.
 *
 * Quota rules (design §6): a query is sent only after a [DEBOUNCE] pause, and a newer one cancels the request in
 * flight (`debounce` → `mapLatest`), so only the last pause is asked; fewer than 2 characters (graphemes) or more than
 * 100 scalars ask nothing; the last [MEMORY_SIZE] answers are kept [MEMORY_FOR], so backspacing or repeating a query
 * doesn't ask again. Signed out, or while [gate] is closed (a 503: `maps_unconfigured` until the owner sets Apple's
 * keys), nothing is asked and [isAvailable] is false, which hides "Find on Map".
 *
 * Runs in [scope] (the screen's); use from its thread.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
public class PlaceSearch(
    private val scope: CoroutineScope,
    private val fetch: suspend (JsonObject) -> HttpResponse,
    private val isSignedIn: () -> Boolean,
    public val gate: ServiceGate,
    private val clock: () -> Instant = Instant::now,
    private val language: () -> String = { WeatherRequest.language() },
    /** Emits when the person signs in or out, so [availability] re-reads [isSignedIn]. */
    private val signInChanges: Flow<Any?> = emptyFlow(),
) {
    /** One row (iOS `PlaceSearch.Suggestion`): its position in the results is its id (`place-result-<id>`). */
    public data class Suggestion(
        val id: Int,
        val title: String,
        val subtitle: String,
    )

    /** What the search page shows (iOS's observed properties, ServicesPlaceSearch.swift:105-121). */
    public data class State(
        val query: String = "",
        val suggestions: List<Suggestion> = emptyList(),
        /** The search failed for the current query ("Place search isn't available right now."). */
        val failed: Boolean = false,
        /** A query is waiting for its answer (so "No places found" waits). */
        val isSearching: Boolean = false,
        /** A tapped suggestion is being resolved (the rows are disabled, a progress view shows). */
        val isResolving: Boolean = false,
        /** The last resolve found no place ("Couldn't find that place. Try another."). */
        val resolveFailed: Boolean = false,
    ) {
        /** Whether the current query was answered with nothing ("No places found"). */
        val showsNoResults: Boolean get() = !isSearching && !failed && suggestions.isEmpty() && normalized(query) != null
    }

    public companion object {
        /** Until when (seconds since 1970) `places` said it can't answer; Android only, device state (design §5). */
        public const val GATE_KEY: String = "clearlist.places.unavailableUntil"

        public const val MINIMUM_QUERY: Int = 2
        public const val MAXIMUM_QUERY_SCALARS: Int = 100
        public val DEBOUNCE: kotlin.time.Duration = 350.milliseconds
        public const val MEMORY_SIZE: Int = 50
        public val MEMORY_FOR: Duration = Duration.ofMinutes(10)

        /**
         * The query as the server reads it (trimmed, each run of spaces and line breaks one space), or null when it isn't
         * searched: under [MINIMUM_QUERY] characters or over [MAXIMUM_QUERY_SCALARS] scalars (places/handler.ts:36-42).
         */
        public fun normalized(query: String): String? {
            val folded =
                buildString {
                    var space = false
                    for (char in SwiftText.trimmed(query)) {
                        if (SwiftText.isWhitespaceOrNewline(char)) {
                            space = true
                        } else {
                            if (space) append(' ')
                            space = false
                            append(char)
                        }
                    }
                }
            if (folded.graphemeCount() < MINIMUM_QUERY || folded.codePointCount(0, folded.length) > MAXIMUM_QUERY_SCALARS) return null
            return folded
        }
    }

    private val current = MutableStateFlow(State())
    public val state: StateFlow<State> = current.asStateFlow()

    /** The query typed and the point it's searched near, debounced into requests. */
    private val queries = MutableStateFlow<Pair<String, TravelPoint?>>("" to null)

    /** F7 §3: the point the current query is searched near (a stay's leg), or null. */
    private var near: TravelPoint? = null

    /** The suggestions shown, with their completions and places (same order as [State.suggestions]). */
    private var shown: List<PlaceSuggestion> = emptyList()

    /** Recent answers by query, oldest first. */
    private val memory =
        object : LinkedHashMap<String, Pair<List<PlaceSuggestion>, Instant>>(MEMORY_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<List<PlaceSuggestion>, Instant>>?): Boolean =
                size > MEMORY_SIZE
        }

    /** The account's rate limit holds every request. */
    private var rateLimitedUntil: Instant? = null

    init {
        queries
            .debounce(DEBOUNCE)
            .mapLatest(::search)
            .launchIn(scope)
    }

    /** Whether place search can be offered now ("Find on Map" shows): signed in, and the gate open. */
    public val isAvailable: Boolean get() = isSignedIn() && gate.isOpen()

    /**
     * [isAvailable] as it changes: when [signInChanges] emits, when the gate closes, and when a closed gate expires (a 503's
     * `retryAfter` running out), so "Find on Map" comes back without anything else changing.
     */
    public val availability: Flow<Boolean> =
        combine(signInChanges.onStart { emit(null) }, gate.unavailableUntil) { _, until -> until }
            .transformLatest { until ->
                emit(isAvailable)
                val now = clock()
                val wait = until - (now.epochSecond + now.nano / 1e9)
                if (wait > 0 && isSignedIn()) {
                    delay((wait * 1_000).toLong() + 1)
                    emit(isAvailable)
                }
            }.distinctUntilChanged()

    /**
     * The search text (iOS `query`'s `didSet`, ServicesPlaceSearch.swift:160-174). A query too short clears the results at
     * once; otherwise it's searched after the pause. F7 §3 (docs/plans/designs/F7-suggest-dont-decide.md): [near] centres
     * the search on a point (Add Stay's leg; iOS `PlaceSearch.near`), sent as `autocomplete`'s `near` hint.
     */
    public fun setQuery(
        text: String,
        near: TravelPoint? = null,
    ) {
        if (text == current.value.query && near == this.near) return
        this.near = near
        val searched = normalized(text)
        current.value =
            if (searched == null) {
                shown = emptyList()
                current.value.copy(
                    query = text,
                    suggestions = emptyList(),
                    failed = false,
                    isSearching = false,
                    isResolving = false,
                    resolveFailed = false,
                )
            } else {
                current.value.copy(query = text, failed = false, isSearching = true, isResolving = false, resolveFailed = false)
            }
        queries.value = text to near
    }

    /**
     * The tapped suggestion's place, bounded, or null; null sets [State.resolveFailed]. One resolve at a time. A
     * suggestion whose answer carried its place needs no call; any other is resolved by `geocode` of its completion
     * (ServicesPlaceSearch.swift:139-149).
     */
    public suspend fun resolve(suggestion: Suggestion): Place? {
        if (current.value.isResolving) return null
        val picked = shown.getOrNull(suggestion.id) ?: return null
        if (picked.title != suggestion.title || picked.subtitle != suggestion.subtitle) return null
        current.value = current.value.copy(isResolving = true, resolveFailed = false)
        var place: Place? = null
        var finished = false
        try {
            place = picked.place ?: geocode(picked.completion)
            finished = true
        } finally {
            // A cancelled resolve (back, close, rotate) must not leave Find a Place spinning for every later search; it
            // isn't a failure either.
            current.value = current.value.copy(isResolving = false, resolveFailed = finished && place == null)
        }
        return place
    }

    // Requests

    private suspend fun search(request: Pair<String, TravelPoint?>) {
        val (text, near) = request
        val query = normalized(text) ?: return
        // The server rounds `near` to 1 decimal (places/handler.ts), so points in the same tenth of a degree share an answer.
        val key = near?.let { "$query|${Math.round(it.lat * 10)},${Math.round(it.lng * 10)}" } ?: query
        val remembered = synchronized(memory) { memory[key] }?.takeIf { Duration.between(it.second, clock()) < MEMORY_FOR }
        if (remembered != null) return show(text, near, remembered.first)
        if (!canAsk()) return fail(text, near)
        // The body reads only the hint's coordinates.
        val hint = near?.let { Place(name = "", latitude = it.lat, longitude = it.lng) }
        when (val outcome = ask { PlacesReply.suggestions(fetch(PlacesReply.autocompleteBody(query, language(), hint))) }) {
            is PlacesOutcome.Suggestions -> {
                synchronized(memory) { memory[key] = outcome.suggestions to clock() }
                show(text, near, outcome.suggestions)
            }
            else -> {
                handle(outcome)
                fail(text, near)
            }
        }
    }

    private suspend fun geocode(completion: String): Place? {
        if (!canAsk()) return null
        return when (val outcome = ask { PlacesReply.places(fetch(PlacesReply.geocodeBody(completion, language()))) }) {
            is PlacesOutcome.Places -> outcome.places.firstOrNull()?.let(ServerBounds::place)
            else -> {
                handle(outcome)
                null
            }
        }
    }

    /**
     * The first place for a free-text query, bounded, or null (M9b design §1.8: a booking's airport, hotel or station,
     * `geocode` by `q`). Unlike [resolve] it touches no search state, so a screen's own search is left alone. One call, behind
     * the same gate and limits as every request: signed out, a closed gate or a rate limit asks nothing. The query is cut
     * to [MAXIMUM_QUERY_SCALARS] scalars at a grapheme boundary, as the server's limit reads it.
     */
    public suspend fun geocodeQuery(q: String): Place? {
        val query = normalized(ServerBounds.text(q, MAXIMUM_QUERY_SCALARS)) ?: return null
        if (!canAsk()) return null
        return when (val outcome = ask { PlacesReply.places(fetch(PlacesReply.geocodeQueryBody(query, language()))) }) {
            is PlacesOutcome.Places -> outcome.places.firstOrNull()?.let(ServerBounds::place)
            else -> {
                handle(outcome)
                null
            }
        }
    }

    /**
     * The place a plan's `@ place` names (M5 design §6; iOS `PlanPlaceResolver.resolve(query, near:)`): `autocomplete {q, near}`,
     * centred on [near] (the stop's place) when there is one, then the first suggestion's place, else `geocode` of its
     * completion; bounded, or null. Like [geocodeQuery] it touches no search state, so Find a Place is left alone, and it asks
     * behind the same gate and limits. The caller gives up after its own timeout.
     */
    public suspend fun lookup(
        q: String,
        near: Place?,
    ): Place? {
        val query = normalized(q) ?: return null
        if (!canAsk()) return null
        val first =
            when (val outcome = ask { PlacesReply.suggestions(fetch(PlacesReply.autocompleteBody(query, language(), near))) }) {
                is PlacesOutcome.Suggestions -> outcome.suggestions.firstOrNull() ?: return null
                else -> {
                    handle(outcome)
                    return null
                }
            }
        return first.place ?: geocode(first.completion)
    }

    private fun canAsk(): Boolean = isAvailable && rateLimitedUntil?.let { clock().isBefore(it) } != true

    private suspend fun ask(call: suspend () -> PlacesOutcome): PlacesOutcome =
        try {
            call()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            PlacesOutcome.Offline
        }

    private fun handle(outcome: PlacesOutcome) {
        when (outcome) {
            is PlacesOutcome.Unavailable -> gate.close(outcome.seconds)
            is PlacesOutcome.RetryAfter -> rateLimitedUntil = clock().plusMillis((outcome.seconds * 1000).toLong())
            else -> Unit
        }
    }

    /** An answer for [text]; ignored when the query has moved on (a late answer for a cleared query, iOS :176-183). */
    private fun show(
        text: String,
        near: TravelPoint?,
        suggestions: List<PlaceSuggestion>,
    ) {
        if (current.value.query != text || this.near != near) return
        shown = suggestions.take(PlacesReply.MAX_SUGGESTIONS)
        current.value =
            current.value.copy(
                suggestions = shown.mapIndexed { index, it -> Suggestion(index, it.title, it.subtitle) },
                failed = false,
                isSearching = false,
            )
    }

    private fun fail(
        text: String,
        near: TravelPoint?,
    ) {
        if (current.value.query != text || this.near != near) return
        shown = emptyList()
        current.value = current.value.copy(suggestions = emptyList(), failed = true, isSearching = false)
    }
}
