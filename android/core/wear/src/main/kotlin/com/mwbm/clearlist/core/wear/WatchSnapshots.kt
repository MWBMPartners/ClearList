package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.common.QuantityFormat
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.math.BigDecimal
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

/**
 * One item as the watch shows it (iOS `WidgetItemSnapshot`, UtilitiesAppGroup.swift:541-563, which the phone sends the
 * Watch in its application context): the emoji a person chose ("" for none), the amount, and whether it's collected.
 */
public data class WatchItemSnapshot(
    val id: String,
    val name: String,
    val emoji: String,
    val quantity: Double,
    val unit: String,
    val isChecked: Boolean,
    val category: String? = null,
    /** A tick waiting for an admin's approval (D40); it shows unticked and counts as left (W12). */
    val isPending: Boolean = false,
    /** What a tap does now: "allowed", "pending" or "refused" (W10); null is a snapshot from before v2 (see [canTick]). */
    val tick: String? = null,
    /** The waiting tick is the person's own. */
    val pendingMine: Boolean? = null,
    /** Who ticked, only for an admin or the ticker (W12). */
    val pendingBy: String? = null,
    val pendingAt: Instant? = null,
    val addedBy: String? = null,
    val assignee: String? = null,
    val assignedToMe: Boolean? = null,
    val dueAt: Instant? = null,
) {
    /** "" for one of something, else "2 kg" (iOS `quantityText`). */
    public fun quantityText(locale: Locale = Locale.getDefault()): String = QuantityFormat.text(quantity, unit, locale)

    /**
     * A tap would do something (W16): the item's `tick` is "allowed", or "pending" on an item not already waiting. A snapshot
     * from before v2 says nothing, and the watch keeps offering the tap there (the list's own `allowsChanges` still gates it).
     */
    val canTick: Boolean get() = tick == null || tick == TICK_ALLOWED || (tick == TICK_PENDING && !isPending)

    /** The next-item rule (W35): unticked, and a tap is offered. */
    val isTickable: Boolean get() = !isChecked && !isPending && (tick == TICK_ALLOWED || tick == TICK_PENDING || tick == null)

    public companion object {
        public const val TICK_ALLOWED: String = "allowed"
        public const val TICK_PENDING: String = "pending"
        public const val TICK_REFUSED: String = "refused"
    }
}

/**
 * A list as the watch shows it (iOS `WidgetListSnapshot`, UtilitiesAppGroup.swift:473-539): the phone's App Group
 * snapshot, which iOS's `WatchConnectivityService` sends the Watch as is. [isReadOnly] is null in a snapshot that
 * doesn't say, which can't be changed from the watch ([allowsChanges]).
 */
