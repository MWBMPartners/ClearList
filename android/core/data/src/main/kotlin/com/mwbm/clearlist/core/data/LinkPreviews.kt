package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant

/**
 * Every link preview this device knows, loaded on demand: from memory, then the cache files ([LinkPreviewCache]), then
 * `link-preview` through [fetch] (iOS `LinkPreviews`, ServicesLinkPreviewService.swift:194-383). Rows only [prime]
 * (disk); Item Details and the add bar [load].
 *
 * Loads run in [scope] (the application's, so a load outlives the screen that started it, as iOS's unstructured task
 * does) and file reads and writes on [io]. Use from the scope's thread (the main thread in the app), where iOS's is
 * confined to the main actor.
 *
 * [fetch] answers with an outcome; one that throws counts as [LinkPreviewOutcome.Offline], as iOS's `shared` maps every
 * error of `SupabaseManager.linkPreview` to `.offline`.
 *
 * Check Price Now ([check], M9e §4) asks for a link's page again on a tap, and keeps the last answer per link in memory
 * ([lastChecks]), never on disk.
 */
public class LinkPreviews(
    private val scope: CoroutineScope,
    private val isSignedIn: () -> Boolean,
    private val fetch: suspend (String) -> LinkPreviewOutcome,
    private val cache: LinkPreviewCache?,
    private val clock: () -> Instant = Instant::now,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val known = MutableStateFlow<Map<String, LinkPreview>>(emptyMap())

    /** Link → its preview, as screens read it. */
    public val previews: StateFlow<Map<String, LinkPreview>> = known.asStateFlow()

    private val fetchedAt = mutableMapOf<String, Instant>()

    /** Links whose cache file has been looked for (only this class writes them). */
    private val diskChecked = mutableSetOf<String>()
    private val inFlight = mutableMapOf<String, Deferred<LinkPreview?>>()
    private val backoffUntil = mutableMapOf<String, Instant>()

    /** The account's rate limit covers every link. */
    private var rateLimitedUntil: Instant? = null

    private val checks = MutableStateFlow<Map<String, LinkPriceCheckRecord>>(emptyMap())

    /**
     * Link → the last Check Price Now answer for it, until the process ends (M9e §4.2, P8): a reopened Item Details shows
     * it and its cooldown, and two items with the same link share it, each comparing it with its own baseline.
     */
    public val lastChecks: StateFlow<Map<String, LinkPriceCheckRecord>> = checks.asStateFlow()

    private val running = MutableStateFlow<Set<String>>(emptySet())

    /** The links with a price check running (the button's "Checking price…", §5.2), so a reopened sheet shows it too. */
    public val checking: StateFlow<Set<String>> = running.asStateFlow()

    /** Whether a check (or any load) can ask the network: signed in (iOS `canFetch`). */
    public val canFetch: Boolean get() = isSignedIn()

    public companion object {
        /** How long a link isn't asked for again after an answer without a preview (ServicesLinkPreviewService.swift:217-221). */
        public val UNAVAILABLE_BACKOFF: Duration = Duration.ofHours(1)
        public val OFFLINE_BACKOFF: Duration = Duration.ofMinutes(5)

        /** A rate limit holds every link for at least this long. */
        public val MINIMUM_RETRY_AFTER: Duration = Duration.ofSeconds(60)

        /** The longest rate-limit wait kept (about 31 years), so a server's huge `retryAfter` can't overflow an [Instant]. */
        private const val LONGEST_RETRY_AFTER_SECONDS = 1e9
    }

    /** When [link]'s preview was fetched (read from its cache file, or from the network), if this device has one (§4.1). */
    public fun fetchedAt(link: String): Instant? = fetchedAt[link]

    /** The link's last price check, null before the first one (or once the process ended; §4.2). */
    public fun lastCheck(link: String): LinkPriceCheckRecord? = checks.value[link]

    /** A check of the link is running. */
    public fun isChecking(link: String): Boolean = link in running.value

    /** Reads the cache files of links not yet in memory. Never the network (ServicesLinkPreviewService.swift:248-251). */
    public suspend fun prime(links: Set<String>) {
        readFromDisk(links)
    }

    /**
     * The link's preview. A fresh one in memory or on disk is answered with no network. Loads of one link share one
     * request. Signed out, or within a backoff, the answer is null (or a stale entry) with no network. A stale entry is
     * answered at once and refreshed in the background (ServicesLinkPreviewService.swift:253-263).
     */
    public fun load(link: String): Deferred<LinkPreview?> {
        known.value[link]?.let { if (isFresh(link)) return CompletableDeferred(it) }
        val task = inFlight[link] ?: start(link)
        known.value[link]?.let { return CompletableDeferred(it) }
        return task
    }

    /**
     * The preview if it arrives within [limit], else null. A quick failure answers null at once. The load keeps running
     * after the limit (waiting on a [Deferred] never cancels it), so a late preview is still stored, and [load] hands
     * it over (ServicesLinkPreviewService.swift:265-286).
     */
    public suspend fun within(
        link: String,
        limit: kotlin.time.Duration,
    ): LinkPreview? {
        val load = load(link)
        // A known preview (a stale one is refreshing) needs no wait.
        known.value[link]?.let { return it }
        return withTimeoutOrNull(limit) { load.await() }
    }

    /**
     * Check Price Now: the link's page asked for again, on a tap (M9e §4.1; iOS `LinkPreviews.check`). In order:
     * 1. signed out: [LinkPriceFetch.SignedOut], no request;
     * 2. the account's 429 backoff still running: [LinkPriceFetch.RateLimited], no request;
     * 3. a check of this link got a page answer less than [LinkPriceCheckRecord.COOLDOWN] ago:
     *    [LinkPriceFetch.CoolingDown], no request (the last result stands);
     * 4. each load of the link in flight is waited for, and its answer taken when it stored a network answer after the
     *    tap; otherwise step 2 again;
     * 5. otherwise one request now, registered as the link's load so passive loads join it, bypassing the 7-day freshness
     *    and the link's own unavailable and offline backoffs (a person asked). Its answer is handled as every load's is:
     *    a preview is stored and cached (so the card and rows update), a 429 sets the account's backoff, a failure the
     *    link's.
     *
     * Every answer but [LinkPriceFetch.CoolingDown] and [LinkPriceFetch.SignedOut] becomes the link's [lastCheck]. The
     * request runs in [scope], so a caller that leaves (the sheet closing) doesn't lose its answer. Nothing here writes an
     * item.
     */
    public suspend fun check(link: String): LinkPriceFetch {
        if (!isSignedIn()) return LinkPriceFetch.SignedOut
        val tapped = clock()
        rateLimited(tapped)?.let { return record(it, tapped, link) }
        checks.value[link]
            ?.takeIf { it.isCoolingDown(tapped) }
            ?.cooldownEnds
            ?.let { return LinkPriceFetch.CoolingDown(it) }
        running.value += link
        // The request's completion ends "checking" once it's handed over, even if this caller is cancelled first.
        var handedOver = false
        try {
            // Each load in flight once (a finished one can still be registered for a moment).
            var waited: Deferred<LinkPreview?>? = null
            while (true) {
                val load = inFlight[link]?.takeIf { it !== waited } ?: break
                waited = load
                val preview = load.await()
                val fetched = fetchedAt[link]
                if (preview != null && fetched != null && !fetched.isBefore(tapped)) {
                    return record(LinkPriceFetch.Preview(preview, fetched), fetched, link)
                }
            }
            val now = clock()
            rateLimited(now)?.let { return record(it, now, link) }
            if (!isSignedIn()) return LinkPriceFetch.SignedOut
            handedOver = true
            return checkNow(link)
        } finally {
            if (!handedOver) running.value -= link
        }
    }

    /**
     * Step 5: one request for [link] now, registered in [inFlight] so loads join it, its answer recorded as the link's last
     * check. It runs in [scope]: the caller waiting on it can leave without losing the answer.
     */
    private suspend fun checkNow(link: String): LinkPriceFetch {
        val answer = CompletableDeferred<LinkPriceFetch>()
        val task =
            scope.async(start = CoroutineStart.LAZY) {
                val fetch = handle(link, request(link))
                // At the answer: a preview's fetch time, as `handle` stamped it.
                answer.complete(record(fetch, (fetch as? LinkPriceFetch.Preview)?.fetchedAt ?: clock(), link))
                known.value[link]
            }
        // Recorded before it runs, as [start] does, so a request that finishes at once still clears its own entry.
        inFlight[link] = task
        task.invokeOnCompletion { cause ->
            if (inFlight[link] === task) inFlight.remove(link)
            running.value -= link
            if (cause != null) answer.completeExceptionally(cause)
        }
        task.start()
        return answer.await()
    }

    /** The account's rate limit, when it still holds at [now]. */
    private fun rateLimited(now: Instant): LinkPriceFetch.RateLimited? =
        rateLimitedUntil?.takeIf { now.isBefore(it) }?.let { LinkPriceFetch.RateLimited(it) }

    /** Keeps [fetch], answered at [at], as [link]'s last check and answers it (§4.2). */
    private fun record(
        fetch: LinkPriceFetch,
        at: Instant,
        link: String,
    ): LinkPriceFetch {
        val startsCooldown = fetch is LinkPriceFetch.Preview || fetch == LinkPriceFetch.Unavailable
        checks.value = checks.value + (link to LinkPriceCheckRecord(at, fetch, startsCooldown))
        return fetch
    }

    // Loading (ServicesLinkPreviewService.swift:313-382)

    private fun start(link: String): Deferred<LinkPreview?> {
        // Recorded before it runs, so a load that finishes at once still clears its own entry.
        val task = scope.async(start = CoroutineStart.LAZY) { resolve(link) }
        inFlight[link] = task
        task.invokeOnCompletion { if (inFlight[link] === task) inFlight.remove(link) }
        task.start()
        return task
    }

    private suspend fun resolve(link: String): LinkPreview? {
        if (known.value[link] == null) readFromDisk(setOf(link))
        known.value[link]?.let { if (isFresh(link)) return it }
        if (!isSignedIn() || isBackingOff(link)) return known.value[link]
        val answer = handle(link, request(link))
        return if (answer is LinkPriceFetch.Preview) answer.preview else known.value[link]
    }

    /** One request for [link]'s preview; a fetch that throws is offline. */
    private suspend fun request(link: String): LinkPreviewOutcome =
        try {
            fetch(link)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            LinkPreviewOutcome.Offline
        }

    /**
     * A request's answer, handled for loads and checks alike: a preview stored and cached; a 429 holds every link for at
     * least [MINIMUM_RETRY_AFTER]; a failure backs the link off for passive loads.
     */
    private suspend fun handle(
        link: String,
        outcome: LinkPreviewOutcome,
    ): LinkPriceFetch =
        when (outcome) {
            is LinkPreviewOutcome.Preview -> {
                val fetched = clock()
                store(outcome.preview, link, fetched)
                persist(LinkPreviewCache.Entry.of(link, fetched, outcome.preview))
                LinkPriceFetch.Preview(outcome.preview, fetched)
            }
            is LinkPreviewOutcome.RetryAfter -> {
                val seconds =
                    if (outcome.seconds.isNaN()) {
                        MINIMUM_RETRY_AFTER.seconds.toDouble()
                    } else {
                        outcome.seconds.coerceIn(MINIMUM_RETRY_AFTER.seconds.toDouble(), LONGEST_RETRY_AFTER_SECONDS)
                    }
                val until = clock().plusMillis((seconds * 1000).toLong())
                rateLimitedUntil = until
                LinkPriceFetch.RateLimited(until)
            }
            LinkPreviewOutcome.Unavailable -> {
                backoffUntil[link] = clock().plus(UNAVAILABLE_BACKOFF)
                LinkPriceFetch.Unavailable
            }
            LinkPreviewOutcome.Offline -> {
                backoffUntil[link] = clock().plus(OFFLINE_BACKOFF)
                LinkPriceFetch.Offline
            }
        }

    private fun isFresh(link: String): Boolean {
        val fetched = fetchedAt[link] ?: return false
        return Duration.between(fetched, clock()) < LinkPreviewCache.FRESH_FOR
    }

    private fun isBackingOff(link: String): Boolean {
        val now = clock()
        rateLimitedUntil?.let { if (now.isBefore(it)) return true }
        backoffUntil[link]?.let { if (now.isBefore(it)) return true }
        return false
    }

    private fun store(
        preview: LinkPreview,
        link: String,
        fetched: Instant,
    ) {
        if (known.value[link] != preview) known.value = known.value + (link to preview)
        fetchedAt[link] = fetched
        diskChecked += link
        backoffUntil.remove(link)
    }

    private suspend fun readFromDisk(links: Set<String>) {
        val cache = cache ?: return
        val wanted = links.filter { known.value[it] == null && it !in diskChecked }
        if (wanted.isEmpty()) return
        diskChecked += wanted
        val entries = withContext(io) { wanted.mapNotNull(cache::read) }
        for (entry in entries) if (known.value[entry.link] == null) store(entry.preview, entry.link, entry.fetchedInstant)
    }

    private suspend fun persist(entry: LinkPreviewCache.Entry) {
        val cache = cache ?: return
        withContext(io) { cache.write(entry) }
    }
}

