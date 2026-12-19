package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.common.LocalizedError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.util.UUID

/** Bytes kept on the device: a file written whole (`AtomicFile` on Android). */
public interface BlobStore {
    /** What was last written, or null for nothing yet. */
    public fun read(): ByteArray?

    /** Replaces what is stored, all at once. */
    public fun write(bytes: ByteArray)
}

/** Why a watch change couldn't be queued or read, in iOS's words (`AppGroupInboxError`, UtilitiesAppGroup.swift:703-714). */
public enum class WatchInboxError(
    public val message: String,
) {
    UNAVAILABLE("Open ClearList before adding changes from another app."),
    ACCOUNT_CHANGED("Your ClearList account changed. Reopen this action and try again."),
    READ_ONLY("This list is read-only. Open ClearList to refresh your access."),
    CORRUPT("ClearList could not read its pending changes. The saved inbox has been preserved."),
    UNSUPPORTED_VERSION("Update ClearList to read these pending changes."),
}

public class WatchInboxException(
    public val error: WatchInboxError,
) : Exception(error.message),
    LocalizedError

/** One queued tick and the operation id the phone knows it by (iOS `InboxEntry<ToggleQueueItem>`). */
public data class QueuedToggle(
    val id: UUID,
    val accountScope: String,
    val toggle: WatchToggle,
)

/**
 * One change waiting for the phone (docs/widgets/DESIGN.md W39, iOS's three inbox kinds): a tick, an add or a review, each
 * with the operation id the phone knows it by.
 */
public sealed interface OutboxEntry {
    public val id: UUID
    public val accountScope: String

    public data class Toggle(
        override val id: UUID,
        override val accountScope: String,
        val toggle: WatchToggle,
    ) : OutboxEntry

    public data class Add(
        override val id: UUID,
        override val accountScope: String,
        val listId: String,
        val text: String,
        val requestedAt: Instant,
    ) : OutboxEntry

    public data class Review(
        override val id: UUID,
        override val accountScope: String,
        val listId: String,
        val itemIds: List<String>,
        val action: WatchReviewAction,
        val requestedAt: Instant,
    ) : OutboxEntry
}