public data class WatchListSnapshot(
    val id: String,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    val isPinned: Boolean,
    val budget: Double? = null,
    val estimatedSpend: Double? = null,
    val items: List<WatchItemSnapshot>,
    val accountScope: String? = null,
    val isReadOnly: Boolean? = null,
    /** The group the list is in (iOS `WidgetListSnapshot.groupName`, D40); null outside one, and in older snapshots. */
    val groupName: String? = null,
    val listType: String? = null,
    val isShared: Boolean? = null,
    /** The person may add here (W10); null is "not offered", so no "+". */
    val canAdd: Boolean? = null,
    /** The person reviews ticks here; null hides approvals. */
    val isAdmin: Boolean? = null,
    /** Shared, with "Members' ticks need approval" on. */
    val needsApproval: Boolean? = null,
    /** A project; set only when true. The watch never chooses one by itself. */
    val isProject: Boolean? = null,
) {
    /** The first unticked item a tap would tick, in snapshot order (W35's "next" and "top"); null when none. */
    val nextTickable: WatchItemSnapshot? get() = items.firstOrNull { it.isTickable }

    /** Old snapshots carry no permissions; wait for a fresh phone snapshot (iOS `allowsChanges`). */
    val allowsChanges: Boolean get() = isReadOnly == false

    val checkedCount: Int get() = items.count { it.isChecked }
    val totalCount: Int get() = items.size

    /** What's still to get (iOS `WatchListRow.uncheckedCount`). */
    val uncheckedCount: Int get() = items.count { !it.isChecked }

    /** 0…1, 0 for an empty list. */
    val progress: Double get() = if (totalCount > 0) checkedCount.toDouble() / totalCount else 0.0

    public companion object {
        /**
         * "My list" for the watch (iOS `primary(in:groceryID:writable:)`): the app's grocery list, else the first pinned
         * list, else the first. [writable] skips lists the user can't change.
         */
        public fun primary(
            snapshots: List<WatchListSnapshot>,
            groceryId: String?,
            writable: Boolean = false,
        ): WatchListSnapshot? {
            val candidates = if (writable) snapshots.filter { it.allowsChanges } else snapshots
            val others = candidates.filter { it.isProject != true }
            return candidates.firstOrNull { it.id == groceryId } ?: others.firstOrNull { it.isPinned } ?: others.firstOrNull()
        }

        /** [snapshots] with one item checked or unchecked; null when no listed item changes (iOS `mirroring`). */
        public fun mirroring(
            checked: Boolean,
            itemId: String,
            listId: String,
            snapshots: List<WatchListSnapshot>,
        ): List<WatchListSnapshot>? {
            val list = snapshots.indexOfFirst { it.id == listId }.takeIf { it >= 0 } ?: return null
            val item = snapshots[list].items.indexOfFirst { it.id == itemId }.takeIf { it >= 0 } ?: return null
            val row = snapshots[list].items[item]
            if (row.isChecked == checked) return null
            // A tick that waits for approval shows the clock at once (W12): not ticked, waiting, the person's own.
            val held = checked && row.tick == WatchItemSnapshot.TICK_PENDING
            if (held && row.isPending) return null
            return snapshots.mapIndexed { index, snapshot ->
                if (index != list) {
                    snapshot
                } else {
                    snapshot.copy(
                        items =
                            snapshot.items.mapIndexed { i, r ->
                                when {
                                    i != item -> r
                                    held -> r.copy(isPending = true, pendingMine = true)
                                    else -> r.copy(isChecked = checked)
                                }
                            },
                    )
                }
            }
        }

        /**
         * [snapshots] with waiting ticks approved (ticked, no longer waiting, a tap allowed) or rejected (no longer waiting) on one
         * list; null when no listed item changes (the optimistic half of W18).
         */
        public fun reviewed(
            action: WatchReviewAction,
            itemIds: List<String>,
            listId: String,
            snapshots: List<WatchListSnapshot>,
        ): List<WatchListSnapshot>? {
            val ids = itemIds.map { it.lowercase() }.toSet()
            val list = snapshots.indexOfFirst { it.id.equals(listId, ignoreCase = true) }.takeIf { it >= 0 } ?: return null
            if (snapshots[list].items.none { it.id.lowercase() in ids && it.isPending }) return null
            return snapshots.mapIndexed { index, snapshot ->
                if (index != list) {
                    snapshot
                } else {
                    snapshot.copy(
                        items =
                            snapshot.items.map { row ->
                                if (row.id.lowercase() !in ids || !row.isPending) {
                                    row
                                } else {
                                    row.copy(
                                        isChecked = action == WatchReviewAction.CONFIRM,
                                        isPending = false,
                                        pendingMine = null,
                                        pendingBy = null,
                                        pendingAt = null,
                                        tick = WatchItemSnapshot.TICK_ALLOWED,
                                    )
                                }
                            },
                    )
                }
            }
        }
    }
}

/**
 * The lists' JSON, as iOS's `JSONEncoder` writes `[WidgetListSnapshot]` and its decoder reads it: the same keys, the
 * optional ones left out when absent (`encodeIfPresent`), a non-finite amount written as absent and a non-finite
 * quantity as 1 (iOS's `encode(to:)` overrides), whole numbers without a fraction as Swift writes them. Reading is as
 * strict as Swift's synthesised `Decodable`: a missing or mistyped required key fails the whole array (null), unknown
 * keys are ignored. The phone and the watch update separately, so this is pinned by `WatchSnapshotJsonTest`.
 */
public object WatchSnapshotJson {
    private val json = Json

    public fun encode(lists: List<WatchListSnapshot>): ByteArray = JsonArray(lists.map(::list)).toString().toByteArray(Charsets.UTF_8)

