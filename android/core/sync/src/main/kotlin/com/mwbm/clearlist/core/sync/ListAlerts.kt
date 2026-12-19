package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The two kinds of shared-list alert a member can turn off (`rpc/clearlist_notification_prefs`). */
@Serializable
public data class ListAlertPrefs(
    val itemsGiven: Boolean,
    val itemsCollected: Boolean,
) {
    public companion object {
        public val DEFAULT: ListAlertPrefs = ListAlertPrefs(itemsGiven = true, itemsCollected = true)
    }
}

/** A `list-notify` reply: the HTTP status and the raw body. */
public data class NotifyReply(
    val status: Int,
    val body: String,
)

/** What [ListAlerts] needs from the rest of the app: the session, the network and the sync engine. */
public interface ListAlertsHost {
    public val isAuthenticated: Boolean

    /** The signed-in account's scope (lowercase user id). */
    public val accountScope: String

    /** `POST functions/v1/list-notify` (API_CONTRACT §3.12). Throws on a network failure. */
    public suspend fun notifyList(
        listId: UUID,
        kind: ListAlertKind,
        itemIds: List<UUID>,
    ): NotifyReply

    /** `rpc/clearlist_register_push_device` (API_CONTRACT §3.4). */
    public suspend fun registerPushDevice(
        token: String,
        environment: String,
        platform: PushPlatform,
        /** This device's end-to-end push key (`p_key`, base64 of 32 bytes), sent with every registration (PUSH_E2E.md section 4.1). */
        key: String?,
    )

    /** `rpc/clearlist_unregister_push_device`. */
    public suspend fun unregisterPushDevice(token: String)

    /** Whether the list still has queued item upserts; the server counts only edits that have landed. */
    public fun hasUnsentItems(listId: UUID): Boolean

    /**
     * `rpc/clearlist_register_live_activity` for this device's ongoing shopping notice (API_CONTRACT §3.4a): the FCM token and
     * the shared lists it shows, no activity token. A host without it does nothing.
     */
    public suspend fun registerLiveActivity(
        token: String,
        listIds: List<UUID>,
    ) {}

    /** `rpc/clearlist_end_live_activity` for the shopping kind. A host without it does nothing. */
    public suspend fun endLiveActivity(token: String) {}
}

/**
 * Push alerts for shared lists (iOS `ListAlerts`; SYNC_SPEC §8.3). What the
 * user does on a shared list is gathered into one alert per pause: ticks once
 * the user has stopped for a while (sooner when the list is finished),
 * hand-offs and notes after a short wait, "I'm at the shop" at once. The
 * server works out the counts and who hears them.
 *
 * Timers run in [scope]; confine it to one dispatcher, like the sync engine.
 * The app calls [reportNow] on launch and when it leaves the foreground, and
 * keeps the process alive meanwhile (iOS uses a background task).
 */
