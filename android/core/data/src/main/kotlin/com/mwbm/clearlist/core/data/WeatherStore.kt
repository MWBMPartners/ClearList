package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.WeatherMarkFetcher
import com.mwbm.clearlist.core.network.WeatherOutcome
import com.mwbm.clearlist.core.network.WeatherReply
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant

/**
 * Every forecast this device shows: from memory, then the cache files ([WeatherCache]), then the weather function
 * through [fetch] (iOS `WeatherStore`, ServicesWeatherService.swift:465-741). Weather loads only while a list with a
 * strip is on screen ([load] from its ViewModel), hours only when a day sheet opens. Signed out, nothing is asked and
 * nothing is shown.
 *
 * The backoffs are iOS's (M4 design Addendum 3):
 * - a 503 closes [gate] for its `retryAfter` (60 s…6 h, 6 h when missing): every request on the device waits;
 * - a 429 holds every request on the account for its `retryAfter` (60 s…24 h, a minute when missing), in memory;
 * - a failed reply or no connection holds only that request, for 5 minutes;
 * - a forecast already held keeps showing while the gate is closed: its days up to 48 hours old, its typical days up to 30 days.
 *
 * Loads run in [scope] (the application's, so a load outlives the screen that started it, as iOS's unstructured task
 * does) and file reads and writes on [io]. Use from the scope's thread (the main thread in the app), where iOS's is
 * confined to the main actor. [fetch] answers with the raw reply; one that throws counts as offline.
 */
