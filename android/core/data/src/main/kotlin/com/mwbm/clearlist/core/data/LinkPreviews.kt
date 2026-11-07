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

    public companion object {
        /** How long a link isn't asked for again after an answer without a preview (ServicesLinkPreviewService.swift:217-221). */
        public val UNAVAILABLE_BACKOFF: Duration = Duration.ofHours(1)
        public val OFFLINE_BACKOFF: Duration = Duration.ofMinutes(5)

        /** A rate limit holds every link for at least this long. */
        public val MINIMUM_RETRY_AFTER: Duration = Duration.ofSeconds(60)

        /** The longest rate-limit wait kept (about 31 years), so a server's huge `retryAfter` can't overflow an [Instant]. */
        private const val LONGEST_RETRY_AFTER_SECONDS = 1e9
    }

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
        val outcome =
            try {
                fetch(link)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                LinkPreviewOutcome.Offline
            }
        when (outcome) {
            is LinkPreviewOutcome.Preview -> {
                val fetched = clock()
                store(outcome.preview, link, fetched)
                persist(LinkPreviewCache.Entry.of(link, fetched, outcome.preview))
                return outcome.preview
            }
            is LinkPreviewOutcome.RetryAfter -> {
                val seconds =
                    if (outcome.seconds.isNaN()) {
                        MINIMUM_RETRY_AFTER.seconds.toDouble()
                    } else {
                        outcome.seconds.coerceIn(MINIMUM_RETRY_AFTER.seconds.toDouble(), LONGEST_RETRY_AFTER_SECONDS)
                    }
                rateLimitedUntil = clock().plusMillis((seconds * 1000).toLong())
            }
            LinkPreviewOutcome.Unavailable -> backoffUntil[link] = clock().plus(UNAVAILABLE_BACKOFF)
            LinkPreviewOutcome.Offline -> backoffUntil[link] = clock().plus(OFFLINE_BACKOFF)
        }
        return known.value[link]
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
