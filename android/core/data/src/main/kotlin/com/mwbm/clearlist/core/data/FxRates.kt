package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.jsonObjectOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

// The ECB's daily reference rates for converted figures (holiday plan M8, docs/plans/designs/M8-balances.md §4.4; API_CONTRACT
// §3.17; iOS ServicesFxRates.swift). `POST /functions/v1/fx` with `{}` answers the rates as decimal strings and how long they stay
// fresh (`expiresIn`); the reply is cached on disk until then (`cacheDir/fx-rates.json`: public data, so not account-scoped and
// kept on sign-out). Failures back off: 503 its `retryAfter` (60 s-6 h), 429 its `retryAfter` (60 s-1 day), anything else 5
// minutes, as the weather's. Asked only when a Balances or Settle Up screen shows a currency other than home: never prefetched
// (plan §9).

/** The disk cache: `{"v":1,"date","rates":{code: "decimal"},"fetchedAt":<epoch s>,"expiresAt":<epoch s>,"stale"}` (iOS `FxCacheEntry`). */
public data class FxCacheEntry(
    val date: String,
    /** The reply's own strings, as sent. */
    val rates: Map<String, String>,
    val fetchedAt: Long,
    val expiresAt: Long,
    /** The server served its last good rates (the upstream was down): they still show their own date. */
    val stale: Boolean,
) {
    val table: FxTable? get() = FxTable.parse(date, rates)

    public fun json(): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("date", date)
            put("rates", JsonObject(rates.mapValues { JsonPrimitive(it.value) }))
            put("fetchedAt", fetchedAt)
            put("expiresAt", expiresAt)
            put("stale", stale)
        }

    public companion object {
        /** A cache file's entry, or null when it isn't one (another version, no usable table). */
        public fun from(json: JsonObject): FxCacheEntry? {
            if (BillWire.int64(json["v"]) != 1L) return null
            val date = BillWire.string(json["date"]) ?: return null
            val rates =
                (json["rates"] as? JsonObject)?.mapNotNull { (code, value) -> BillWire.string(value)?.let { code to it } }?.toMap()
                    ?: return null
            val fetchedAt = BillWire.int64(json["fetchedAt"]) ?: return null
            val expiresAt = BillWire.int64(json["expiresAt"]) ?: return null
            val stale = (json["stale"] as? JsonPrimitive)?.booleanOrNull ?: false
            return FxCacheEntry(date, rates, fetchedAt, expiresAt, stale).takeIf { it.table != null }
        }
    }
}

/** How one `fx` request ended (iOS `FxOutcome`). */
public sealed interface FxOutcome {
    /** Rates, to keep until `expiresAt`. */
    public data class Rates(
        val entry: FxCacheEntry,
    ) : FxOutcome

    /** 503 `fx_unavailable` (no cached rates and the upstream down): don't ask for this long (seconds). */
    public data class Unavailable(
        val seconds: Long,
    ) : FxOutcome

    /** 429 `rate_limited`: the account's limit; wait this long (seconds). */
    public data class RetryAfter(
        val seconds: Long,
    ) : FxOutcome

    /** Anything else (a bad reply, 4xx, 5xx, no answer): ask again in [FxReplies.FAILURE_BACKOFF] seconds. */
    public data object Failed : FxOutcome
}

/** The `fx` function's replies read (status and body; iOS `FxReplies`). */
public object FxReplies {
    /** A 503's `retryAfter`, honoured within 60 s...6 h (6 h when it's missing), as the weather's. */
    public val UNAVAILABLE_RANGE: LongRange = 60L..21_600L
    public const val UNAVAILABLE_DEFAULT: Long = 21_600

    /** A 429's `retryAfter`: at least a minute, at most a day. */
    public val RATE_LIMIT_RANGE: LongRange = 60L..86_400L

    /** Any other failure (seconds). */
    public const val FAILURE_BACKOFF: Long = 300

    /** How long rates are kept: fresh ones 300 s...1 day, stale ones 60...900 s (the server's clamps). */
    public val FRESH_RANGE: LongRange = 300L..86_400L
    public val STALE_RANGE: LongRange = 60L..900L