public class WeatherStore(
    private val scope: CoroutineScope,
    private val fetch: suspend (JsonObject) -> HttpResponse,
    private val isSignedIn: () -> Boolean,
    public val gate: ServiceGate,
    private val cache: WeatherCache?,
    private val markFetch: suspend (String) -> ByteArray?,
    private val clock: () -> Instant = Instant::now,
    private val language: () -> String = { WeatherRequest.language() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The last good reply for a request, and when it was fetched. */
    public data class Reply(
        val forecast: WeatherForecast,
        val fetchedAt: Instant,
    )

    public companion object {
        /** Until when (seconds since 1970) the weather function said it can't answer: iOS's key, device state. */
        public const val GATE_KEY: String = "clearlist.weather.unavailableUntil"

        /** A failed or unanswered request isn't repeated for this long. */
        public val FAILURE_BACKOFF: Duration = Duration.ofMinutes(5)

        /** A forecast still shows this long after it was fetched (refreshed after its `expiresIn`). */
        public val SHOW_FOR: Duration = Duration.ofHours(48)

        /**
         * A forecast's typical days (30-day averages) still show this long after it was fetched, matching the server's
         * typical-value cache; later than that nothing shows (iOS `typicalFor`, M9b T7a).
         */
        public val TYPICAL_FOR: Duration = Duration.ofDays(30)

        /** A day's hours are kept this long. */
        public val HOURS_FOR: Duration = Duration.ofHours(3)

        /** A mark is fetched again after this long (the stored one keeps showing). */
        public val MARK_REFRESH: Duration = Duration.ofDays(30)
    }

    private val known = MutableStateFlow<Map<String, Reply>>(emptyMap())
    private val knownMarks = MutableStateFlow<Map<String, ByteArray>>(emptyMap())

    /** Request key ([WeatherRequest.cacheKey]) → the last good reply, as screens read it through [forecast]. */
    public val replies: StateFlow<Map<String, Reply>> = known.asStateFlow()

    /** Mark URL → its PNG bytes, as screens read it through [mark]. */
    public val marks: StateFlow<Map<String, ByteArray>> = knownMarks.asStateFlow()

    private val diskChecked = mutableSetOf<String>()
    private val loads = mutableMapOf<String, Deferred<Unit>>()
    private val backoffUntil = mutableMapOf<String, Instant>()

    /** The account's rate limit covers every request. */
    private var rateLimitedUntil: Instant? = null
    private val hourCache = mutableMapOf<String, Pair<List<WeatherHour>, Instant>>()
    private val hourLoads = mutableMapOf<String, Deferred<List<WeatherHour>?>>()
    private val markSavedAt = mutableMapOf<String, Instant>()
    private val markLoads = mutableMapOf<String, Deferred<Unit>>()
    private val markBackoff = mutableMapOf<String, Instant>()

    /** False while the weather function's last 503 holds (its `retryAfter`, 60 s…6 h). */
    public val isAvailable: Boolean get() = gate.isOpen()

    /**
     * The last reply for [request], without days before today (in the place's zone); null signed out, before any reply, or
     * 30 days after it was fetched. Within 48 hours of the fetch every day shows; after that only its typical days do (a
     * forecast that old is no forecast), and null when none are left (iOS `forecast`, M9b T7a).
     */
    public fun forecast(request: WeatherRequest): WeatherForecast? {
        if (!isSignedIn()) return null
        val reply = known.value[request.cacheKey] ?: return null
        val age = Duration.between(reply.fetchedAt, clock())
        if (age >= TYPICAL_FOR) return null
        val today = EventRange.localDate(clock(), EventPlace.zone(reply.forecast.tz))
        var days = reply.forecast.days.filterNot { it.date < today }
        if (age >= SHOW_FOR) {
            days = days.filter { it.isTypical }
            if (days.isEmpty()) return null
        }
        return reply.forecast.copy(days = days)
    }

    /**
     * When the shown reply was fetched, if it is shown and no longer fresh (older than its `expiresIn`): the strip's "Updated
     * 14:05". Null while fresh, and when nothing is shown.
     */
    public fun updatedAt(request: WeatherRequest): Instant? {
        if (forecast(request) == null) return null
        val key = request.cacheKey
        val reply = known.value[key] ?: return null
        return if (isFresh(key)) null else reply.fetchedAt
    }

    /** The place's local date today, for `WeatherStripContent.days(today = …)` (:565-568). */
    public fun today(request: WeatherRequest): String {
        val zone =
            known.value[request.cacheKey]
                ?.forecast
                ?.tz
                ?.let { EventPlace.zone(it) } ?: request.zone
        return EventRange.localDate(clock(), zone)
    }

    /**
     * Loads [request]'s forecast unless it's fresh (younger than its `expiresIn`): from the cache file first, then the
     * network. Nothing is asked signed out, while the gate is closed, or within a backoff. Loads of one request share
     * one call (:570-583).
     */
    public suspend fun load(request: WeatherRequest) {
        if (!isSignedIn()) return
        val key = request.cacheKey
        val task = loads[key] ?: start(loads, key) { refresh(request) }
        task.await()
    }

    /** One forecast day's hours (`op: "hours"`, kept 3 hours), or null when they can't be had now (:585-598). */
    public suspend fun hours(
        request: WeatherRequest,
        date: String,
    ): List<WeatherHour>? {
        val key = request.hoursKey(date)
        hourCache[key]?.let { (hours, fetched) -> if (Duration.between(fetched, clock()) < HOURS_FOR) return hours }
        if (!isSignedIn()) return null
        val task = hourLoads[key] ?: start(hourLoads, key) { fetchHours(request, date, key) }
        return task.await()
    }

    /** The mark for the attribution in this appearance, once loaded (:600-603). */
    public fun mark(
        attribution: WeatherAttribution,
        dark: Boolean,
    ): ByteArray? = knownMarks.value[if (dark) attribution.logoDark else attribution.logoLight]

    /**
     * Loads the mark: memory, then its cache file, then Apple (only from Apple's branding path, [WeatherMarkFetcher.allows]).
     * A stored mark is fetched again after 30 days and keeps showing meanwhile (:605-617).
     */
    public suspend fun loadMark(
        attribution: WeatherAttribution,
        dark: Boolean,
    ) {
        val url = if (dark) attribution.logoDark else attribution.logoLight
        if (!WeatherMarkFetcher.allows(url)) return
        val task = markLoads[url] ?: start(markLoads, url) { refreshMark(url) }
        task.await()
    }

    // Loading (:619-726)

    /** Starts [block] in [scope] for [key], recorded before it runs so a load that finishes at once still clears itself. */
    private fun <T> start(
        running: MutableMap<String, Deferred<T>>,
        key: String,
        block: suspend () -> T,
    ): Deferred<T> {
        val task = scope.async(start = CoroutineStart.LAZY) { block() }
        running[key] = task
        task.invokeOnCompletion { if (running[key] === task) running.remove(key) }
        task.start()
        return task
    }

    private suspend fun refresh(request: WeatherRequest) {
        val key = request.cacheKey
        if (known.value[key] == null) readFromDisk(key)
        if (isFresh(key) || !isAvailable || isBackingOff(key)) return
        when (val outcome = ask { WeatherReply.days(fetch(request.body(language()))) }) {
            is WeatherOutcome.Forecast -> {
                val fetched = clock()
                known.value = known.value + (key to Reply(outcome.forecast, fetched))
                backoffUntil.remove(key)
                persist(WeatherCache.Entry.of(key, fetched, outcome.forecast))
            }
            else -> handle(outcome, key)
        }
    }

    private suspend fun fetchHours(
        request: WeatherRequest,
        date: String,
        key: String,
    ): List<WeatherHour>? {
        if (!isAvailable || isBackingOff(key)) return hourCache[key]?.first
        val outcome = ask { WeatherReply.hours(fetch(request.hoursBody(date, language()))) }
        if (outcome is WeatherOutcome.Hours) {
            hourCache[key] = outcome.hours to clock()
            backoffUntil.remove(key)
            return outcome.hours
        }
        handle(outcome, key)
        return hourCache[key]?.first
    }

    /** [call]'s outcome; a call that throws (no connection, no session) is offline, as on iOS. */
    private suspend fun ask(call: suspend () -> WeatherOutcome): WeatherOutcome =
        try {
            call()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            WeatherOutcome.Offline
        }

    /** Applies a reply that brought no weather: the gate, the account's backoff or this key's (:661-671). */
    private fun handle(
        outcome: WeatherOutcome,
        key: String,
    ) {
        when (outcome) {
            is WeatherOutcome.Unavailable -> gate.close(outcome.seconds)
            is WeatherOutcome.RetryAfter -> rateLimitedUntil = clock().plusMillis((outcome.seconds * 1000).toLong())
            else -> backoffUntil[key] = clock().plus(FAILURE_BACKOFF)
        }
    }

    private fun isFresh(key: String): Boolean {
        val reply = known.value[key] ?: return false
        return Duration.between(reply.fetchedAt, clock()) < Duration.ofSeconds(reply.forecast.expiresIn.toLong())
    }

    private fun isBackingOff(key: String): Boolean {
        val now = clock()
        rateLimitedUntil?.let { if (now.isBefore(it)) return true }
        backoffUntil[key]?.let { if (now.isBefore(it)) return true }
        return false
    }

    private suspend fun readFromDisk(key: String) {
        val cache = cache ?: return
        if (!diskChecked.add(key)) return
        val entry = withContext(io) { cache.read(key) } ?: return
        if (known.value[key] == null) known.value = known.value + (key to Reply(entry.forecast, entry.fetchedInstant))
    }

    private suspend fun persist(entry: WeatherCache.Entry) {
        val cache = cache ?: return
        withContext(io) { cache.write(entry) }
    }

    private suspend fun refreshMark(url: String) {
        if (knownMarks.value[url] == null && cache != null) {
            withContext(io) { cache.readMark(url) }?.let { (bytes, saved) ->
                knownMarks.value = knownMarks.value + (url to bytes)
                markSavedAt[url] = saved
            }
        }
        val saved = markSavedAt[url]
        if (knownMarks.value[url] != null && saved != null && Duration.between(saved, clock()) < MARK_REFRESH) return
        markBackoff[url]?.let { if (clock().isBefore(it)) return }
        val bytes =
            try {
                markFetch(url)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
        if (bytes == null || bytes.size > WeatherMarkFetcher.MAX_BYTES || !WeatherMarkFetcher.isPng(bytes)) {
            markBackoff[url] = clock().plus(FAILURE_BACKOFF)
            return
        }
        knownMarks.value = knownMarks.value + (url to bytes)
        markSavedAt[url] = clock()
        markBackoff.remove(url)
        cache?.let { withContext(io) { it.writeMark(bytes, url) } }
    }
}
