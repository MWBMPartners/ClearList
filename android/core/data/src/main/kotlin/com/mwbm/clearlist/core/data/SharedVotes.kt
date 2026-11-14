package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.VoteRow
import com.mwbm.clearlist.core.featureslogic.VoteTallies
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.VoteRows
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Ideas board votes on shared trips (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A4; iOS
// ServicesSharedVotes.swift): server rows, not Room, as shared bills are (M7 decision D6). A much smaller sibling of
// [SharedBills]: one table, one op kind, no refusal texts, the same wire helpers ([BillWire.stamp], [BillWire.order],
// [BillWire.availability]).
//
// • AVAILABILITY. Once per signed-in session, `GET plan_votes?select=id&id=eq.<zero uuid>`: a server without the migration
//   answers 404 PGRST205 (or 400 42P01), and the app shows no votes and joins no vote binding.
// • PULL. `refresh(listIds)` replaces each list's rows with paged GETs (by id), keeping `voted = false` rows so their stamps
//   still order later events, then replays what arrived meanwhile by the echo rule, and caches the raw rows in
//   cacheDir/votes/<list>.json so a stop shows its votes offline.
// • OUTBOX. A tap shows at once and is queued in filesDir/vote-outbox.json: at most one waiting op per plan, each this account's
//   absolute value, sent through `clearlist_set_plan_vote` once its plan is on the server. FIFO, one at a time; network trouble
//   backs off; a refusal is dropped silently and the list pulled. There's no barrier rule: each op is its own row's value, so ops
//   for different plans never depend on each other.
// • REALTIME. A trip's one channel carries `plan_votes` ([com.mwbm.clearlist.core.network.CoopChannel.voteBindings]) once the
//   probe says available; rows go in by the server's stamp whoever wrote them (the echo rule), and a DELETE carries only `{id}`,
//   so an id this device doesn't hold is another trip's clean-up and is ignored.
//
// What's shown = the server's rows ⊕ this account's unsent votes ([SharedVotes.talliesByList]; iOS :5-22).

/**
 * One queued vote (M9c §A4.5; iOS `VoteOp`, ServicesSharedVotes.swift:28-55): this account's absolute value for one plan.
 * Persisted as `{"id","listID","itemID","voted"}`.
 */
public data class VoteOp(
    val listId: UUID,
    val itemId: UUID,
    val voted: Boolean,
    val id: UUID = UUID.randomUUID(),
) {
    public fun json(): JsonObject =
        buildJsonObject {
            put("id", Ids.wire(id))
            put("listID", Ids.wire(listId))
            put("itemID", Ids.wire(itemId))
            put("voted", voted)
        }

    public companion object {
        /** Null for an op without its ids; `voted` defaults to false (an un-vote is always safe to send). */
        public fun from(json: JsonObject): VoteOp? {
            val listId = BillWire.uuid(json["listID"]) ?: return null
            val itemId = BillWire.uuid(json["itemID"]) ?: return null
            return VoteOp(listId, itemId, VoteWire.voted(json["voted"]) ?: false, BillWire.uuid(json["id"]) ?: UUID.randomUUID())
        }
    }
}

/** Reading vote rows (iOS `VoteWire`, ServicesSharedVotes.swift:59-113; the paths are [VoteRows]). */
public object VoteWire {
    /** A held row's key: "<item_id>|<user_id>", lowercase (one row per plan and member; iOS `key`, :70-74). */
    public fun key(row: JsonObject): String? {
        val item = BillWire.lowerId(row["item_id"]) ?: return null
        val user = BillWire.lowerId(row["user_id"]) ?: return null
        return "$item|$user"
    }

    /** A JSON boolean (never a string's or a number's). */
    public fun voted(value: JsonElement?): Boolean? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    /** Whether a row from the server can be held: its ids and its flag (the stamp may be missing: unordered; iOS `isRow`, :78-81). */
    public fun isRow(row: JsonObject): Boolean =
        BillWire.uuid(row["id"]) != null && BillWire.uuid(row["list_id"]) != null && key(row) != null && voted(row["voted"]) != null

    /** The stored row the RPC returns: a JSON object (or the first of an array; iOS `row`, :101-105). */
    public fun row(body: String): JsonObject? =
        try {
            when (val element = SyncJson.parseToJsonElement(body)) {
                is JsonObject -> element
                is JsonArray -> element.firstOrNull() as? JsonObject
                else -> null
            }
        } catch (_: IllegalArgumentException) {
            null
        }
}

/**
 * The vote outbox's file (`filesDir/vote-outbox.json`; iOS `persistOutbox`/`loadOutbox`, ServicesSharedVotes.swift:585-602):
 * `{"v":1,"scope":"<user id>","ops":[…]}`, written atomically after each change. Another account's outbox, or another version's,
 * is never read.
 */
public class VoteOutbox(
    private val file: File,
) {
    public fun read(scope: String): List<VoteOp>? {
        if (scope == ClearList.GUEST_SCOPE) return null
        val json = readJson(file) ?: return null
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return null
        return (json["ops"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(VoteOp::from) }
    }

    public fun write(
        scope: String,
        ops: List<VoteOp>,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("ops", JsonArray(ops.map(VoteOp::json)))
            }
        writeAtomically(file, json.toString())
    }

    public fun delete() {
        file.delete()
    }

    public val exists: Boolean get() = file.isFile

    public companion object {
        public const val VERSION: Long = 1
        public const val FILE_NAME: String = "vote-outbox.json"
    }
}

/**
 * The votes' read cache (`cacheDir/votes/<list>.json`; iOS `writeCache`/`loadCache`, ServicesSharedVotes.swift:514-537):
 * `{"v":1,"scope":"<user id>","fetchedAt":<epoch s>,"rows":[…]}`, the server's raw rows (never the unsent votes), written after
 * each pull and read when a stop's screen opens with nothing in memory. Another account's cache, or another version's, is never
 * read.
 */
public class VoteCache(
    private val directory: File,
) {
    public fun file(listId: UUID): File = File(directory, "${Ids.wire(listId)}.json")

    public fun write(
        listId: UUID,
        scope: String,
        fetchedAt: Long,
        rows: List<JsonObject>,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("fetchedAt", fetchedAt)
                put("rows", JsonArray(rows))
            }
        writeAtomically(file(listId), json.toString())
    }

    public fun read(
        listId: UUID,
        scope: String,
    ): List<JsonObject>? {
        if (scope == ClearList.GUEST_SCOPE) return null
        val json = readJson(file(listId)) ?: return null
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return null
        return (json["rows"] as? JsonArray)?.mapNotNull { it as? JsonObject }
    }

    /** One list's cache: a list the user is no longer on (iOS `forget`, :638). */
    public fun remove(listId: UUID) {
        file(listId).delete()
    }

    /** Every list's cache (sign-out, an account switch, account deletion). */
    public fun clear() {
        directory.deleteRecursively()
    }

    public companion object {
        public const val VERSION: Long = 1
        public const val DIRECTORY_NAME: String = "votes"
    }
}