    /** The lists in [bytes], or null when they aren't a valid array of snapshots. */
    public fun decode(bytes: ByteArray): List<WatchListSnapshot>? =
        runCatching {
            val root = json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonArray ?: return null
            root.map { readList(it) ?: return null }
        }.getOrNull()

    internal fun list(list: WatchListSnapshot): JsonObject =
        JsonObject(
            buildMap {
                put("id", JsonPrimitive(list.id))
                put("name", JsonPrimitive(list.name))
                put("emoji", JsonPrimitive(list.emoji))
                put("accentColorHex", JsonPrimitive(list.accentColorHex))
                put("isPinned", JsonPrimitive(list.isPinned))
                list.budget?.takeIf { it.isFinite() }?.let { put("budget", number(it)) }
                list.estimatedSpend?.takeIf { it.isFinite() }?.let { put("estimatedSpend", number(it)) }
                put("items", JsonArray(list.items.map(::item)))
                list.accountScope?.let { put("accountScope", JsonPrimitive(it)) }
                list.isReadOnly?.let { put("isReadOnly", JsonPrimitive(it)) }
                list.groupName?.let { put("groupName", JsonPrimitive(it)) }
                list.listType?.let { put("listType", JsonPrimitive(it)) }
                list.isShared?.let { put("isShared", JsonPrimitive(it)) }
                list.canAdd?.let { put("canAdd", JsonPrimitive(it)) }
                list.isAdmin?.let { put("isAdmin", JsonPrimitive(it)) }
                list.needsApproval?.let { put("needsApproval", JsonPrimitive(it)) }
                list.isProject?.let { put("isProject", JsonPrimitive(it)) }
            },
        )

    private fun item(item: WatchItemSnapshot): JsonObject =
        JsonObject(
            buildMap {
                put("id", JsonPrimitive(item.id))
                put("name", JsonPrimitive(item.name))
                put("emoji", JsonPrimitive(item.emoji))
                put("quantity", number(if (item.quantity.isFinite()) item.quantity else 1.0))
                put("unit", JsonPrimitive(item.unit))
                put("isChecked", JsonPrimitive(item.isChecked))
                item.category?.let { put("category", JsonPrimitive(it)) }
                if (item.isPending) put("isPending", JsonPrimitive(true))
                item.tick?.let { put("tick", JsonPrimitive(it)) }
                if (item.pendingMine == true) put("pendingMine", JsonPrimitive(true))
                item.pendingBy?.let { put("pendingBy", JsonPrimitive(it)) }
                item.pendingAt?.let { put("pendingAt", number(referenceSeconds(it))) }
                item.addedBy?.let { put("addedBy", JsonPrimitive(it)) }
                item.assignee?.let { put("assignee", JsonPrimitive(it)) }
                if (item.assignedToMe == true) put("assignedToMe", JsonPrimitive(true))
                item.dueAt?.let { put("dueAt", number(referenceSeconds(it))) }
            },
        )

    /**
     * As Swift's `JSONEncoder` writes a `Double` below 10^16: 2 for 2.0, 2.5 for 2.5, 1767225600.25 with no exponent
     * (Kotlin would write 1.76722560025E9). Larger ones keep an exponent, as Swift's do.
     */
    @OptIn(ExperimentalSerializationApi::class)
    internal fun number(value: Double): JsonPrimitive =
        when {
            !value.isFinite() || abs(value) >= PLAIN_LIMIT -> JsonPrimitive(value)
            value == Math.rint(value) -> JsonPrimitive(value.toLong())
            else -> JsonUnquotedLiteral(BigDecimal(value.toString()).stripTrailingZeros().toPlainString())
        }

