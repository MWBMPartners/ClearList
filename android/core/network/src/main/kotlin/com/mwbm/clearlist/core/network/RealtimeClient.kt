package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.sync.string
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A row-level change streamed from Postgres. */
public data class RealtimePostgresChange(
    val kind: Kind,
    val table: String,
    /** New row values (INSERT / UPDATE). Empty for DELETE. */
    val record: JsonObject,
    /** Old row values (DELETE; primary key only unless REPLICA IDENTITY FULL). */
    val oldRecord: JsonObject,
) {
    public enum class Kind { INSERT, UPDATE, DELETE }
}

/** One subscription sent at join time. */
public data class RealtimePostgresBinding(
    /** `*`, `INSERT`, `UPDATE` or `DELETE`. */
    val event: String,
    val table: String,
    /** For example `list_id=eq.<uuid>`. */
    val filter: String? = null,
) {
    internal fun payload(): JsonObject =
        buildJsonObject {
            put("event", event)
            put("schema", "public")
            put("table", table)
            if (filter != null) put("filter", filter)
        }
}

/** One topic. Created with [RealtimeClient.channel]; callbacks run on the client's dispatcher. */
public class RealtimeChannel internal constructor(
    public val topic: String,
) {
    public var onPostgresChange: ((RealtimePostgresChange) -> Unit)? = null

    /** Every tracked member's first meta, after each presence change. */
    public var onPresenceChange: ((List<JsonObject>) -> Unit)? = null

    /**
     * Called each time a join of this channel is acknowledged (a first join, a re-join with new bindings, a rejoin after a
     * reconnect), after [RealtimeClient.onReconnected] when that fires (iOS `RealtimeChannel.onJoined`,
     * ServicesRealtimeClient.swift:72-74; M5's tree catch-ups).
     */
    public var onJoined: (() -> Unit)? = null

    internal var bindings: List<RealtimePostgresBinding> = emptyList()
    internal var presenceKey: String? = null
    internal var presencePayload: JsonObject? = null
    internal var isJoined = false

    /** Ref of the latest join; frames tagged with an older join are dropped. */
    internal var joinRef: String = ""
    internal var rejoinJob: Job? = null
    internal var rejoinAttempt = 0

    /** key → metas, mirroring Phoenix presence state. */
    internal val presenceState = LinkedHashMap<String, List<JsonObject>>()

    internal val presenceMembers: List<JsonObject> get() = presenceState.values.mapNotNull { it.firstOrNull() }
}

/** A text WebSocket. [send] returns false when the frame can't be queued. */
public interface RealtimeSocket {
    public fun send(text: String): Boolean

    public fun close(code: Int)
}

/** Opens sockets. Callbacks may arrive on any thread; the client moves them to its own dispatcher. */
public fun interface RealtimeSocketFactory {
    public fun open(
        url: String,
        onMessage: (String) -> Unit,
        onFailure: () -> Unit,
    ): RealtimeSocket
}

/**
 * A minimal Supabase Realtime client (Phoenix protocol v1), as iOS has
 * (`ServicesRealtimeClient.swift`; API_CONTRACT §4): filtered
 * postgres_changes, presence, a 25 s heartbeat that detects half-open
 * sockets, reconnect and rejoin with 1–30 s backoff, and per-channel JWT
 * refresh. Confine [scope] to one dispatcher.
 */
