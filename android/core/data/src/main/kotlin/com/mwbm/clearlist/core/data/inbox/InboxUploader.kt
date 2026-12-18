package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.inbox.InboxBackoff
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxEndpoint
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.InboxMultipart
import com.mwbm.clearlist.core.network.inbox.InboxRequest
import com.mwbm.clearlist.core.network.inbox.InboxResponse
import com.mwbm.clearlist.core.network.inbox.InboxUploadOutcome
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import kotlin.time.Duration

/**
 * Set when the server rejects the capture key (401). The app, on its next open, registers a new key, saves it in the
 * [InboxCaptureKeyStore], calls [clear] and drains the outbox (iOS `InboxCaptureKeyFlag`; key
 * `clearlist.inbox.keyNeedsRegistration`, a list of account scopes).
 */
public class InboxCaptureKeyFlag(
    private val prefs: PreferenceStore,
) {
    private val serializer = ListSerializer(String.serializer())

    private fun scopes(): List<String> =
        prefs.getString(KEY)?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    @Synchronized
    public fun isFlagged(scope: String): Boolean = scope in scopes()

    @Synchronized
    public fun set(scope: String) {
        val current = scopes()
        if (scope !in current) prefs.putString(KEY, Json.encodeToString(serializer, current + scope))
    }

    @Synchronized
    public fun clear(scope: String) {
        val remaining = scopes().filter { it != scope }
        if (remaining.isEmpty()) prefs.remove(KEY) else prefs.putString(KEY, Json.encodeToString(serializer, remaining))
    }

    public companion object {
        public const val KEY: String = "clearlist.inbox.keyNeedsRegistration"
    }
}

/**
 * The earliest time each item may be sent again (retry backoff or `Retry-After`), kept in the sync preferences so it survives
 * the process (iOS `InboxRetrySchedule`; key `clearlist.inbox.notBefore`, item id to epoch seconds).
 */
public class InboxRetrySchedule(
    private val prefs: PreferenceStore,
) {
    private val serializer = MapSerializer(String.serializer(), Double.serializer())

    private fun load(): Map<String, Double> =
        prefs
            .getString(KEY)
            ?.let {
                runCatching { Json.decodeFromString(serializer, it) }.getOrNull()
            }.orEmpty()

    private fun save(all: Map<String, Double>) {
        if (all.isEmpty()) prefs.remove(KEY) else prefs.putString(KEY, Json.encodeToString(serializer, all))
    }

    @Synchronized
    public fun notBefore(id: UUID): Instant? = load()[id.toString()]?.let { Instant.ofEpochMilli((it * 1000).toLong()) }

    @Synchronized
    public fun set(
        date: Instant,
        ids: List<UUID>,
    ) {
        val all = load().toMutableMap()
        ids.forEach { all[it.toString()] = date.toEpochMilli() / 1000.0 }
        save(all)
    }

    @Synchronized
    public fun clear(ids: List<UUID>) {
        val all = load().toMutableMap()
        ids.forEach { all.remove(it.toString()) }
        save(all)
    }

    public companion object {
        public const val KEY: String = "clearlist.inbox.notBefore"
    }
}

/** This device's id in the envelope (`device_id`): made once and kept (iOS `InboxDeviceID`, key `clearlist.inbox.deviceID`). */
public object InboxDeviceId {
    public const val KEY: String = "clearlist.inbox.deviceID"

    public fun current(prefs: PreferenceStore): UUID {
        Ids.parse(prefs.getString(KEY))?.let { return it }
        val id = UUID.randomUUID()
        prefs.putString(KEY, id.toString())
        return id
    }
}

