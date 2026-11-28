package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TravelBatcher
import com.mwbm.clearlist.core.featureslogic.TravelBudget
import com.mwbm.clearlist.core.featureslogic.TravelKey
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelQueue
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.network.EtaOutcome
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.PlacesReply
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** What a gap row knows about its travel time: [seconds] (null when unknown or there is no route) and whether to grey it. */
public data class TravelValue(
    val seconds: Long?,
    /** Older than a day, the last fetch failed, or the service is paused: shown greyed. */
    val isStale: Boolean,
)

/**
 * Travel times between plans (holiday plan M6; iOS `TravelETAStore`, ServicesTravelETA.swift:106-298), through the `places`
 * function's `eta` op (API_CONTRACT §3.15). The one place views ask: it answers from the [cache] (kept on disk, 24 hours fresh,
 * shown greyed after that and kept 7 days), debounces what is missing 1 s per gap ([TravelQueue]), sends one `eta` call per batch
 * of up to 10 destinations ([TravelBatcher]), and never fetches ahead: only a row that is on screen asks ([want]) and a row that
 * leaves before its wait is over takes its request back ([unwant]).
 *
 * Limits: 15 calls a minute ([TravelBudget]), 100 an hour and 500 a day ([TravelQuota], kept across process death), all counted
 * when sent. The queue, budget and back-offs run on [monotonicMs]; wall time ([clock]) only stamps cache entries and the quota.
 * - 429: every eta call waits for the reply's `retryAfter` (60 s…24 h); the last values stay, greyed, and no key is marked failed.
 * - 503: [gate] closes for its `retryAfter` and calls wait; `maps_unconfigured` also hides the times for that long.
 * - 422: that key isn't asked again this session. Any other failure: not again for 60 s.
 * A batch's `departAt` is its first request's departure when that is after now and within 365 days, else left out (walks have none).
 *
 * Runs in [scope] (the app's); use from its thread. [fetch] answers with the raw reply; one that throws counts as offline.
 */