    internal fun readList(element: JsonElement): WatchListSnapshot? {
        val o = element as? JsonObject ?: return null
        val items = o["items"] as? JsonArray ?: return null
        return WatchListSnapshot(
            id = o.string("id") ?: return null,
            name = o.string("name") ?: return null,
            emoji = o.string("emoji") ?: return null,
            accentColorHex = o.string("accentColorHex") ?: return null,
            isPinned = o.boolean("isPinned") ?: return null,
            budget = (o.optional("budget", ::jsonNumber) ?: return null).value,
            estimatedSpend = (o.optional("estimatedSpend", ::jsonNumber) ?: return null).value,
            items = items.map { readItem(it) ?: return null },
            accountScope = (o.optional("accountScope") { it.stringOrNull() } ?: return null).value,
            isReadOnly = (o.optional("isReadOnly", ::jsonBoolean) ?: return null).value,
            groupName = (o.optional("groupName") { it.stringOrNull() } ?: return null).value,
            listType = (o.optional("listType") { it.stringOrNull() } ?: return null).value,
            isShared = (o.optional("isShared", ::jsonBoolean) ?: return null).value,
            canAdd = (o.optional("canAdd", ::jsonBoolean) ?: return null).value,
            isAdmin = (o.optional("isAdmin", ::jsonBoolean) ?: return null).value,
            needsApproval = (o.optional("needsApproval", ::jsonBoolean) ?: return null).value,
            isProject = (o.optional("isProject", ::jsonBoolean) ?: return null).value,
        )
    }

    private fun readItem(element: JsonElement): WatchItemSnapshot? {
        val o = element as? JsonObject ?: return null
        return WatchItemSnapshot(
            id = o.string("id") ?: return null,
            name = o.string("name") ?: return null,
            emoji = o.string("emoji") ?: return null,
            quantity = o["quantity"]?.let(::jsonNumber) ?: return null,
            unit = o.string("unit") ?: return null,
            isChecked = o.boolean("isChecked") ?: return null,
            category = (o.optional("category") { it.stringOrNull() } ?: return null).value,
            isPending = (o.optional("isPending", ::jsonBoolean) ?: return null).value ?: false,
            tick = (o.optional("tick") { it.stringOrNull() } ?: return null).value,
            pendingMine = (o.optional("pendingMine", ::jsonBoolean) ?: return null).value,
            pendingBy = (o.optional("pendingBy") { it.stringOrNull() } ?: return null).value,
            pendingAt = (o.optional("pendingAt", ::jsonNumber) ?: return null).value?.let(::fromReferenceSeconds),
            addedBy = (o.optional("addedBy") { it.stringOrNull() } ?: return null).value,
            assignee = (o.optional("assignee") { it.stringOrNull() } ?: return null).value,
            assignedToMe = (o.optional("assignedToMe", ::jsonBoolean) ?: return null).value,
            dueAt = (o.optional("dueAt", ::jsonNumber) ?: return null).value?.let(::fromReferenceSeconds),
        )
    }

    /** From here Swift writes an exponent ("1e+16"). */
    private const val PLAIN_LIMIT = 1e16
}

/** A string, not a number or boolean written as one. */
internal fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.string(key: String): String? = get(key)?.stringOrNull()

internal fun JsonObject.boolean(key: String): Boolean? = get(key)?.let(::jsonBoolean)

/** A JSON number (not a string holding one). */
internal fun jsonNumber(element: JsonElement): Double? = (element as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

/** A JSON `true` or `false` (not a string holding one). */
internal fun jsonBoolean(element: JsonElement): Boolean? = (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/**
 * An optional key read as Swift's `decodeIfPresent`: absent or null is `Optional(null)`; present, it must have the type
 * [read] expects, or the whole read fails (null).
 */
internal inline fun <T : Any> JsonObject.optional(
    key: String,
    read: (JsonElement) -> T?,
): Optional<T>? {
    val value = get(key)
    if (value == null || value is JsonNull) return Optional(null)
    return read(value)?.let { Optional(it) }
}

/** A present-or-absent value, so "absent" and "unreadable" stay apart. */
@JvmInline
internal value class Optional<out T>(
    val value: T?,
)

/** Seconds between 1970 and Swift's reference date (2001-01-01), which a plain `JSONEncoder` writes a `Date` against. */
internal const val REFERENCE_OFFSET_SECONDS: Long = 978_307_200L

internal fun referenceSeconds(instant: Instant): Double = WatchMessage.seconds(instant) - REFERENCE_OFFSET_SECONDS

internal fun fromReferenceSeconds(seconds: Double): Instant? = WatchMessage.instant(seconds + REFERENCE_OFFSET_SECONDS)