/** What one [InboxUploader.drain] did (iOS `InboxDrainReport`). */
public data class InboxDrainReport(
    /** Requests sent (answered, failed or cancelled). */
    val started: Int = 0,
    val skipped: Skip? = null,
    /** Items held back by backoff. */
    val waiting: Int = 0,
    /** Items that could not be sent as they are and became `failed`. */
    val rejected: Int = 0,
    /** Items still waiting to upload after this drain. */
    val pending: Int = 0,
    /** A send was answered 401 during this drain: the key is flagged, and nothing more is sent until it is registered again. */
    val keyRejected: Boolean = false,
) {
    public enum class Skip { NO_KEY, NEEDS_REGISTRATION, STORAGE_UNAVAILABLE }
}

/**
 * Sends the Smart Inbox outbox to `inbox-ingest` (iOS `InboxUploader`, ServicesInboxUploader.swift). The WorkManager worker
 * calls [drain]; nothing here knows Android.
 *
 * Rules:
 * - An item stays `local_pending` ("Saved on Device") until a 2xx confirms it. Only then does it become `received`, with the
 *   server's import id.
 * - 401: the item stays pending and the key is flagged for re-registration ([InboxCaptureKeyFlag]); nothing is sent for that
 *   account until the flag is cleared.
 * - Retryable failures back off (30 s, doubling, up to 1 h, or the server's `Retry-After`); after 24 h the item becomes `failed`
 *   so the user is asked. Non-retryable errors fail at once with the error code.
 * - Logs hold no bodies, names or URLs. Errors are codes.
 *
 * One drain runs at a time: another waits for it. A drain stopped half way (the process dies, the worker is cancelled) leaves its
 * items pending, and the next one sends the same ids, which the server deduplicates.
 */