/** A vote [SharedVotes.seedForUiTests] shows: another member's (or this account's) row on a list. */
public data class SeededVote(
    val itemId: UUID,
    val listId: UUID,
    val userId: String,
    val voted: Boolean,
)

/**
 * The Ideas board's votes (iOS `SharedVotes`, ServicesSharedVotes.swift:117-699): each shared trip list's `plan_votes` rows, a
 * read cache and an offline outbox. One per process ([SharedListSyncEngine] feeds it realtime rows and calls it on channel joins,
 * reconnects, plan uploads and the account's lifecycle). Confine [scope] to one dispatcher (the main one), as iOS keeps it on the
 * main actor.
 */
public class SharedVotes(
    private val auth: AuthClient,
    private val rest: SupabaseRest,
    private val scope: CoroutineScope,
    private val outboxFile: VoteOutbox,
    private val cache: VoteCache,
    /** Waits [Duration] and answers whether to go on (false once cancelled); tests pass their own, with [now]. */
    private val sleep: suspend (Duration) -> Boolean = {
        delay(it)
        true
    },
    private val now: () -> Instant = Instant::now,
) {
    private val available = MutableStateFlow<Boolean?>(null)
    private val talliesState = MutableStateFlow<Map<UUID, Map<UUID, VoteTally>>>(emptyMap())
    private val cachedLists = MutableStateFlow<Set<UUID>>(emptySet())

    /** Whether the server has votes: null until the probe answers (or after an inconclusive one). */
    public val isAvailable: StateFlow<Boolean?> = available.asStateFlow()

    /** Each list's tallies by plan: the server's rows with this account's unsent votes on top. */
    public val talliesByList: StateFlow<Map<UUID, Map<UUID, VoteTally>>> = talliesState.asStateFlow()

    /** Lists whose votes came from the cache this session (shown before the probe answers, §A4.1). */
    public val cachedListIds: StateFlow<Set<UUID>> = cachedLists.asStateFlow()

    /** The device user's role on a list, from its local copy (a stop has its trip's). Set by [SharedListSyncEngine]. */
    public var listRole: suspend (UUID) -> ShareRole? = { null }

    /** Whether a plan is on the server (the engine holds its server baseline): a vote waits until it is. */
    public var isItemOnServer: (UUID) -> Boolean = { false }

    /** Called when the probe finds votes available: the engine joins the vote binding on trip channels and pulls. */
    public var onAvailable: (() -> Unit)? = null

    /** The server's rows per list, by "<item>|<user>" (pull, realtime, accepted writes), `voted = false` ones too. */
    private val serverRows = HashMap<UUID, HashMap<String, JsonObject>>()

    /** Unsent votes, oldest first (persisted): at most one waiting per plan, plus the one in flight. */
    private val ops = ArrayList<VoteOp>()
    private var inFlightOpId: UUID? = null
    private var flushJob: Job? = null
    private var retryJob: Job? = null
    private var failures = 0
    private var probeJob: Job? = null

    /** Realtime changes and accepted replies that arrived while each list's pull ran, replayed after it. */
    private val pullBuffers = HashMap<UUID, MutableList<RealtimePostgresChange>>()

    /** The pull under way per list (its token): a list forgotten meanwhile isn't put back when it ends. */
    private val pullsRunning = HashMap<UUID, UUID>()
    private val pullsOwed = HashSet<UUID>()

    /** Lists whose rows the stamp couldn't order, waiting for their pull to be launched. */
    private val pullsRequested = HashSet<UUID>()

    /** Counts pulls as they start ([pullMark]); [pullStarts] is each list's latest. */
    private var pullCount = 0
    private val pullStarts = HashMap<UUID, Int>()
    private val tasks = LinkedHashMap<UUID, Job>()

    /** UI tests only ([seedForUiTests]): the account and role that stand in for the signed-in ones. */
    private var uiTestMe: String? = null
    private var uiTestRole: ShareRole? = null

    init {
        loadOutbox()
    }

    private val me: String? get() = uiTestMe ?: auth.currentUserId?.lowercase()
    private val accountScope: String get() = auth.accountScope

    /** Seeded for a UI test: nothing is probed, pulled, sent or written. */
    private val isSeeded: Boolean get() = uiTestMe != null

    /** The unsent votes, oldest first. */
    internal val outbox: List<VoteOp> get() = ops.toList()

    private suspend fun isMember(listId: UUID): Boolean {
        val role = uiTestRole ?: listRole(listId)
        return role == ShareRole.OWNER || role == ShareRole.EDITOR || role == ShareRole.VIEWER
    }

    // Reading

    /**
     * Whether [listId]'s Idea cards show votes (§A4.1; iOS `showsVotes(listID:)`, :199-205): this account is a member (viewers
     * too; a personal or revoked trip has none), and the server has votes, or it's not known yet and the list's votes came from
     * the cache (a launch offline). The screens add their own conditions (shared trip, not read-only).
     */
    public suspend fun showsVotes(listId: UUID): Boolean {
        if (me == null || !isMember(listId)) return false
        val known = available.value
        return known == true || (known == null && listId in cachedLists.value)
    }

    /** [showsVotes], again whenever the availability or the cached lists change (the trip screens collect it). */
    public fun observeShowsVotes(listId: UUID): Flow<Boolean> =
        combine(available, cachedLists) { _, _ -> Unit }.map { showsVotes(listId) }.distinctUntilChanged()

    /** The list's tallies by plan id ([com.mwbm.clearlist.core.featureslogic.TripPlanEdits.ideas] reads them; iOS `tallies`, :207-208). */
    public fun tallies(listId: UUID): Map<UUID, VoteTally> = talliesState.value[listId].orEmpty()

    /** [tallies], after every change. */
    public fun observeTallies(listId: UUID): Flow<Map<UUID, VoteTally>> = talliesState.map { it[listId].orEmpty() }.distinctUntilChanged()

    /** One plan's tally: no votes when nothing's held (iOS `tally(itemID:listID:)`, :210-211). */
    public fun tally(
        itemId: UUID,
        listId: UUID,
    ): VoteTally = tallies(listId)[itemId] ?: VoteTally(count = 0, mine = false)

    /** The server's rows held for a list (tests). */
    internal fun heldRows(listId: UUID): List<JsonObject> = serverRows[listId]?.values?.toList().orEmpty()

    // Voting (§A4.5)

    /**
     * This account's vote on a plan of [listId]: true to vote, false to take it back (iOS `setVote`, :218-234). Shows at once and
     * is sent once the plan is on the server. A waiting vote for the plan takes the new value in its place; a vote back to what
     * the server holds (a tap and its undo) is dropped, unless one for the plan is in flight. The op in flight is never changed:
     * a tap while it's out waits behind it and goes next, unless it's the value in flight (a double tap faster than the screen
     * recomposes, or a tap back and forth meanwhile), which has nothing to add. Nothing happens when this account isn't a member,
     * is signed out, or the server lacks votes.
     */
    public suspend fun setVote(
        voted: Boolean,
        itemId: UUID,
        listId: UUID,
    ) {
        if (!isMember(listId)) return
        // From here on, read and written in one step (no suspension), as on iOS's main actor.
        val me = me ?: return
        if (available.value == false) return
        val index = ops.indexOfFirst { it.itemId == itemId && it.id != inFlightOpId }
        if (index >= 0) ops[index] = ops[index].copy(voted = voted) else ops += VoteOp(listId, itemId, voted)
        val inFlight = ops.firstOrNull { it.itemId == itemId && it.id == inFlightOpId }
        val held = serverRows[listId]?.get("${Ids.wire(itemId)}|$me")?.let { VoteWire.voted(it["voted"]) } ?: false
        if (inFlight != null) {
            // What's in flight is what the server will hold (it stays queued if the send fails): the same value waiting behind it
            // would only be sent twice (M9c T14; iOS `setVote`).
            if (voted == inFlight.voted) ops.removeAll { it.itemId == itemId && it.id != inFlight.id }
        } else if (voted == held) {
            ops.removeAll { it.itemId == itemId }
        }
        persistOutbox()
        recompute(listId)
        launch { flush() }
    }

    /** The engine uploaded these plans: a vote waiting for one goes now (iOS `plansReachedServer`, :236-241). */
    public fun plansReachedServer(itemIds: List<UUID>) {
        val ids = itemIds.toSet()
        if (ops.none { it.itemId in ids }) return
        launch { flush() }
    }

    // Outbox: sending (iOS :243-354)

    /**
     * Sends the outbox in order, one op at a time, skipping ops whose plan isn't on the server yet, while signed in and
     * available; network trouble backs off (1, 2, 4, 8, 16, 30 s, then 30 s) and is also retried on reconnect and foreground. A
     * call while a run is going waits for it.
     */
    public suspend fun flush() {
        flushJob?.let {
            it.join()
            return
        }
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    runFlush()
                } finally {
                    if (flushJob === job) flushJob = null
                }
            }
        flushJob = job
        job.join()
    }

    /** A timer's flush: after the run that set it (which may still be ending), a run of its own. */
    private suspend fun flushAfterCurrent() {
        flushJob?.join()
        flush()
    }

    private sealed interface Sent {
        /** Accepted: the stored row the RPC returned (null when it can't be read). */
        data class Accepted(
            val row: JsonObject?,
        ) : Sent

        /** Not now: offline, a timeout, 5xx, 429, a 401 the refresh didn't cure. */
        data object Later : Sent

        /** Refused for good (42501, 22023, P0002, 23514, anything else). */
        data object Refused : Sent
    }

    private suspend fun runFlush() {
        while (!isSeeded &&
            auth.isAuthenticated &&
            !auth.hasPendingAccountDeletion &&
            available.value == true &&
            currentCoroutineContext().isActive
        ) {
            val op = ops.firstOrNull { isItemOnServer(it.itemId) } ?: return
            val lease = auth.accountLease
            inFlightOpId = op.id
            val sent =
                try {
                    send(op)
                } finally {
                    inFlightOpId = null
                }
            if (lease != auth.accountLease) return
            when (sent) {
                is Sent.Accepted -> {
                    failures = 0
                    accept(op, sent.row)
                }
                Sent.Later -> {
                    failures += 1
                    scheduleRetry()
                    return
                }
                Sent.Refused -> {
                    failures = 0
                    refuse(op)
                    // The account changed while the refusal's pull ran: the next account's outbox isn't this run's.
                    if (lease != auth.accountLease) return
                }
            }
        }
    }

    private fun scheduleRetry() {
        val delay = RETRY_DELAYS[(failures - 1).coerceIn(0, RETRY_DELAYS.size - 1)]
        retryJob?.cancel()
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!sleep(delay) || !isActive) return@launch
                } finally {
                    if (retryJob === job) retryJob = null
                }
                flushAfterCurrent()
            }
        retryJob = job
        job.start()
    }

    /** One RPC call (a 401 refreshes the session once: [SupabaseRest.billRequest]); what its reply means for the op (iOS `send`, :317-328). */
    private suspend fun send(op: VoteOp): Sent =
        try {
            val reply = rest.setPlanVote(op.listId, op.itemId, op.voted)
            when (reply.status) {
                in 200..299 -> Sent.Accepted(VoteWire.row(reply.body))
                401, 408, 425, 429, in 500..599 -> Sent.Later
                else -> Sent.Refused
            }
        } catch (_: CancellationException) {
            // The account changed under the request, or the run was cancelled (then this rethrows).
            currentCoroutineContext().ensureActive()
            Sent.Later
        } catch (_: Exception) {
            Sent.Later
        }

    /**
     * An accepted vote becomes the server's row, by the echo rule (and replayed over a pull under way). The op goes when its value
     * is still what was sent; one made while it was in flight waits behind it and goes next. A reply the device can't read is
     * pulled (iOS `accept`, :330-344).
     */
    private fun accept(
        op: VoteOp,
        row: JsonObject?,
    ) {
        val index = ops.indexOfFirst { it.id == op.id }
        if (index < 0) return // its list was forgotten meanwhile
        if (ops[index].voted == op.voted) ops.removeAt(index)
        var pull = true
        if (row != null &&
            VoteWire.isRow(row) &&
            BillWire.uuid(row["list_id"]) == op.listId &&
            BillWire.uuid(row["item_id"]) == op.itemId
        ) {
            pullBuffers[op.listId]?.add(RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, VoteRows.TABLE, row, EMPTY))
            pull = applyServerRow(row, op.listId)
        }
        persistOutbox()
        recompute(op.listId)
        if (pull) requestPull(op.listId)
    }

    /**
     * A refused vote is dropped and its list pulled, with no message (§A4.5): the plan was deleted, the person was removed
     * (revocation handles that), or the trip stopped being a trip (iOS `refuse`, :346-354).
     */
    private suspend fun refuse(op: VoteOp) {
        if (ops.none { it.id == op.id }) return // its list was forgotten meanwhile
        ops.removeAll { it.id == op.id }
        persistOutbox()
        recompute(op.listId)
        refresh(listOf(op.listId))
    }

    // Tallies

    /** Recomputes a list's tallies: its server rows with this account's unsent votes on top ([VoteTallies]; iOS `recompute`, :358-377). */
    private fun recompute(listId: UUID) {
        val rows = serverRows[listId]
        val pending = ops.filter { it.listId == listId }
        if (rows == null && pending.isEmpty() && talliesState.value[listId] == null) return
        val me = me
        if (me == null) {
            talliesState.value = talliesState.value + (listId to emptyMap())
            return
        }
        val values = LinkedHashMap<String, Boolean>()
        for (op in pending) values[Ids.wire(op.itemId)] = op.voted // the latest op for a plan wins
        val made =
            VoteTallies.make(
                rows.orEmpty().values.mapNotNull { row ->
                    val item = BillWire.lowerId(row["item_id"]) ?: return@mapNotNull null
                    val user = BillWire.lowerId(row["user_id"]) ?: return@mapNotNull null
                    val voted = VoteWire.voted(row["voted"]) ?: return@mapNotNull null
                    VoteRow(item, user, voted)
                },
                values,
                me,
            )
        val tallies = HashMap<UUID, VoteTally>()
        for ((item, tally) in made) Ids.parse(item)?.let { tallies[it] = tally }
        if (talliesState.value[listId] != tallies) talliesState.value = talliesState.value + (listId to tallies)
    }

    // Availability (§A4.1)

    /** Asks the server once per signed-in session whether it has votes (again after an inconclusive answer; iOS :381-399). */
    public suspend fun probeIfNeeded() {
        if (available.value != null || isSeeded || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        probeJob?.let {
            it.join()
            return
        }
        val lease = auth.accountLease
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val reply = attempt { rest.probeVotes() } ?: return@launch
                if (lease != auth.accountLease) return@launch
                available.value = BillWire.availability(reply.status, reply.body)
            }
        probeJob = job
        job.join()
        if (probeJob === job) probeJob = null
        if (available.value != true || lease != auth.accountLease) return
        for (listId in ops.map { it.listId }.toSet()) recompute(listId)
        onAvailable?.invoke()
        launch { flush() }
    }

    // Pull and cache (§A4.3)

    /**
     * A stop's screen opened on [listIds]: their cached votes show at once when nothing's in memory, then they're pulled, unless a
     * pull of them has started since (the engine pulls a trip's votes as its channel opens: the screen asks for both, and one pull
     * does), and the outbox is sent (iOS `open(listIDs:)`, :403-423).
     */
    public fun open(listIds: List<UUID>) {
        val ids = listIds.distinct()
        if (ids.isEmpty() || isSeeded) return
        for (listId in ids) {
            if (serverRows[listId] != null) continue
            val cached = loadCache(listId) ?: continue
            serverRows[listId] = cached
            cachedLists.value = cachedLists.value + listId
            recompute(listId)
        }
        val mark = pullMark()
        launch {
            probeIfNeeded()
            refresh(ids, unlessPulledAfter = mark)
            flush()
        }
    }

    /** A point in the pulls' order: [refresh] with `unlessPulledAfter` skips a list whose pull started after it (iOS :425-426). */
    public fun pullMark(): Int = pullCount

    /**
     * The list's rows the stamp couldn't order: one pull, launched once however many rows ask (and not at all for a list forgotten
     * before it starts; iOS `requestPull`, :428-436).
     */
    private fun requestPull(listId: UUID) {
        if (!pullsRequested.add(listId)) return
        launch {
            if (!pullsRequested.remove(listId)) return@launch
            refresh(listOf(listId))
        }
    }

    /**
     * Replaces each list's rows with the server's (`voted = false` rows included), replays over them what arrived meanwhile (by the
     * echo rule), then caches them. A list already being pulled is pulled once more after; with [unlessPulledAfter] (a
     * [pullMark]), a list whose pull started after it isn't pulled again (opening a stop pulls once; iOS
     * `refresh(listIDs:unlessPulledAfter:)`, :438-492).
     */
    public suspend fun refresh(
        listIds: List<UUID>,
        unlessPulledAfter: Int? = null,
    ) {
        if (available.value != true || isSeeded || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        val wanted = listIds.toSet().filter { id -> unlessPulledAfter?.let { mark -> (pullStarts[id] ?: Int.MIN_VALUE) <= mark } ?: true }
        pullsOwed += wanted.filter { it in pullsRunning }
        val ids = wanted.filter { it !in pullsRunning }.sortedBy { Ids.wire(it) }
        if (ids.isEmpty()) return
        val token = UUID.randomUUID()
        pullCount += 1
        for (id in ids) {
            pullBuffers[id] = mutableListOf()
            pullsRunning[id] = token
            pullStarts[id] = pullCount
        }
        val lease = auth.accountLease
        var mine = emptyList<UUID>()
        try {
            val fetched = rest.fetchVoteRows(ids)
            if (lease != auth.accountLease) throw CancellationException("The account changed")
            val byList = ids.associateWith { HashMap<String, JsonObject>() }
            for (row in fetched) {
                if (!VoteWire.isRow(row)) continue
                val held = BillWire.uuid(row["list_id"])?.let { byList[it] } ?: continue
                val key = VoteWire.key(row) ?: continue
                if (BillWire.order(row, held[key]) != BillWire.Order.OLDER) held[key] = row
            }
            for (id in ids) {
                if (pullsRunning[id] != token) continue
                serverRows[id] = byList.getValue(id)
                cachedLists.value = cachedLists.value - id
                // What arrived while the pull ran, over it; a row the stamp can't order is applied as it came.
                for (change in pullBuffers[id].orEmpty().toList()) {
                    if (change.kind == RealtimePostgresChange.Kind.DELETE) {
                        val deleted = BillWire.lowerId(change.oldRecord["id"]) ?: continue
                        serverRows[id]?.values?.removeAll { BillWire.lowerId(it["id"]) == deleted }
                    } else {
                        applyServerRow(change.record, id)
                    }
                }
                writeCache(id)
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // Offline or refused: what's shown stays; the next reconnect, foreground or screen pulls again.
        } finally {
            // A list forgotten meanwhile ([forget]) stays forgotten, and one pulled again since keeps its new pull.
            mine = ids.filter { pullsRunning[it] == token }
            for (id in mine) {
                pullBuffers.remove(id)
                pullsRunning.remove(id)
                recompute(id)
            }
        }
        val again = pullsOwed.intersect(mine.toSet())
        pullsOwed -= again
        if (again.isNotEmpty() && lease == auth.accountLease) refresh(again.toList())
    }

    /** The server's raw rows, never the unsent votes (iOS `writeCache`, :516-524). */
    private fun writeCache(listId: UUID) {
        val rows = serverRows[listId] ?: return
        if (isSeeded) return
        cache.write(listId, accountScope, now().epochSecond, rows.entries.sortedBy { it.key }.map { it.value })
    }

    /** This account's cached rows of a list; another account's file, or another version's, is never read (iOS `loadCache`, :526-537). */
    private fun loadCache(listId: UUID): HashMap<String, JsonObject>? {
        val rows = cache.read(listId, accountScope) ?: return null
        val held = HashMap<String, JsonObject>()
        for (row in rows) {
            if (!VoteWire.isRow(row) || BillWire.uuid(row["list_id"]) != listId) continue
            VoteWire.key(row)?.let { held[it] = row }
        }
        return held
    }

    // Realtime (§A4.4)

    /**
     * A `plan_votes` change from a trip's channel, into its list's rows by the echo rule ([BillWire.order]: unless the row held
     * from the server is newer by `updated_at`, whoever wrote it; a row the stamp can't order is applied and the list pulled). A
     * DELETE carries only `{id}` and removes the row with that id wherever it's held; an id nobody holds is another trip's
     * clean-up, ignored. Rows of a list that isn't loaded wait for its pull; rows during a pull are also replayed after it
     * (iOS `apply(_:)`, :541-570). Undecodable rows are skipped.
     */
    public fun apply(change: RealtimePostgresChange) {
        if (change.table != VoteRows.TABLE) return
        if (change.kind == RealtimePostgresChange.Kind.DELETE) {
            val id = BillWire.lowerId(change.oldRecord["id"]) ?: return
            for (buffer in pullBuffers.values) buffer.add(change)
            for ((listId, rows) in serverRows.entries.toList()) {
                val key = rows.entries.firstOrNull { BillWire.lowerId(it.value["id"]) == id }?.key ?: continue
                rows.remove(key)
                recompute(listId)
            }
            return
        }
        if (!VoteWire.isRow(change.record)) return
        val listId = BillWire.uuid(change.record["list_id"]) ?: return
        pullBuffers[listId]?.add(change)
        if (serverRows[listId] == null) return
        if (applyServerRow(change.record, listId)) requestPull(listId)
        recompute(listId)
    }

    /**
     * A row from the server into the list's rows by the echo rule ([BillWire.order]): [BillWire.Order.NEWER] replaces,
     * [BillWire.Order.OLDER] and [BillWire.Order.SAME] change nothing; true when the stamp couldn't order it
     * ([BillWire.Order.TIED], [BillWire.Order.UNORDERED]): pull the list (iOS `applyServerRow`, :572-583).
     */
    private fun applyServerRow(
        row: JsonObject,
        listId: UUID,
    ): Boolean {
        if (!VoteWire.isRow(row)) return false
        val key = VoteWire.key(row) ?: return false
        val order = BillWire.order(row, serverRows[listId]?.get(key))
        if (order == BillWire.Order.OLDER || order == BillWire.Order.SAME) return false
        serverRows.getOrPut(listId) { HashMap() }[key] = row
        return order == BillWire.Order.TIED || order == BillWire.Order.UNORDERED
    }

    // Outbox file (§A4.5)

    private fun persistOutbox() {
        if (isSeeded) return
        outboxFile.write(accountScope, ops)
    }

    /** The signed-in account's outbox from disk; another account's, or another version's, is discarded. */
    private fun loadOutbox() {
        val loaded = outboxFile.read(accountScope) ?: return
        ops.clear()
        ops += loaded
    }

    // Account lifecycle (§A4.6)

    /** Stops sending (an account transition is starting; iOS `suspend`, :606-612). */
    public fun suspend() {
        retryJob?.cancel()
        retryJob = null
        flushJob?.cancel()
        flushJob = null
        tasks.values.toList().forEach { it.cancel() }
        tasks.clear()
    }

    /**
     * Sign-out or an account switch: the cache and the outbox go, nothing of the old account stays in memory, and the next account
     * probes again (iOS `resetForAccountTransition`, :614-627).
     */
    public fun resetForAccountTransition() {
        suspend()
        probeJob?.cancel()
        probeJob = null
        available.value = null
        serverRows.clear()
        talliesState.value = emptyMap()
        cachedLists.value = emptySet()
        ops.clear()
        inFlightOpId = null
        failures = 0
        pullBuffers.clear()
        pullsRunning.clear()
        pullsOwed.clear()
        pullsRequested.clear()
        pullStarts.clear()
        uiTestMe = null
        uiTestRole = null
        cache.clear()
        outboxFile.delete()
    }

    /**
     * Lists the user is no longer on, or that left the device's synced set (revocation, leaving, a stop removed, Stop Sharing's
     * old ids: the engine's `forgetList`): their votes go from memory, the cache and the outbox. A pull or a send under way for them
     * brings nothing back (iOS `forget(listIDs:)`, :629-645).
     */
    public fun forget(listIds: List<UUID>) {
        val ids = listIds.toSet()
        if (ids.isEmpty()) return
        for (id in ids) {
            serverRows.remove(id)
            pullBuffers.remove(id)
            pullsRunning.remove(id)
            pullStarts.remove(id)
            cache.remove(id)
        }
        talliesState.value = talliesState.value - ids
        cachedLists.value = cachedLists.value - ids
        pullsOwed -= ids
        pullsRequested -= ids
        val count = ops.size
        ops.removeAll { it.listId in ids }
        if (ops.size != count) persistOutbox()
    }

    /** The deleted account's cache and outbox, after account deletion (the server deleted its votes by cascade; iOS :647-651). */
    public fun removeDeletedAccountData(scope: String) {
        if (scope != accountScope) return
        resetForAccountTransition()
    }

    /**
     * UI tests and the debug trip seed only (M9c §A8.2; iOS `seedForUITests(me:role:rows:)`, :653-670): shows [rows] on their
     * lists with no server. [me] stands in for the signed-in account and [role] for its role on every list; nothing is probed,
     * pulled, sent, cached or written to disk, and a tap stays in memory as an unsent vote, which counts at once.
     */
    public fun seedForUiTests(
        me: String,
        role: ShareRole = ShareRole.EDITOR,
        rows: List<SeededVote>,
    ) {
        suspend()
        uiTestMe = me.lowercase()
        uiTestRole = role
        available.value = true
        ops.clear()
        rows.forEachIndexed { index, row ->
            val raw =
                buildJsonObject {
                    put("id", Ids.wire(UUID.randomUUID()))
                    put("item_id", Ids.wire(row.itemId))
                    put("list_id", Ids.wire(row.listId))
                    put("user_id", row.userId.lowercase())
                    put("voted", row.voted)
                    put("updated_at", String.format(Locale.ROOT, "2026-11-13T10:00:%02d.000000+00:00", index % 60))
                }
            VoteWire.key(raw)?.let { serverRows.getOrPut(row.listId) { HashMap() }[it] = raw }
        }
        for (listId in rows.map { it.listId }.toSet()) recompute(listId)
    }

    private fun launch(work: suspend () -> Unit) {
        val id = UUID.randomUUID()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    work()
                } finally {
                    tasks.remove(id)
                }
            }
        tasks[id] = job
        job.start()
    }

    /** Waits until every launched pull, send, retry and probe has finished (tests; iOS `settle`, :681-698). */
    internal suspend fun settle() {
        repeat(SETTLE_ROUNDS) {
            val next =
                tasks.values.firstOrNull { !it.isCompleted }
                    ?: listOfNotNull(flushJob, retryJob, probeJob).firstOrNull { !it.isCompleted }
                    ?: return
            next.join()
        }
    }

    /** A call whose failure (offline, the account changed) reads as no answer; this coroutine's own cancellation still ends it. */
    private suspend fun <T> attempt(call: suspend () -> T): T? =
        try {
            call()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
        }

    public companion object {
        /** The outbox's back-off: 1, 2, 4, 8, 16, then 30 s for every later failure (§A4.5). */
        private val RETRY_DELAYS = listOf(1, 2, 4, 8, 16, 30).map { it.seconds }
        private const val SETTLE_ROUNDS = 1_000
        private val EMPTY = JsonObject(emptyMap())
    }
}