public class TravelEtaStore(
    private val scope: CoroutineScope,
    private val fetch: suspend (JsonObject) -> HttpResponse,
    private val isSignedIn: () -> Boolean,
    private val gate: ServiceGate?,
    private val cache: TravelCache,
    private val quota: TravelQuota,
    private val clock: () -> Instant = Instant::now,
    private val monotonicMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val budget: TravelBudget = TravelBudget(),
) {
    private val changes = MutableStateFlow(0)

    /** Bumped whenever an answer changes, so views that read [value] redraw. */
    public val revision: StateFlow<Int> = changes.asStateFlow()

    private val queue = TravelQueue()
    private var pump: Job? = null
    private var pausedUntilMs = 0L
    private var hiddenUntilMs = 0L
    private val failedAtMs = HashMap<String, Long>()
    private val invalidKeys = HashSet<String>()
    private val started = monotonicMs()

    /** How many `eta` calls have been sent (tests). */
    public var calls: Int = 0
        private set

    /** The store's clock ("now"): the device's, or a fixed moment in tests. */
    public val now: Instant get() = clock()

    private val nowMs: Long get() = monotonicMs() - started

    /** The store's monotonic clock in milliseconds since it was made: what [fetchMatrix]'s `deadlineMs` is measured on. */
    public val elapsedMs: Long get() = nowMs
    private val nowSeconds: Long get() = clock().epochSecond

    /** The answer to show for a request, from the cache only; null while an unconfigured service hides the times. */
    public fun value(request: TravelRequest): TravelValue? {
        if (nowMs < hiddenUntilMs) return null
        val own = cache.entry(request.key)
        // No answer for this hour yet: the same journey at another hour stands in, greyed.
        val entry = own ?: cache.latest(TravelKey.withoutHour(request.key))?.let { return TravelValue(it.seconds, true) } ?: return null
        val seconds = entry.seconds ?: return null
        val stale = failedAtMs.containsKey(request.key) || !cache.isFresh(entry, nowSeconds) || nowMs < pausedUntilMs
        return TravelValue(seconds, stale)
    }

    /**
     * Asks for a request: nothing when signed out, while the gate is closed, when the cache is fresh or the key failed lately;
     * else it waits a second (a change of place or time in the meantime replaces it) and is fetched with the others.
     */
    public fun want(
        slot: String,
        request: TravelRequest,
    ) {
        if (!isSignedIn() || gate?.isOpen() == false || request.key in invalidKeys) return
        val entry = cache.entry(request.key)
        if (entry != null && cache.isFresh(entry, nowSeconds)) return
        failedAtMs[request.key]?.let { if (nowMs - it < RETRY_AFTER_FAILURE_MS) return }
        queue.add(slot, request, nowMs)
        startPump()
    }

    /** The row for [slot] left the screen (or its page stopped being current): its request goes unless it has changed since. */
    public fun unwant(
        slot: String,
        request: TravelRequest,
    ) {
        queue.remove(slot, request)
    }

    /** Waits until everything queued has been fetched (tests). */
    public suspend fun settle() {
        pump?.join()
    }

    /** Forgets every stored answer and count (the account was deleted): the files go, and the rows ask again. */
    public suspend fun clear() {
        withContext(io) {
            cache.clear()
            quota.clear()
        }
        failedAtMs.clear()
        invalidKeys.clear()
        changes.value++
    }

    private fun startPump() {
        if (pump != null) return
        // Recorded before it runs, so a pump that finishes at once (an eager dispatcher) still clears itself.
        val job = scope.launch(start = CoroutineStart.LAZY) { run() }
        pump = job
        job.invokeOnCompletion { if (pump === job) pump = null }
        job.start()
    }

    private suspend fun run() {
        while (true) {
            val next = queue.nextReadyAt ?: return
            val wait = next - nowMs
            if (wait > 0) sleep(wait)
            val ready = queue.take(nowMs)
            if (ready.isEmpty()) continue
            process(ready)
        }
    }

    private suspend fun process(ready: List<Pair<String, TravelRequest>>) {
        val slots = HashMap<String, String>()
        for ((slot, request) in ready) slots.putIfAbsent(request.key, slot)
        for (batch in TravelBatcher.batches(ready.map { it.second })) {
            val live =
                batch.filter { request ->
                    val entry = cache.entry(request.key)
                    entry == null || !cache.isFresh(entry, nowSeconds)
                }
            if (live.isEmpty()) continue
            if (nowMs < pausedUntilMs) {
                defer(live, slots, pausedUntilMs)
                continue
            }
            if (gate?.isOpen() == false) continue
            val quotaWait = quota.waitMs(nowSeconds)
            if (quotaWait > 0) {
                defer(live, slots, nowMs + quotaWait)
                continue
            }
            if (!budget.spend(nowMs)) {
                defer(live, slots, nowMs + maxOf(budget.wait(nowMs), 1))
                continue
            }
            quota.record(nowSeconds)
            withContext(io) { quota.save() }
            calls++
            send(live, slots)
            changes.value++
        }
    }

    /**
     * Sends [live] (one origin, up to 10 destinations) and applies the reply: the one place a call's request is built and its outcome
     * handled, for the gap rows' queue and for [fetchMatrix] alike. A 429 puts the batch back on the queue under its slot when there
     * are [slots] (the gap rows); a matrix run has none, and stops instead.
     */
    private suspend fun send(
        live: List<TravelRequest>,
        slots: Map<String, String>?,
    ): EtaOutcome {
        val first = live.first()
        val body =
            PlacesReply.etaBody(
                first.from.lat to first.from.lng,
                live.map { it.to.lat to it.to.lng },
                first.mode.raw,
                departAt(first),
            )
        val outcome =
            try {
                PlacesReply.etas(fetch(body), live.size)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                EtaOutcome.Offline
            }
        when (outcome) {
            is EtaOutcome.Etas -> {
                live.forEachIndexed { index, request ->
                    val eta = outcome.etas[index]
                    cache.put(request.key, eta?.seconds, eta?.meters, nowSeconds)
                    failedAtMs.remove(request.key)
                }
                withContext(io) { cache.save() }
            }
            is EtaOutcome.RetryAfter -> {
                pausedUntilMs = nowMs + (outcome.seconds * MILLIS).toLong()
                if (slots != null) defer(live, slots, pausedUntilMs)
            }
            is EtaOutcome.Unavailable -> {
                val millis = (outcome.seconds * MILLIS).toLong()
                gate?.close(outcome.seconds)
                pausedUntilMs = nowMs + millis
                if (outcome.unconfigured) hiddenUntilMs = nowMs + millis
            }
            EtaOutcome.Invalid -> live.forEach { invalidKeys += it.key }
            EtaOutcome.Failed, EtaOutcome.Offline -> live.forEach { failedAtMs[it.key] = nowMs }
        }
        return outcome
    }

    /**
     * Sends [batches] (each: one origin to up to 10 destinations, one mode, the first request's departure) in order, now (no debounce),
     * under the same gate, pauses, quota and budget as the gap rows' calls, and stops at [deadlineMs] (on [elapsedMs]'s clock). Every
     * answer is cached (so the gap rows read it); the result holds what was fetched by request key, null for "no route". Before each
     * batch, in this order (design M9a section 4.3): the run was cancelled or the user is signed out, the gate is closed or a 429 pause
     * or the hiding of an unconfigured service is in force, no time is left, the client quota's wait is longer than the time left, the
     * per-minute budget's wait is longer than the time left (shorter waits of both are slept); then the call is spent and recorded (and
     * the quota saved) before it is sent. 429 and 503 stop the run, a 422 skips that batch only, a failure or no answer stops the run.
     */
    public suspend fun fetchMatrix(
        batches: List<List<TravelRequest>>,
        deadlineMs: Long,
    ): Map<String, Long?> {
        val fetched = LinkedHashMap<String, Long?>()
        for (batch in batches) {
            if (batch.isEmpty()) continue
            if (!mayCall(deadlineMs)) break
            val outcome = send(batch, null)
            changes.value++
            when (outcome) {
                is EtaOutcome.Etas -> batch.forEachIndexed { index, request -> fetched[request.key] = outcome.etas[index]?.seconds }
                EtaOutcome.Invalid -> continue
                else -> break
            }
        }
        return fetched
    }

    /** The checks before a matrix call (see [fetchMatrix]); records the call against the quota and the budget when it says yes. */
    private suspend fun mayCall(deadlineMs: Long): Boolean {
        if (!currentCoroutineContext().isActive || !isSignedIn()) return false
        if (gate?.isOpen() == false || nowMs < pausedUntilMs || nowMs < hiddenUntilMs) return false
        val remaining = deadlineMs - nowMs
        if (remaining <= 0) return false
        val quotaWait = quota.waitMs(nowSeconds)
        if (quotaWait > remaining) return false
        val budgetWait = budget.wait(nowMs)
        if (budgetWait > remaining) return false
        // Both limits are waited for, so a call never goes over the hour's or the day's count (iOS DayOptimiseRunner.mayCall).
        val wait = maxOf(quotaWait, budgetWait)
        if (wait > 0) sleep(wait)
        if (!currentCoroutineContext().isActive || quota.waitMs(nowSeconds) > 0 || !budget.spend(nowMs)) return false
        quota.record(nowSeconds)
        withContext(io) { quota.save() }
        calls++
        return true
    }

    private fun defer(
        live: List<TravelRequest>,
        slots: Map<String, String>,
        until: Long,
    ) {
        for (request in live) queue.defer(slots[request.key] ?: request.key, request, until)
    }

    /** The first request's departure as whole-second UTC `Z`, only for a mode that depends on it and within now < t <= now + 365 days. */
    private fun departAt(request: TravelRequest): String? {
        val departure = request.departure ?: return null
        if (request.mode == TravelMode.WALK) return null
        val now = nowSeconds
        return if (departure > now && departure <= now + MAX_DEPART_SECONDS) Instant.ofEpochSecond(departure).toString() else null
    }

    public companion object {
        /** A failed key isn't asked for again for this long. */
        public const val RETRY_AFTER_FAILURE_MS: Long = 60_000

        private const val MAX_DEPART_SECONDS = 365L * 86_400
        private const val MILLIS = 1_000.0
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