    public fun outcome(
        status: Int,
        body: String,
        now: Instant,
    ): FxOutcome {
        val json = jsonObjectOf(body)

        fun seconds(
            range: LongRange,
            fallback: Long,
        ): Long {
            val value = (json?.get("retryAfter") as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: fallback.toDouble()
            val finite = if (value.isFinite()) value else fallback.toDouble()
            return finite.coerceIn(range.first.toDouble(), range.last.toDouble()).toLong()
        }
        return when (status) {
            200 -> {
                val date = BillWire.string(json?.get("date")) ?: return FxOutcome.Failed
                val rates =
                    (json?.get("rates") as? JsonObject)?.mapNotNull { (code, value) -> BillWire.string(value)?.let { code to it } }?.toMap()
                        ?: return FxOutcome.Failed
                val stale = (json["stale"] as? JsonPrimitive)?.booleanOrNull ?: false
                val range = if (stale) STALE_RANGE else FRESH_RANGE
                val expiresIn = (BillWire.int64(json["expiresIn"]) ?: range.first).coerceIn(range.first, range.last)
                val time = now.epochSecond
                val fetchedAt = SupabaseTimestamp.parse(BillWire.string(json["fetchedAt"]))?.epochSecond ?: time
                val entry = FxCacheEntry(date, rates, fetchedAt, time + expiresIn, stale)
                if (entry.table == null) FxOutcome.Failed else FxOutcome.Rates(entry)
            }
            503 -> FxOutcome.Unavailable(seconds(UNAVAILABLE_RANGE, UNAVAILABLE_DEFAULT))
            429 -> FxOutcome.RetryAfter(seconds(RATE_LIMIT_RANGE, RATE_LIMIT_RANGE.first))
            else -> FxOutcome.Failed
        }
    }
}

/**
 * The exchange rates the Balances and Settle Up screens convert with (iOS `FxRates`): from this session's reply, else the disk
 * cache (also while signed out). One request at a time, callers share it; an account switch keeps the public rates and forgets
 * only the back-off, which was that account's limit.
 */
public class FxRates(
    private val auth: AuthClient,
    private val rpc: SupabaseRpc,
    private val cacheFile: File,
    private val scope: CoroutineScope,
    private val now: () -> Instant = Instant::now,
) {
    private val tableState = MutableStateFlow<FxTable?>(null)
    private val staleState = MutableStateFlow(false)

    /** The latest rates: from this session's reply, else the disk cache (also while signed out). */
    public val table: StateFlow<FxTable?> = tableState.asStateFlow()

    /** They're the server's last good rates, served while the upstream is down (they keep their own date). */
    public val isStale: StateFlow<Boolean> = staleState.asStateFlow()

    /** When the rates held go out of date (epoch seconds). */
    public var expiresAt: Long? = null
        private set

    /** No request before this (a back-off). */
    public var notBefore: Instant? = null
        private set
    private var task: Deferred<Unit>? = null

    init {
        readJson(cacheFile)?.let(FxCacheEntry::from)?.let(::hold)
    }

    /** Whether a request is due: signed in, the rates missing or out of date, not inside a back-off. */
    public val needsRefresh: Boolean
        get() {
            if (!auth.isAuthenticated || auth.hasPendingAccountDeletion) return false
            val time = now()
            notBefore?.let { if (time < it) return false }
            val expiry = expiresAt
            if (tableState.value == null || expiry == null) return true
            return time.epochSecond >= expiry
        }

    /** Asks for the rates when [needsRefresh]; one request at a time (callers share it). */
    public suspend fun refreshIfNeeded() {
        task?.let { return it.await() }
        if (!needsRefresh) return
        val lease = auth.accountLease
        val job =
            scope.async(start = CoroutineStart.LAZY) {
                val reply =
                    try {
                        rpc.fx()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null
                    } catch (_: Exception) {
                        null
                    }
                if (lease != auth.accountLease) return@async
                val time = now()
                if (reply == null) {
                    notBefore = time.plusSeconds(FxReplies.FAILURE_BACKOFF)
                    return@async
                }
                when (val outcome = FxReplies.outcome(reply.status, reply.body, time)) {
                    is FxOutcome.Rates -> {
                        hold(outcome.entry)
                        notBefore = null
                        write(outcome.entry)
                    }
                    is FxOutcome.Unavailable -> notBefore = time.plusSeconds(outcome.seconds)
                    is FxOutcome.RetryAfter -> notBefore = time.plusSeconds(outcome.seconds)
                    FxOutcome.Failed -> notBefore = time.plusSeconds(FxReplies.FAILURE_BACKOFF)
                }
            }
        task = job
        try {
            job.await()
        } finally {
            if (task === job) task = null
        }
    }

    /** An account transition: the back-off was the old account's limit (the rates are public and stay). */
    public fun resetForAccountTransition() {
        task?.cancel()
        task = null
        notBefore = null
    }

    private fun hold(entry: FxCacheEntry) {
        tableState.value = entry.table
        staleState.value = entry.stale
        expiresAt = entry.expiresAt
    }

    private fun write(entry: FxCacheEntry) {
        writeAtomically(cacheFile, entry.json().toString())
    }

    public companion object {
        public const val FILE_NAME: String = "fx-rates.json"
    }
}