public class ListAlerts(
    private val store: PreferenceStore,
    private val host: ListAlertsHost,
    private val scope: CoroutineScope,
    /** `production`, or `sandbox` for debug builds (API_CONTRACT §3.4 requires one even for FCM). */
    private val environment: String = "production",
    /** The end-to-end push keys; null in a build or test without them (registrations then carry none). */
    private val keys: PushKeyRing? = null,
    /** The clock for the progress reporter's 5 s gap; tests pass the virtual one. */
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    /**
     * What's still to be reported, for one account. Saved, so a report cut
     * short by the app closing goes out on the next launch.
     */
    public data class Pending(
        val scope: String,
        val collected: Set<UUID> = emptySet(),
        val given: Map<UUID, Set<UUID>> = emptyMap(),
        val noted: Map<UUID, Set<UUID>> = emptyMap(),
    ) {
        public data class Report(
            val listId: UUID,
            val kind: ListAlertKind,
        )

        val isEmpty: Boolean get() = collected.isEmpty() && given.isEmpty() && noted.isEmpty()

        val reports: List<Report> get() =
            collected.map { Report(it, ListAlertKind.COLLECTED) } +
                given.keys.map { Report(it, ListAlertKind.GIVEN) } +
                noted.keys.map { Report(it, ListAlertKind.NOTED) }

        public fun items(
            kind: ListAlertKind,
            listId: UUID,
        ): Set<UUID> =
            when (kind) {
                ListAlertKind.GIVEN -> given[listId].orEmpty()
                ListAlertKind.NOTED -> noted[listId].orEmpty()
                ListAlertKind.COLLECTED, ListAlertKind.SHOPPING, ListAlertKind.REVIEWED, ListAlertKind.PROGRESS -> emptySet()
            }

        /** The batch without what was sent; an emptied list's entry goes. */
        public fun remove(
            kind: ListAlertKind,
            sent: Set<UUID>,
            listId: UUID,
        ): Pending =
            when (kind) {
                ListAlertKind.COLLECTED -> copy(collected = collected - listId)
                ListAlertKind.GIVEN -> copy(given = given.subtracting(listId, sent))
                ListAlertKind.NOTED -> copy(noted = noted.subtracting(listId, sent))
                ListAlertKind.SHOPPING, ListAlertKind.REVIEWED, ListAlertKind.PROGRESS -> this
            }

        private fun Map<UUID, Set<UUID>>.subtracting(
            listId: UUID,
            sent: Set<UUID>,
        ): Map<UUID, Set<UUID>> {
            val left = this[listId].orEmpty() - sent
            return if (left.isEmpty()) this - listId else this + (listId to left)
        }
    }

    /** What a report's reply means for the batch. */
    public sealed interface Outcome {
        /** Sent, or nothing new: forget the batch. */
        public data object Done : Outcome

        /** Too soon after the last one: try again in [after] seconds. */
        public data class Retry(
            val after: Int,
        ) : Outcome

        /** Never going to work (not a member, push not set up, bad request): forget it. */
        public data object Drop : Outcome

        /** Offline or a server fault: keep it for the next time the app opens. */
        public data object Keep : Outcome
    }

    private var pending: Pending = load()
    private val timers = HashMap<String, Job>()

    /** This device's FCM registration token, once Firebase has handed one over. */
    public val deviceToken: String? get() = store.getString(TOKEN_KEY)

    /** Waiting reports (tests and diagnostics). */
    public val waiting: Pending get() = pending

    // Device

    /** From the messaging service: the token Firebase issued. It can change, so every launch re-sends it. */
    public fun didRegister(token: String) {
        // A new or changed token starts a new push key (PUSH_E2E.md section 4.1).
        if (store.getString(TOKEN_KEY) != token) store.putString(ROTATE_KEY, "1")
        store.putString(TOKEN_KEY, token)
        scope.launch {
            uploadToken()
            val lists = liveLists
            if (lists != null && host.isAuthenticated) registerLive(token, lists)
        }
    }

    public suspend fun uploadToken() {
        val token = deviceToken ?: return
        if (!host.isAuthenticated) return
        // Every registration carries the key: one without it deletes the server's copy. A new key is saved before it is
        // sent, and stays current if the call fails.
        val key = keys?.keyForRegistration(force = store.getString(ROTATE_KEY) != null, scope = host.accountScope)
        store.remove(ROTATE_KEY)
        try {
            host.registerPushDevice(token, environment, PushPlatform.FCM, key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort, as on iOS: the next launch sends it again.
        }
    }

    /**
     * Before signing out: report what's waiting, then stop this device getting
     * the account's alerts. Gives up after [FORGET_CAP] (offline) so sign-out isn't held.
     */
    public suspend fun forgetDevice() {
        if (!host.isAuthenticated) {
            keys?.deleteAll()
            return
        }
        val token = deviceToken
        withTimeoutOrNull(FORGET_CAP) {
            reportEverything()
            if (token != null) {
                try {
                    host.unregisterPushDevice(token)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The server drops stale tokens when a send fails.
                }
            }
        }
        // After the unregister: this device's push keys go with the session.
        keys?.deleteAll()
        reset(ClearList.GUEST_SCOPE)
    }

    // Batching

    /** The user ticked an item on a shared list. */
    public fun itemCollected(
        listId: UUID,
        listIsDone: Boolean,
    ) {
        if (!adopt()) return
        pending = pending.copy(collected = pending.collected + listId)
        save()
        schedule(listId, ListAlertKind.COLLECTED, if (listIsDone) FINISHED_PAUSE else COLLECTED_PAUSE)
    }

    /** The user gave an item to another member. */
    public fun itemGiven(
        itemId: UUID,
        listId: UUID,
    ) {
        if (!adopt()) return
        pending = pending.copy(given = pending.given + (listId to pending.given[listId].orEmpty() + itemId))
        save()
        schedule(listId, ListAlertKind.GIVEN, GIVEN_PAUSE)
    }

    /** The user wrote a note on an item that's someone else's. */
    public fun itemNoted(
        itemId: UUID,
        listId: UUID,
    ) {
        if (!adopt()) return
        pending = pending.copy(noted = pending.noted + (listId to pending.noted[listId].orEmpty() + itemId))
        save()
        schedule(listId, ListAlertKind.NOTED, GIVEN_PAUSE)
    }

    /** "I'm at the shop": tells the list's other members straight away. */
    public suspend fun tellShopping(listId: UUID): Outcome {
        if (!host.isAuthenticated) return Outcome.Drop
        return try {
            val reply = host.notifyList(listId, ListAlertKind.SHOPPING, emptyList())
            outcome(reply.status, reply.body)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Outcome.Keep
        }
    }

    /** An admin confirmed or rejected ticks: tells their tickers straight away (kind `reviewed`, P6). Best effort. */
    public suspend fun tellReviewed(listId: UUID) {
        if (!host.isAuthenticated) return
        try {
            host.notifyList(listId, ListAlertKind.REVIEWED, emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The ticker finds out at their next pull.
        }
    }

    // Live shopping notice (docs/widgets/DESIGN.md W28, W30; API_CONTRACT §3.4a, §3.12 kind `progress`)

    private val progressTimers = HashMap<UUID, Job>()

    /** The shared lists the running shopping notice is registered for; null with none. Not saved. */
    private var liveLists: List<UUID>? = null

    /** When each list's last progress report went out ([nowMillis]), for the 5 s gap. */
    private val lastProgress = HashMap<UUID, Long>()

    /**
     * The person ticked, unticked, added, removed or crossed out an item on a shared list they can edit: once they pause for
     * [PROGRESS_PAUSE], `list-notify` is told so other members' ongoing shopping notices get the counts. Counts only: the
     * request holds the list's id and the kind, never a name. Not saved: a report cut short by the app closing is not sent.
     */
    public fun listChanged(listId: UUID) {
        if (!host.isAuthenticated) return
        progressTimers.remove(listId)?.cancel()
        progressTimers[listId] =
            scope.launch {
                delay(progressDelay(listId))
                reportProgress(listId, coroutineContext.job)
            }
    }

    /** [PROGRESS_PAUSE], or the rest of [PROGRESS_MIN_GAP] when this list's last report was a moment ago (the server answers one per list every 5 s). */
    private fun progressDelay(listId: UUID): Duration {
        val last = lastProgress[listId] ?: return PROGRESS_PAUSE
        val rest = PROGRESS_MIN_GAP - (nowMillis() - last).milliseconds
        return if (rest > PROGRESS_PAUSE) rest else PROGRESS_PAUSE
    }

    private suspend fun reportProgress(
        listId: UUID,
        self: Job,
    ) {
        var waits = 0
        // The server counts only edits that have landed: wait a few times for them (a new edit starts over), then report anyway.
        while (host.isAuthenticated && waits < PROGRESS_UPLOAD_WAITS && host.hasUnsentItems(listId)) {
            waits++
            delay(progressDelay(listId))
        }
        // Detach before reporting, so a new edit doesn't cancel the report it is part of.
        if (progressTimers[listId] === self) progressTimers.remove(listId)
        if (!host.isAuthenticated) return
        lastProgress[listId] = nowMillis()
        val reply =
            try {
                host.notifyList(listId, ListAlertKind.PROGRESS, emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
        // A 429 retries once after min(retryAfter, 10) s; every other reply is dropped (an older server answers 400 or 500).
        if (reply.status != 429) return
        delay((retryAfter(reply.body) ?: 5L).coerceIn(1L, PROGRESS_RETRY_CAP).seconds)
        if (!host.isAuthenticated) return
        lastProgress[listId] = nowMillis()
        try {
            host.notifyList(listId, ListAlertKind.PROGRESS, emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Dropped.
        }
    }

    /**
     * The ongoing shopping notice started on [listIds] (the shared ones among its lists): this device tells the server, so other
     * members' ticks reach it as `live` pushes. Without a push token or a shared list nothing is sent. Failures are ignored.
     */
    public fun liveStarted(listIds: List<UUID>) {
        if (listIds.isEmpty() || !host.isAuthenticated) return
        val lists = listIds.distinct().take(MAX_LIVE_LISTS)
        // Kept (in memory only) so a push token that arrives or changes while the notice runs registers it too.
        liveLists = lists
        val token = deviceToken ?: return
        scope.launch { registerLive(token, lists) }
    }

    private suspend fun registerLive(
        token: String,
        lists: List<UUID>,
    ) {
        try {
            host.registerLiveActivity(token, lists)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The notice still runs, without remote counts.
        }
    }

    /** The ongoing shopping notice ended (or the account is going): the server forgets it. Failures are ignored. */
    public fun liveEnded() {
        // A token that arrives after the end registers nothing.
        liveLists = null
        val token = deviceToken ?: return
        if (!host.isAuthenticated) return
        scope.launch {
            try {
                host.endLiveActivity(token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The server's 12-hour expiry cleans up.
            }
        }
    }

    /** Leaving the app (or opening it with reports left over): report now. */
    public fun reportNow(): Job? {
        if (pending.isEmpty) return null
        return scope.launch { reportEverything() }
    }

    private suspend fun reportEverything() {
        for (waiting in pending.reports) report(waiting.listId, waiting.kind)
    }

    /** Batches belong to the signed-in account; another account's are dropped. */
    private fun adopt(): Boolean {
        if (!host.isAuthenticated) return false
        if (pending.scope != host.accountScope) reset(host.accountScope)
        return true
    }

    private fun reset(scope: String) {
        timers.values.forEach { it.cancel() }
        timers.clear()
        progressTimers.values.forEach { it.cancel() }
        progressTimers.clear()
        lastProgress.clear()
        pending = Pending(scope)
        save()
    }

    private fun key(
        listId: UUID,
        kind: ListAlertKind,
    ) = "${kind.raw}:$listId"

    private fun schedule(
        listId: UUID,
        kind: ListAlertKind,
        after: Duration,
    ) {
        val key = key(listId, kind)
        timers.remove(key)?.cancel()
        timers[key] =
            scope.launch {
                delay(after)
                // Detach before reporting, so the report doesn't cancel the coroutine it runs in.
                if (timers[key] === coroutineContext.job) timers.remove(key)
                report(listId, kind)
            }
    }

    private suspend fun report(
        listId: UUID,
        kind: ListAlertKind,
    ) {
        timers.remove(key(listId, kind))?.cancel()
        if (!host.isAuthenticated || pending.scope != host.accountScope) return
        val itemIds = pending.items(kind, listId)
        val due = if (kind == ListAlertKind.COLLECTED) listId in pending.collected else itemIds.isNotEmpty()
        if (!due) return
        if (host.hasUnsentItems(listId)) {
            schedule(listId, kind, UPLOAD_WAIT)
            return
        }
        val outcome =
            try {
                val reply = host.notifyList(listId, kind, itemIds.toList())
                outcome(reply.status, reply.body)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Outcome.Keep
            }
        if (pending.scope != host.accountScope) return
        when (outcome) {
            Outcome.Done, Outcome.Drop -> {
                pending = pending.remove(kind, itemIds, listId)
                save()
            }
            is Outcome.Retry -> schedule(listId, kind, outcome.after.seconds)
            Outcome.Keep -> Unit
        }
    }

    private fun load(): Pending =
        store.getString(PENDING_KEY)?.let { saved ->
            try {
                PendingJson.decodeFromString<SavedPending>(saved).pending()
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        } ?: Pending(ClearList.GUEST_SCOPE)

    private fun save() {
        store.putString(PENDING_KEY, PendingJson.encodeToString(SavedPending.of(pending)))
    }

    /** The saved form: string ids, so the map keys stay JSON object keys. */
    @Serializable
    private data class SavedPending(
        val scope: String,
        val collected: Set<String> = emptySet(),
        val given: Map<String, Set<String>> = emptyMap(),
        val noted: Map<String, Set<String>> = emptyMap(),
    ) {
        fun pending() =
            Pending(
                scope = scope,
                collected = collected.mapTo(HashSet(), UUID::fromString),
                given = given.ids(),
                noted = noted.ids(),
            )

        private fun Map<String, Set<String>>.ids() =
            entries.associate { (list, items) -> UUID.fromString(list) to items.mapTo(HashSet(), UUID::fromString) }

        companion object {
            fun of(pending: Pending) =
                SavedPending(
                    scope = pending.scope,
                    collected = pending.collected.mapTo(HashSet(), UUID::toString),
                    given = pending.given.strings(),
                    noted = pending.noted.strings(),
                )

            private fun Map<UUID, Set<UUID>>.strings() =
                entries.associate { (list, items) -> list.toString() to items.mapTo(HashSet(), UUID::toString) }
        }
    }

    public companion object {
        /** How long a pause in ticking means the user is done for now. */
        public val COLLECTED_PAUSE: Duration = 90.seconds

        /** Sooner when the whole list is ticked: "…Everything's done". */
        public val FINISHED_PAUSE: Duration = 5.seconds
        public val GIVEN_PAUSE: Duration = 20.seconds

        /** A pause in edits after which a list's counts are reported for other members' shopping notices (W28). */
        public val PROGRESS_PAUSE: Duration = 3.seconds

        /** The server answers one `progress` per list and actor every 5 s; the app never calls sooner. */
        public val PROGRESS_MIN_GAP: Duration = 5.seconds

        /** A 429 is retried once, after `min(retryAfter, 10)` seconds. */
        public const val PROGRESS_RETRY_CAP: Long = 10

        /** While the list's own edits are still uploading the server can't count them: wait this many times, then report anyway. */
        public const val PROGRESS_UPLOAD_WAITS: Int = 4

        /** A live registration holds 1 to 20 lists (API_CONTRACT §3.4a). */
        public const val MAX_LIVE_LISTS: Int = 20

        /** While the list's own edits are still uploading, the server can't count them. */
        public val UPLOAD_WAIT: Duration = 10.seconds
        public val FORGET_CAP: Duration = 5.seconds

        public const val PENDING_KEY: String = "clearlist.listAlerts.pending"
        public const val TOKEN_KEY: String = "clearlist.listAlerts.deviceToken"

        /** Set when the token is new or changed: the next registration makes a new push key. */
        public const val ROTATE_KEY: String = "clearlist.listAlerts.rotatePushKey"

        private val PendingJson = Json { ignoreUnknownKeys = true }

        /** What a `list-notify` reply means for the batch (iOS `ListAlerts.outcome`). */
        public fun outcome(
            status: Int,
            body: String,
        ): Outcome =
            when (status) {
                in 200..299 -> Outcome.Done
                429 -> Outcome.Retry((retryAfter(body) ?: 60L).coerceIn(1L, 600L).toInt() + 1)
                400, 401, 403, 404, 503 -> Outcome.Drop
                else -> Outcome.Keep
            }

        /** `{"retryAfter": <integer>}`; anything else (a string, a fraction, no body) counts as absent, as Swift's decoder does. */
        private fun retryAfter(body: String): Long? {
            val value =
                try {
                    (Json.parseToJsonElement(body) as? JsonObject)?.get("retryAfter") as? JsonPrimitive
                } catch (_: SerializationException) {
                    null
                }
            return value?.takeUnless { it.isString }?.longOrNull
        }
    }
}