public class RealtimeClient(
    private val scope: CoroutineScope,
    private val sockets: RealtimeSocketFactory,
    projectUrl: String,
    apiKey: String,
    /** The current user JWT; realtime checks RLS with it. */
    private val tokenProvider: () -> String?,
) {
    public val socketUrl: String = socketUrl(projectUrl, apiKey)

    /**
     * After a dropped socket's first acknowledged rejoin, or a retried
     * channel join, so the owner can pull what was missed.
     */
    public var onReconnected: (() -> Unit)? = null

    private var socket: RealtimeSocket? = null
    private var socketGeneration = 0
    private val channels = LinkedHashMap<String, RealtimeChannel>()
    private var refCounter = 0
    private var heartbeatJob: Job? = null

    /** Ref of the last heartbeat; still unanswered at the next tick means the socket is dead. */
    private var pendingHeartbeatRef: String? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var manuallyClosed = false

    /** Set when the socket drops; the first acknowledged join afterwards fires [onReconnected]. */
    private var awaitingRejoin = false

    public val isConnected: Boolean get() = socket != null

    // Connect and disconnect

    public fun connect() {
        if (socket != null) return
        manuallyClosed = false
        reconnectJob?.cancel()
        reconnectJob = null
        val generation = ++socketGeneration
        socket =
            sockets.open(
                socketUrl,
                onMessage = { text -> scope.launch { if (generation == socketGeneration) handle(text) } },
                onFailure = { scope.launch { if (generation == socketGeneration) handleSocketFailure() } },
            )
        // The backoff resets only once a join is acknowledged, so a failing server isn't retried every second.
        startHeartbeat()
        channels.values.forEach(::sendJoin)
    }

    public fun disconnect() {
        manuallyClosed = true
        awaitingRejoin = false
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket(GOING_AWAY)
    }

    /** Drops the socket and what's tied to it; channels stay registered so the next [connect] rejoins them. */
    private fun closeSocket(code: Int) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        pendingHeartbeatRef = null
        socket?.close(code)
        socket = null
        socketGeneration++
        channels.values.forEach {
            it.isJoined = false
            it.rejoinJob?.cancel()
            it.rejoinJob = null
        }
    }

    // Channels

    /** The existing channel for [topic], or a newly registered one. */
    public fun channel(topic: String): RealtimeChannel = channels.getOrPut(topic) { RealtimeChannel(topic) }

    /** Joins with these bindings and, optionally, presence. Joining again supersedes the earlier join. */
    public fun join(
        channel: RealtimeChannel,
        postgresChanges: List<RealtimePostgresBinding>,
        presenceKey: String? = null,
        presencePayload: JsonObject? = null,
    ) {
        channel.bindings = postgresChanges
        channel.presenceKey = presenceKey
        channel.presencePayload = presencePayload
        if (socket == null) connect() else sendJoin(channel)
    }

    /** Replaces what this device tracks in a channel's presence (for example "shopping now"). */
    public fun updatePresence(
        channel: RealtimeChannel,
        payload: JsonObject,
    ) {
        channel.presencePayload = payload
        if (channel.isJoined) sendPresenceTrack(channel)
    }

    public fun leave(topic: String) {
        val channel = channels.remove(topic) ?: return
        channel.rejoinJob?.cancel()
        channel.rejoinJob = null
        channel.isJoined = false
        // Sent even while the join is unacknowledged, so the server never keeps it.
        send(frame(topic, "phx_leave", JsonObject(emptyMap()), nextRef()))
        if (channels.isEmpty()) disconnect()
    }

    /** After a token refresh: pushes the new JWT to joined channels and rejoins the rest with it. */
    public fun refreshAccessToken() {
        if (socket == null) return
        val token = tokenProvider() ?: return
        channels.values.forEach { channel ->
            if (channel.isJoined) {
                send(frame(channel.topic, "access_token", buildJsonObject { put("access_token", token) }, nextRef()))
            } else {
                sendJoin(channel)
            }
        }
    }

    // Sending

    private fun sendJoin(channel: RealtimeChannel) {
        channel.rejoinJob?.cancel()
        channel.rejoinJob = null
        channel.isJoined = false
        val ref = nextRef()
        channel.joinRef = ref
        val config =
            buildJsonObject {
                put(
                    "broadcast",
                    buildJsonObject {
                        put("self", false)
                        put("ack", false)
                    },
                )
                channel.presenceKey?.let { key -> put("presence", buildJsonObject { put("key", key) }) }
                put("postgres_changes", JsonArray(channel.bindings.map { it.payload() }))
            }
        val payload =
            buildJsonObject {
                put("config", config)
                tokenProvider()?.let { put("access_token", it) }
            }
        send(frame(channel.topic, "phx_join", payload, ref, joinRef = ref))
    }

    private fun sendPresenceTrack(channel: RealtimeChannel) {
        val tracked = channel.presencePayload ?: return
        val payload =
            buildJsonObject {
                put("type", "presence")
                put("event", "track")
                put("payload", tracked)
            }
        send(frame(channel.topic, "presence", payload, nextRef()))
    }

    private fun send(frame: JsonObject) {
        val current = socket ?: return
        // A non-finite number would make invalid JSON; such a frame is dropped, as on iOS.
        try {
            SupabaseRest.requireFinite(frame)
        } catch (_: SupabaseError.EncodingFailed) {
            return
        }
        if (!current.send(frame.toString())) handleSocketFailure()
    }

    private fun nextRef(): String = (++refCounter).toString()

    // Heartbeat

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        pendingHeartbeatRef = null
        heartbeatJob =
            scope.launch {
                while (true) {
                    delay(HEARTBEAT_INTERVAL)
                    if (pendingHeartbeatRef != null) {
                        // Half-open socket: nothing is arriving, so reconnect and catch up.
                        handleSocketFailure()
                        return@launch
                    }
                    val ref = nextRef()
                    pendingHeartbeatRef = ref
                    send(frame("phoenix", "heartbeat", JsonObject(emptyMap()), ref))
                }
            }
    }

    // Receiving

    private fun handle(text: String) {
        val frame = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        val topic = frame.string("topic") ?: return
        val event = frame.string("event") ?: return
        val payload = frame["payload"] as? JsonObject ?: JsonObject(emptyMap())
        val ref = frame.string("ref")

        if (topic == "phoenix") {
            if (ref != null && ref == pendingHeartbeatRef) pendingHeartbeatRef = null
            return
        }
        val channel = channels[topic] ?: return
        if (!belongsToCurrentJoin(event, ref, frame.string("join_ref"), channel.joinRef)) return

        when (event) {
            "phx_reply" -> {
                // Only the reply to the latest join matters; replies to other pushes are ignored.
                if (ref != channel.joinRef || channel.isJoined) return
                if (payload.string("status") != "ok") {
                    scheduleRejoin(channel)
                    return
                }
                // A rejected or server-closed join left a gap in this channel's stream too.
                val missedChanges = awaitingRejoin || channel.rejoinAttempt > 0
                channel.isJoined = true
                channel.rejoinAttempt = 0
                reconnectAttempt = 0
                sendPresenceTrack(channel)
                if (missedChanges) {
                    awaitingRejoin = false
                    onReconnected?.invoke()
                }
                channel.onJoined?.invoke()
            }
            "postgres_changes" -> {
                val data = payload["data"] as? JsonObject ?: return
                val kind = RealtimePostgresChange.Kind.entries.firstOrNull { it.name == data.string("type") } ?: return
                val table = data.string("table") ?: return
                val change =
                    RealtimePostgresChange(
                        kind,
                        table,
                        data["record"] as? JsonObject ?: JsonObject(emptyMap()),
                        data["old_record"] as? JsonObject ?: JsonObject(emptyMap()),
                    )
                channel.onPostgresChange?.invoke(change)
            }
            "presence_state" -> {
                channel.presenceState.clear()
                channel.presenceState.putAll(parsePresenceState(payload))
                channel.onPresenceChange?.invoke(channel.presenceMembers)
            }
            "presence_diff" -> {
                val joins = parsePresenceState(payload["joins"] as? JsonObject ?: JsonObject(emptyMap()))
                val leaves = parsePresenceState(payload["leaves"] as? JsonObject ?: JsonObject(emptyMap()))
                channel.presenceState.putAll(joins)
                leaves.keys.forEach(channel.presenceState::remove)
                channel.onPresenceChange?.invoke(channel.presenceMembers)
            }
            "phx_error", "phx_close" -> {
                channel.isJoined = false
                scheduleRejoin(channel)
            }
        }
    }

    // Reconnect

    private fun handleSocketFailure() {
        if (manuallyClosed) return
        closeSocket(ABNORMAL_CLOSURE)
        awaitingRejoin = true
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (reconnectJob != null || channels.isEmpty()) return
        val wait = backoffDelay(reconnectAttempt)
        reconnectAttempt = minOf(reconnectAttempt + 1, 64)
        reconnectJob =
            scope.launch {
                delay(wait)
                reconnectJob = null
                // Every channel may have been left while waiting.
                if (!manuallyClosed && channels.isNotEmpty()) connect()
            }
    }

    /** Retries a rejected or server-closed join with the reconnect backoff. */
    private fun scheduleRejoin(channel: RealtimeChannel) {
        if (channel.rejoinJob != null) return
        val wait = backoffDelay(channel.rejoinAttempt)
        channel.rejoinAttempt = minOf(channel.rejoinAttempt + 1, 64)
        channel.rejoinJob =
            scope.launch {
                delay(wait)
                channel.rejoinJob = null
                if (socket != null && channels[channel.topic] === channel) sendJoin(channel)
            }
    }

    public companion object {
        public val HEARTBEAT_INTERVAL: Duration = 25.seconds
        private const val GOING_AWAY = 1001
        private const val ABNORMAL_CLOSURE = 1006

        /** `wss://<project>/realtime/v1/websocket?apikey=<anon>&vsn=1.0.0`. */
        public fun socketUrl(
            projectUrl: String,
            apiKey: String,
        ): String {
            val https =
                projectUrl
                    .toHttpUrl()
                    .newBuilder()
                    .encodedPath("/realtime/v1/websocket")
                    .query(null)
                    .addQueryParameter("apikey", apiKey)
                    .addQueryParameter("vsn", "1.0.0")
                    .build()
                    .toString()
            return "wss" + https.substringAfter(':').let { ":$it" }
        }

        /**
         * Whether a frame belongs to the channel's latest join rather than one
         * it superseded (whose close must not un-join the live channel).
         * Protocol v1 omits `join_ref`, but lifecycle events carry the join's ref in `ref`.
         */
        public fun belongsToCurrentJoin(
            event: String,
            ref: String?,
            joinRef: String?,
            currentJoinRef: String,
        ): Boolean {
            if (joinRef != null) return joinRef == currentJoinRef
            if (ref == null || (event != "phx_close" && event != "phx_error")) return true
            return ref == currentJoinRef
        }

        /** 1, 2, 4, 8, 16, then 30 s for every later attempt. */
        public fun backoffDelay(attempt: Int): Duration = minOf(30.0, 2.0.pow(attempt.coerceAtMost(64))).seconds

        private fun frame(
            topic: String,
            event: String,
            payload: JsonObject,
            ref: String,
            joinRef: String? = null,
        ) = buildJsonObject {
            put("topic", topic)
            put("event", event)
            put("payload", payload)
            put("ref", ref)
            if (joinRef != null) put("join_ref", joinRef)
        }

        /** `{"<key>": {"metas": [{…}]}}` → key → metas. */
        private fun parsePresenceState(raw: JsonObject): Map<String, List<JsonObject>> =
            buildMap {
                raw.forEach { (key, value) ->
                    val metas = ((value as? JsonObject)?.get("metas") as? JsonArray) ?: return@forEach
                    put(key, metas.filterIsInstance<JsonObject>())
                }
            }
    }
}

