package com.mwbm.clearlist.core.wear

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.util.UUID

/** Bytes kept on the device: a file written whole (`AtomicFile` on Android). */
public interface BlobStore {
    /** What was last written, or null for nothing yet. */
    public fun read(): ByteArray?

    /** Replaces what is stored, all at once. */
    public fun write(bytes: ByteArray)
}

/** In memory: tests and previews. */
public class InMemoryBlobStore(
    private var bytes: ByteArray? = null,
) : BlobStore {
    /** How many times it was written (an unchanged transaction mustn't write). */
    public var writes: Int = 0
        private set

    override fun read(): ByteArray? = bytes?.copyOf()

    override fun write(bytes: ByteArray) {
        this.bytes = bytes.copyOf()
        writes++
    }
}

/** Why a watch change couldn't be queued or read, in iOS's words (`AppGroupInboxError`, UtilitiesAppGroup.swift:344-355). */
public enum class WatchInboxError(
    public val message: String,
) {
    UNAVAILABLE("Open Clearlist before adding changes from another app."),
    ACCOUNT_CHANGED("Your Clearlist account changed. Reopen this action and try again."),
    READ_ONLY("This list is read-only. Open Clearlist to refresh your access."),
    CORRUPT("Clearlist could not read its pending changes. The saved inbox has been preserved."),
    UNSUPPORTED_VERSION("Update Clearlist to read these pending changes."),
}

public class WatchInboxException(
    public val error: WatchInboxError,
) : Exception(error.message)

/** One queued tick and the operation id the phone knows it by (iOS `InboxEntry<ToggleQueueItem>`). */
public data class QueuedToggle(
    val id: UUID,
    val accountScope: String,
    val toggle: WatchToggle,
)

/**
 * The watch's ticks waiting for the phone (iOS `AppGroupInbox` as the Watch uses it for its toggles,
 * UtilitiesAppGroup.swift:357-571): durable, per account, in the order they were made. Each tick gets this watch's
 * source id and the next sequence number in the same write that queues it ([enqueueOrderedToggle]), so neither the
 * clock nor a late delivery can reverse two ticks; the phone applies a tick only if its sequence is newer than the last
 * it took from this watch. Ticks are removed only when the phone says it has them ([acknowledge]), by id, so one queued
 * after a read is never lost to that read's acknowledgement; a redelivery keeps its id, which the phone recognises.
 *
 * Every transaction reads the stored state and writes it back only if it changed. Unreadable state fails closed
 * ([WatchInboxError.CORRUPT]) and is never overwritten. Thread-safe.
 */