/** How a Check Price Now ended (M9e §4.1; iOS `LinkPriceFetch`). */
public sealed interface LinkPriceFetch {
    /** The page answered with a preview, fetched at [fetchedAt]; its price may be null (the page had none). */
    public data class Preview(
        val preview: LinkPreview,
        val fetchedAt: Instant,
    ) : LinkPriceFetch

    /** The account's rate limit (a 429 now, or one still running): try again at [until]. */
    public data class RateLimited(
        val until: Instant,
    ) : LinkPriceFetch

    /** This link was checked less than [LinkPriceCheckRecord.COOLDOWN] ago: no request, the last result stands until [until]. */
    public data class CoolingDown(
        val until: Instant,
    ) : LinkPriceFetch

    /** The server answered without a preview (any 4xx or 5xx but 429, an unreadable 200). */
    public data object Unavailable : LinkPriceFetch

    /** No answer (no connection, the client's timeout). */
    public data object Offline : LinkPriceFetch

    /** Signed out: nothing is asked for. */
    public data object SignedOut : LinkPriceFetch
}

/** A link's last check, in memory (M9e §4.2; iOS `LinkPriceCheckRecord`). */
public data class LinkPriceCheckRecord(
    /** When the answer came. */
    val at: Instant,
    /** Never [LinkPriceFetch.CoolingDown] or [LinkPriceFetch.SignedOut]. */
    val fetch: LinkPriceFetch,
    /** True for a page answer ([LinkPriceFetch.Preview], [LinkPriceFetch.Unavailable]); false for offline and rate limited. */
    val startsCooldown: Boolean,
) {
    /** When the cooldown this answer started ends ([at] + [COOLDOWN]); null when it started none. */
    val cooldownEnds: Instant? get() = if (startsCooldown) at.plus(COOLDOWN) else null

    /** Still cooling down at [now]. */
    public fun isCoolingDown(now: Instant): Boolean = cooldownEnds?.let { now.isBefore(it) } ?: false

    public companion object {
        /** A link whose page answered (a preview, or unavailable) isn't checked again for this long (§4.1, P4). */
        public val COOLDOWN: Duration = Duration.ofSeconds(60)
    }
}