public class InboxUploader(
    public val outbox: InboxOutbox,
    private val keys: InboxCaptureKeyStore,
    private val http: InboxHttp,
    private val prefs: PreferenceStore,
    private val endpoint: InboxEndpoint = InboxEndpoint.PRODUCTION,
    private val clock: () -> Instant = { Instant.now() },
    private val jitter: () -> Double = { Random.nextDouble(0.85, 1.15) },
    /** Called when a send is rejected with 401 (the flag is set first and survives a restart, so a hook is optional). */
    private val onKeyRejected: ((scope: String) -> Unit)? = null,
) {
    private val flag = InboxCaptureKeyFlag(prefs)
    private val schedule = InboxRetrySchedule(prefs)
    private val drainLock = Mutex()
    private val calls = HashMap<Deferred<*>, Call>()

    /** A send in flight: whose it is, which items it carries and the body file it reads. */
    private class Call(
        val scope: String,
        val items: List<UUID>,
        val body: File,
    )

    /** Bumped by [cancelAll]: a drain that began before it sends nothing more for that account. Guarded by [calls]. */
    private val epochs = HashMap<String, Int>()

    private fun epoch(scope: String): Int = synchronized(calls) { epochs[scope] ?: 0 }

    public val keyFlag: InboxCaptureKeyFlag get() = flag

    /** Sends what is waiting for [scope]: builds each request body as a file, posts it and records the answer. */
    public suspend fun drain(scope: String): InboxDrainReport {
        val began = epoch(scope)
        return drainLock.withLock {
            // Cancelled (delete, sign-out, forget) while this drain waited its turn: it sends nothing.
            if (epoch(scope) != began) return@withLock InboxDrainReport()
            val key = keys.load(scope) ?: return@withLock InboxDrainReport(skipped = InboxDrainReport.Skip.NO_KEY)
            if (flag.isFlagged(scope)) return@withLock InboxDrainReport(skipped = InboxDrainReport.Skip.NEEDS_REGISTRATION)
            val now = clock()
            val pending =
                try {
                    outbox.pendingUpload(scope)
                } catch (_: java.io.IOException) {
                    return@withLock InboxDrainReport(skipped = InboxDrainReport.Skip.STORAGE_UNAVAILABLE)
                }
            val ready = pending.filter { (schedule.notBefore(it.id) ?: Instant.MIN) <= now }
            var report = InboxDrainReport(waiting = pending.size - ready.size)
            if (ready.isEmpty()) return@withLock report.copy(pending = pending.size)
            sweepStaleBodies(now)
            val plans = InboxEnvelopeBuilder.plans(ready, outbox, InboxDeviceId.current(prefs), now)
            for (plan in plans) {
                for (rejection in plan.rejected) {
                    if (runCatching { outbox.move(rejection.id, scope, InboxStatus.FAILED, rejection.code) }.isSuccess) {
                        report = report.copy(rejected = report.rejected + 1)
                    }
                }
                if (plan.itemIds.isEmpty()) continue
                if (epoch(scope) != began) break
                val sent = send(plan, scope, key, now, began)
                if (sent) report = report.copy(started = report.started + 1)
                if (epoch(scope) != began) break
                // Every further request would be refused the same way.
                if (flag.isFlagged(scope)) break
            }
            report.copy(pending = runCatching { outbox.pendingUpload(scope).size }.getOrDefault(0), keyRejected = flag.isFlagged(scope))
        }
    }

    private suspend fun send(
        plan: InboxRequestPlan,
        scope: String,
        key: InboxCaptureKey,
        now: Instant,
        began: Int,
    ): Boolean {
        val directory = outbox.uploadsDirectory
        val name = "${now.epochSecond}-${UUID.randomUUID()}.body"
        val bodyFile = File(directory, name)
        try {
            val boundary = InboxMultipart.newBoundary()
            InboxMultipart.writeBody(plan.envelope.encoded(), plan.files, boundary, bodyFile)
            val request =
                InboxRequest(
                    url = endpoint.url,
                    headers = mapOf("X-ClearList-Capture" to key.headerValue, "apikey" to endpoint.anonKey),
                    contentType = InboxMultipart.contentType(boundary),
                    body = bodyFile,
                )
            return when (val answer = post(request, Call(scope, plan.itemIds, bodyFile), began)) {
                is Answer.Cancelled -> {
                    // Cancelled by `cancel`: those items already moved. Any group-mates simply go again.
                    schedule.clear(plan.itemIds)
                    true
                }
                is Answer.Failed -> {
                    scheduleRetry(plan.itemIds, scope, now, null, "network")
                    true
                }
                is Answer.Replied -> {
                    finish(plan.itemIds, scope, answer.response, clock())
                    true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            // The body couldn't be written (disk full, a payload vanished): leave the items pending, back off.
            schedule.set(now.plusMillis(InboxBackoff.delay(1).inWholeMilliseconds), plan.itemIds)
            return false
        } finally {
            bodyFile.delete()
        }
    }

    private sealed interface Answer {
        class Replied(
            val response: InboxResponse,
        ) : Answer

        data object Failed : Answer

        data object Cancelled : Answer
    }

    /** Posts in a child of its own, so [cancel] can stop this request alone. */
    private suspend fun post(
        request: InboxRequest,
        info: Call,
        began: Int,
    ): Answer =
        coroutineScope {
            val call =
                async<Answer> {
                    try {
                        Answer.Replied(http.post(request))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Answer.Failed
                    }
                }
            synchronized(calls) {
                calls[call] = info
                // [cancelAll] ran while the body was being written: this send never goes out.
                if ((epochs[info.scope] ?: 0) != began) call.cancel(CancellationException("cancelled"))
            }
            try {
                call.await()
            } catch (e: CancellationException) {
                // The drain itself was cancelled, or only this call was.
                coroutineContext.ensureActive()
                Answer.Cancelled
            } finally {
                synchronized(calls) { calls.remove(call) }
            }
        }

    /** Bodies are named `<epoch seconds>-<uuid>.body`; one older than two days belongs to a dead drain. */
    private fun sweepStaleBodies(now: Instant) {
        val names = outbox.uploadsDirectory.list() ?: return
        for (name in names) {
            val seconds = name.substringBefore('-').toLongOrNull() ?: continue
            if (now.epochSecond - seconds > 2 * 86_400) File(outbox.uploadsDirectory, name).delete()
        }
    }

    // MARK: Cancel and retry

    /**
     * Stops sending [itemIds] and marks them `failed` ("cancelled"); the user can retry them. A request that also carried other
     * items is cancelled whole, and those items are sent again on the next drain.
     */
    public fun cancel(
        itemIds: Set<UUID>,
        scope: String,
    ) {
        for (id in itemIds) {
            runCatching { outbox.move(id, scope, InboxStatus.FAILED, "cancelled") }
            schedule.clear(listOf(id))
        }
        val matching =
            synchronized(calls) {
                calls.filterValues { it.scope == scope && it.items.any(itemIds::contains) }.keys.toList()
            }
        matching.forEach { it.cancel(CancellationException("cancelled")) }
    }

    /**
     * Cancels every send of [scope] in flight, and any still to start in a drain that is running or waiting, and removes their body
     * files (iOS `cancelAll(scope:)`; delete and forget, P1-L3): an upload that finished after the person deleted their data would
     * create an import holding what they just deleted. The items stay where they are (a caller that is removing them removes them,
     * and they are not marked failed); other accounts' sends go on.
     */
    public fun cancelAll(scope: String) {
        val stopped =
            synchronized(calls) {
                epochs[scope] = (epochs[scope] ?: 0) + 1
                calls.filterValues { it.scope == scope }.toList()
            }
        for ((call, info) in stopped) {
            call.cancel(CancellationException("cancelled"))
            info.body.delete()
            schedule.clear(info.items)
        }
    }

    /** Puts a failed item back in the queue and clears its wait (the "Try Again" action). */
    public fun retry(
        itemId: UUID,
        scope: String,
    ) {
        outbox.move(itemId, scope, InboxStatus.LOCAL_PENDING)
        schedule.clear(listOf(itemId))
    }

    // MARK: Answers

    private fun finish(
        items: List<UUID>,
        scope: String,
        response: InboxResponse,
        now: Instant,
    ) {
        when (val outcome = InboxUploadOutcome.map(response.status, response.body, response.retryAfter)) {
            is InboxUploadOutcome.Confirmed -> {
                for (id in items) {
                    // A 2xx for an item the user cancelled meanwhile still counts: the server has it.
                    runCatching { outbox.move(id, scope, InboxStatus.RECEIVED, importId = outcome.imports[id]) }
                }
                schedule.clear(items)
            }
            InboxUploadOutcome.Unauthenticated -> {
                flag.set(scope)
                schedule.clear(items)
                onKeyRejected?.invoke(scope)
            }
            is InboxUploadOutcome.Retry -> scheduleRetry(items, scope, now, outcome.after, outcome.code)
            is InboxUploadOutcome.Rejected -> {
                for (id in items) runCatching { outbox.move(id, scope, InboxStatus.FAILED, outcome.code) }
                schedule.clear(items)
            }
        }
    }

    /** Counts a failed attempt and sets the next time. Past 24 hours the item becomes `failed`. */
    private fun scheduleRetry(
        items: List<UUID>,
        scope: String,
        now: Instant,
        after: Duration?,
        code: String,
    ) {
        for (id in items) {
            val item = runCatching { outbox.item(id, scope) }.getOrNull() ?: continue
            if (item.status != InboxStatus.LOCAL_PENDING) continue
            runCatching { outbox.recordAttempt(id, scope) }
            if (now.toEpochMilli() - item.createdAt.toEpochMilli() > InboxBackoff.giveUpAfter.inWholeMilliseconds) {
                runCatching { outbox.move(id, scope, InboxStatus.FAILED, code) }
                schedule.clear(listOf(id))
                continue
            }
            val backoff = InboxBackoff.delay(item.attempts + 1) * jitter()
            val wait = maxOf(backoff, minOf(after ?: Duration.ZERO, InboxBackoff.cap))
            schedule.set(now.plusMillis(wait.inWholeMilliseconds), listOf(id))
        }
    }
}