/** The shared-list channel (iOS `SharedListSyncEngine.openChannel`; API_CONTRACT §4.2, §4.5). */
public object CoopChannel {
    public fun topic(listId: UUID): String = "realtime:coop:${Ids.wire(listId)}"

    /**
     * A plain list's bindings, and its bills' once the server is known to have them ([billsAvailable]; M7 §7.4: a server
     * without the bill tables could refuse the whole join).
     */
    public fun bindings(
        listId: UUID,
        billsAvailable: Boolean = false,
        balancesAvailable: Boolean = false,
    ): List<RealtimePostgresBinding> {
        val id = Ids.wire(listId)
        val list =
            listOf(
                RealtimePostgresBinding("*", "list_items", "list_id=eq.$id"),
                RealtimePostgresBinding("*", "grocery_lists", "id=eq.$id"),
                RealtimePostgresBinding("INSERT", "list_activity", "list_id=eq.$id"),
                RealtimePostgresBinding("*", "list_shares", "list_id=eq.$id"),
            )
        return if (billsAvailable) list + billBindings(listOf(listId), balancesAvailable) else list
    }

    /**
     * The five bill tables a channel adds when bills are available (M7 §7.4; iOS `BillWire.bindings(listIDs:)`,
     * ServicesSharedBills.swift:351-359): one list's `list_id=eq.<id>`, or a trip's lists' `list_id=in.(…)` (lowercase,
     * sorted, once each), since the trip's one channel carries its stops' bills.
     */
    public fun billBindings(
        listIds: List<UUID>,
        balances: Boolean = false,
    ): List<RealtimePostgresBinding> {
        val ids = listIds.map(Ids::wire).toSortedSet().toList()
        if (ids.isEmpty()) return emptyList()
        val filter = if (ids.size == 1) "list_id=eq.${ids[0]}" else "list_id=in.(${ids.joinToString(",")})"
        // With balances (the M8 probe said yes), bill_recurrences too (§8.3).
        return (if (balances) BillRows.ALL_TABLES else BillRows.TABLES).map { RealtimePostgresBinding("*", it, filter) }
    }