public class WatchOutbox(
    private val storage: BlobStore,
    private val newId: () -> UUID = UUID::randomUUID,
) {
    private data class Operation(
        val id: UUID,
        val accountScope: String,
        val kind: String,
        val toggle: WatchToggle,
    )

    private data class State(
        val version: Int = 1,
        val activeScope: String? = null,
        val operations: List<Operation> = emptyList(),
        val toggleSourceId: String? = null,
        val lastToggleSequence: Long? = null,
    )

    public fun activate(scope: String): Unit = access { it.copy(activeScope = scope) to Unit }

    public fun deactivate(): Unit = access { it.copy(activeScope = null) to Unit }

    /** The account the queue is for now; [WatchInboxError.UNAVAILABLE] when none. */
    public fun activeScope(): String = read { state -> state.activeScope ?: throw WatchInboxException(WatchInboxError.UNAVAILABLE) }

    /**
     * Queues [toggle] for [scope], with this watch's source and the next sequence, after giving any queued tick that has
     * none its own first (iOS `enqueueOrderedToggle`).
     */
    public fun enqueueOrderedToggle(
        toggle: WatchToggle,
        scope: String,
    ): Unit =
        access { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            if (state.operations.size >= MAX_QUEUED_OPERATIONS) throw WatchInboxException(WatchInboxError.UNAVAILABLE)
            val ordered = orderPending(state, scope)
            val (next, assigned) = assignOrder(toggle, ordered)
            next.copy(operations = next.operations + Operation(newId(), scope, TOGGLE, assigned)) to Unit
        }

    /** The queued ticks for [scope] in order, each given a source and sequence if it had none (iOS `orderedToggles`). */
    public fun orderedToggles(scope: String): List<QueuedToggle> =
        access { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            val ordered = orderPending(state, scope)
            ordered to ordered.toggles(scope)
        }

    /** The queued ticks for [scope] as stored (iOS `read`/`readToggleQueue`). */
    public fun toggles(scope: String): List<QueuedToggle> =
        read { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            state.toggles(scope)
        }

    /** Removes the ticks named by [ids] for [scope], and only those (iOS `acknowledge`/`clearToggleQueue`). */
    public fun acknowledge(
        ids: Set<UUID>,
        scope: String,
    ): Unit =
        access { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            state.copy(operations = state.operations.filterNot { it.kind == TOGGLE && it.accountScope == scope && it.id in ids }) to Unit
        }

    /**
     * Drops the ticks queued for any account but [scope] and says how many (iOS `discardOperations`): once the phone has
     * moved to another account, ticks for the old one can never be accepted.
     */
    public fun discardToggles(exceptScope: String): Int =
        access { state ->
            val kept = state.operations.filterNot { it.kind == TOGGLE && it.accountScope != exceptScope }
            state.copy(operations = kept) to state.operations.size - kept.size
        }

    private fun State.toggles(scope: String): List<QueuedToggle> =
        operations.filter { it.kind == TOGGLE && it.accountScope == scope }.map { QueuedToggle(it.id, it.accountScope, it.toggle) }

    private fun orderPending(
        state: State,
        scope: String,
    ): State {
        var current = state
        val operations =
            state.operations.map { operation ->
                if (operation.kind != TOGGLE || operation.accountScope != scope) return@map operation
                if (operation.toggle.sourceId != null && operation.toggle.sourceSequence != null) return@map operation
                val (next, ordered) = assignOrder(operation.toggle, current)
                current = next
                operation.copy(toggle = ordered)
            }
        return current.copy(operations = operations)
    }

    private fun assignOrder(
        toggle: WatchToggle,
        state: State,
    ): Pair<State, WatchToggle> {
        val previous = state.lastToggleSequence ?: 0
        if (previous >= Long.MAX_VALUE) throw WatchInboxException(WatchInboxError.CORRUPT)
        val source = state.toggleSourceId ?: WatchMessage.uuidString(newId())
        val sequence = previous + 1
        return state.copy(toggleSourceId = source, lastToggleSequence = sequence) to
            toggle.copy(sourceId = source, sourceSequence = sequence)
    }

    private fun <T> read(action: (State) -> T): T = synchronized(this) { action(load().first) }

    /** One transaction: the state as stored, changed by [action], written back only if it changed. */
    private fun <T> access(action: (State) -> Pair<State, T>): T =
        synchronized(this) {
            val (state, stored) = load()
            val (next, result) = action(state)
            val bytes = encode(next)
            if (stored == null || !(bytes contentEquals stored)) storage.write(bytes)
            result
        }

    private fun load(): Pair<State, ByteArray?> {
        val stored = storage.read() ?: return State() to null
        val state = decode(stored) ?: throw WatchInboxException(WatchInboxError.CORRUPT)
        if (state.version != 1) throw WatchInboxException(WatchInboxError.UNSUPPORTED_VERSION)
        return state to stored
    }

    // The stored form (this watch only; never sent): a JSON object with sorted keys, so equal states are equal bytes.

    private fun encode(state: State): ByteArray =
        JsonObject(
            sortedMapOf<String, JsonElement>().apply {
                put("version", JsonPrimitive(state.version))
                state.activeScope?.let { put("activeScope", JsonPrimitive(it)) }
                put("operations", JsonArray(state.operations.map(::operation)))
                state.toggleSourceId?.let { put("toggleSourceID", JsonPrimitive(it)) }
                state.lastToggleSequence?.let { put("lastToggleSequence", JsonPrimitive(it)) }
            },
        ).toString().toByteArray(Charsets.UTF_8)

    private fun operation(operation: Operation): JsonObject =
        JsonObject(
            sortedMapOf<String, JsonElement>(
                "id" to JsonPrimitive(WatchMessage.uuidString(operation.id)),
                "accountScope" to JsonPrimitive(operation.accountScope),
                "kind" to JsonPrimitive(operation.kind),
                "payload" to
                    JsonObject(
                        sortedMapOf<String, JsonElement>().apply {
                            put("listID", JsonPrimitive(operation.toggle.listId))
                            put("itemID", JsonPrimitive(operation.toggle.itemId))
                            put("targetChecked", JsonPrimitive(operation.toggle.targetChecked))
                            put("requestedAt", WatchSnapshotJson.number(WatchMessage.seconds(operation.toggle.requestedAt)))
                            operation.toggle.sourceId?.let { put("sourceID", JsonPrimitive(it)) }
                            operation.toggle.sourceSequence?.let { put("sourceSequence", JsonPrimitive(it)) }
                        },
                    ),
            ),
        )

    private fun decode(bytes: ByteArray): State? =
        runCatching {
            val o = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return null
            State(
                version = (o["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null,
                activeScope = (o.optional("activeScope") { it.stringOrNull() } ?: return null).value,
                operations = (o["operations"] as? JsonArray ?: return null).map { readOperation(it) ?: return null },
                toggleSourceId = (o.optional("toggleSourceID") { it.stringOrNull() } ?: return null).value,
                lastToggleSequence = (o.optional("lastToggleSequence") { (it as? JsonPrimitive)?.longOrNull } ?: return null).value,
            )
        }.getOrNull()

    private fun readOperation(element: JsonElement): Operation? {
        val o = element as? JsonObject ?: return null
        val payload = o["payload"] as? JsonObject ?: return null
        val seconds = payload["requestedAt"]?.let(::jsonNumber) ?: return null
        return Operation(
            id = o.string("id")?.let(WatchMessage::parseUuid) ?: return null,
            accountScope = o.string("accountScope") ?: return null,
            kind = o.string("kind") ?: return null,
            toggle =
                WatchToggle(
                    listId = payload.string("listID") ?: return null,
                    itemId = payload.string("itemID") ?: return null,
                    targetChecked = payload.boolean("targetChecked") ?: return null,
                    requestedAt = WatchMessage.instant(seconds) ?: return null,
                    sourceId = payload.string("sourceID"),
                    sourceSequence = (payload["sourceSequence"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull,
                ),
        )
    }

    public companion object {
        /** The only kind the watch queues (iOS `toggleQueueKey`). */
        internal const val TOGGLE: String = "clearlist.toggleQueue"

        /** At most this many queued (iOS `maxQueuedOperations`). */
        public const val MAX_QUEUED_OPERATIONS: Int = 5_000
    }
}