/**
 * The watch's changes waiting for the phone (iOS `AppGroupInbox` as the Watch uses it for its toggles,
 * UtilitiesAppGroup.swift:716-930): durable, per account, in the order they were made. Each tick gets this watch's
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
    private data class State(
        val version: Int = 1,
        val activeScope: String? = null,
        val operations: List<OutboxEntry> = emptyList(),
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
            next.copy(operations = next.operations + OutboxEntry.Toggle(newId(), scope, assigned)) to Unit
        }

    /** Queues [text] to add to [listId] for [scope]. */
    public fun enqueueAdd(
        listId: String,
        text: String,
        scope: String,
        requestedAt: Instant,
    ): UUID =
        access { state ->
            checkRoom(state, scope)
            val id = newId()
            state.copy(operations = state.operations + OutboxEntry.Add(id, scope, listId, text, requestedAt)) to id
        }

    /** Queues a review of [itemIds] on [listId] for [scope]. */
    public fun enqueueReview(
        listId: String,
        itemIds: List<String>,
        action: WatchReviewAction,
        scope: String,
        requestedAt: Instant,
    ): UUID =
        access { state ->
            checkRoom(state, scope)
            val id = newId()
            state.copy(operations = state.operations + OutboxEntry.Review(id, scope, listId, itemIds, action, requestedAt)) to id
        }

    /** Everything queued for [scope], in the order made, ticks with their source and sequence. */
    public fun orderedEntries(scope: String): List<OutboxEntry> =
        access { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            val ordered = orderPending(state, scope)
            ordered to ordered.operations.filter { it.accountScope == scope }
        }

    /** The queued adds and reviews for [scope] as stored. */
    public fun entries(scope: String): List<OutboxEntry> =
        read { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            state.operations.filter { it.accountScope == scope }
        }

    /** Drops the entries named by [ids] for [scope] whatever their kind (a review the phone refused). */
    public fun remove(
        ids: Set<UUID>,
        scope: String,
    ): Unit = acknowledge(ids, scope)

    private fun checkRoom(
        state: State,
        scope: String,
    ) {
        if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
        if (state.operations.size >= MAX_QUEUED_OPERATIONS) throw WatchInboxException(WatchInboxError.UNAVAILABLE)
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

    /** Removes the entries named by [ids] for [scope], and only those (iOS `acknowledge`/`clearToggleQueue`). */
    public fun acknowledge(
        ids: Set<UUID>,
        scope: String,
    ): Unit =
        access { state ->
            if (state.activeScope != scope) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
            state.copy(operations = state.operations.filterNot { it.accountScope == scope && it.id in ids }) to Unit
        }

    /**
     * Drops the ticks queued for any account but [scope] and says how many (iOS `discardOperations`): once the phone has
     * moved to another account, ticks for the old one can never be accepted.
     */
    public fun discardToggles(exceptScope: String): Int =
        access { state ->
            val kept = state.operations.filter { it.accountScope == exceptScope }
            state.copy(operations = kept) to state.operations.size - kept.size
        }

    private fun State.toggles(scope: String): List<QueuedToggle> =
        operations
            .filterIsInstance<OutboxEntry.Toggle>()
            .filter {
                it.accountScope == scope
            }.map { QueuedToggle(it.id, it.accountScope, it.toggle) }

    private fun orderPending(
        state: State,
        scope: String,
    ): State {
        var current = state
        val operations =
            state.operations.map { operation ->
                if (operation !is OutboxEntry.Toggle || operation.accountScope != scope) return@map operation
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

    private fun operation(operation: OutboxEntry): JsonObject =
        JsonObject(
            sortedMapOf<String, JsonElement>(
                "id" to JsonPrimitive(WatchMessage.uuidString(operation.id)),
                "accountScope" to JsonPrimitive(operation.accountScope),
                "kind" to
                    JsonPrimitive(
                        when (operation) {
                            is OutboxEntry.Toggle -> TOGGLE
                            is OutboxEntry.Add -> ADD
                            is OutboxEntry.Review -> REVIEW
                        },
                    ),
                "payload" to
                    JsonObject(
                        sortedMapOf<String, JsonElement>().apply {
                            when (operation) {
                                is OutboxEntry.Toggle -> {
                                    put("listID", JsonPrimitive(operation.toggle.listId))
                                    put("itemID", JsonPrimitive(operation.toggle.itemId))
                                    put("targetChecked", JsonPrimitive(operation.toggle.targetChecked))
                                    put("requestedAt", WatchSnapshotJson.number(WatchMessage.seconds(operation.toggle.requestedAt)))
                                    operation.toggle.sourceId?.let { put("sourceID", JsonPrimitive(it)) }
                                    operation.toggle.sourceSequence?.let { put("sourceSequence", JsonPrimitive(it)) }
                                }
                                is OutboxEntry.Add -> {
                                    put("listID", JsonPrimitive(operation.listId))
                                    put("text", JsonPrimitive(operation.text))
                                    put("requestedAt", WatchSnapshotJson.number(WatchMessage.seconds(operation.requestedAt)))
                                }
                                is OutboxEntry.Review -> {
                                    put("listID", JsonPrimitive(operation.listId))
                                    put("itemIDs", JsonArray(operation.itemIds.map(::JsonPrimitive)))
                                    put("action", JsonPrimitive(operation.action.raw))
                                    put("requestedAt", WatchSnapshotJson.number(WatchMessage.seconds(operation.requestedAt)))
                                }
                            }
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

    private fun readOperation(element: JsonElement): OutboxEntry? {
        val o = element as? JsonObject ?: return null
        val payload = o["payload"] as? JsonObject ?: return null
        val seconds = payload["requestedAt"]?.let(::jsonNumber) ?: return null
        val id = o.string("id")?.let(WatchMessage::parseUuid) ?: return null
        val scope = o.string("accountScope") ?: return null
        val at = WatchMessage.instant(seconds) ?: return null
        return when (o.string("kind")) {
            TOGGLE ->
                OutboxEntry.Toggle(
                    id,
                    scope,
                    WatchToggle(
                        listId = payload.string("listID") ?: return null,
                        itemId = payload.string("itemID") ?: return null,
                        targetChecked = payload.boolean("targetChecked") ?: return null,
                        requestedAt = at,
                        sourceId = payload.string("sourceID"),
                        sourceSequence = (payload["sourceSequence"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull,
                    ),
                )
            ADD -> OutboxEntry.Add(id, scope, payload.string("listID") ?: return null, payload.string("text") ?: return null, at)
            REVIEW ->
                OutboxEntry.Review(
                    id,
                    scope,
                    payload.string("listID") ?: return null,
                    (payload["itemIDs"] as? JsonArray ?: return null).map { it.stringOrNull() ?: return null },
                    WatchReviewAction.fromRaw(payload.string("action")) ?: return null,
                    at,
                )
            else -> null
        }
    }

    public companion object {
        /** The kinds the watch queues (iOS `toggleQueueKey`, `clearlist.watchAddQueue`, `clearlist.watchReviewQueue`). */
        internal const val TOGGLE: String = "clearlist.toggleQueue"
        internal const val ADD: String = "clearlist.watchAddQueue"
        internal const val REVIEW: String = "clearlist.watchReviewQueue"

        /** At most this many queued (iOS `maxQueuedOperations`). */
        public const val MAX_QUEUED_OPERATIONS: Int = 5_000
    }
}