    /**
     * The one binding a trip's channel adds when votes are available (M9c §A4.4; iOS `VoteWire.bindings(listIDs:)`,
     * ServicesSharedVotes.swift:107-112): one `list_id` filter over the trip's lists, the same set as the bills'
     * ([billBindings]: lowercase, sorted, once each; `eq.` for one list). Plain lists never bind it (the engine's
     * `treeBindings`).
     */
    public fun voteBindings(listIds: List<UUID>): List<RealtimePostgresBinding> {
        if (listIds.isEmpty()) return emptyList()
        return listOf(RealtimePostgresBinding("*", VoteRows.TABLE, "list_id=${VoteRows.listFilter(listIds)}"))
    }

    /** What this device tracks: `{"name", "shopping", "user_id"?}`. */
    public fun presencePayload(
        name: String,
        shopping: Boolean,
        userId: String?,
    ): JsonObject =
        buildJsonObject {
            put("name", name)
            put("shopping", shopping)
            if (userId != null) put("user_id", userId)
        }

    /** Who's here: every member's `user_id`. */
    public fun onlineUserIds(members: List<JsonObject>): Set<String> = members.mapNotNullTo(HashSet()) { it.string("user_id") }

    /** "Shopping now": other members with `shopping == true`, by name ("Someone" without one). */
    public fun shoppers(
        members: List<JsonObject>,
        myUserId: String?,
    ): List<String> =
        members.mapNotNull { member ->
            val shopping = (member["shopping"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull == "true"
            if (!shopping || member.string("user_id")?.lowercase() == myUserId?.lowercase()) return@mapNotNull null
            member.string("name") ?: "Someone"
        }
}
