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
) {
    /** "" for one of something, else "2 kg" (iOS `quantityText`). */
    public fun quantityText(locale: Locale = Locale.getDefault()): String = QuantityFormat.text(quantity, unit, locale)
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
) {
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
            return candidates.firstOrNull { it.id == groceryId } ?: candidates.firstOrNull { it.isPinned } ?: candidates.firstOrNull()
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
            if (snapshots[list].items[item].isChecked == checked) return null
            return snapshots.mapIndexed { index, snapshot ->
                if (index != list) {
                    snapshot
                } else {
                    snapshot.copy(items = snapshot.items.mapIndexed { i, row -> if (i == item) row.copy(isChecked = checked) else row })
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
