package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import java.math.BigDecimal

/**
 * Whether the server is known to have `list_items.facts` and `grocery_lists.purpose` (20270101100000; API_CONTRACT §19.3:
 * send neither until it does). False until a row carries one of them or `inbox_state_v2` says `universal`; the sync engine
 * keeps it. While false neither column is named in anything sent, and what this device holds stays as it is.
 */
public object UniversalColumns {
    @Volatile
    public var live: Boolean = false

    public fun seen() {
        live = true
    }
}

/**
 * `list_items.facts` as it is kept and sent (ClearList V2 A12; API_CONTRACT §19; iOS `ItemFactsWire`,
 * UtilitiesItemFactsWire.swift:13-77). Storage only: it reads nothing inside the value but what must stay on the phone, so a
 * value of a newer version travels unchanged. Where a photo was taken (`places` with role `taken`) and which capture it came
 * from (`source`) are never sent, and a value arriving from the server keeps this device's own.
 */
public object ItemFactsWire {
    /** The column's CHECK, counted as Postgres writes it: a space after each comma and colon. */
    private const val MAX_BYTES = 16_384

    /**
     * What the server gets: the same text whoever wrote it, without `source` or a taken place. Null for none, for something
     * that isn't a `facts` object, for one too big to send (never cut), and while the server has no column.
     */
    public fun shared(text: String?): String? {
        if (!UniversalColumns.live) return null
        val value = parse(text) ?: return null
        val kept = value.toMutableMap()
        kept.remove("source")
        (value["places"] as? JsonArray)?.let { places ->
            val others = places.filterNot(::isTaken)
            if (others.isEmpty()) kept.remove("places") else kept["places"] = JsonArray(others)
        }
        return bounded(JsonObject(kept))
    }

    /** The server's value with this device's `source` and taken places put back. */
    public fun keepingLocal(
        incoming: String,
        local: String?,
    ): String {
        val mine = parse(local) ?: return incoming
        val result = parse(incoming)?.toMutableMap() ?: return incoming
        mine["source"]?.let { result["source"] = it }
        val taken = (mine["places"] as? JsonArray)?.filter(::isTaken).orEmpty()
        if (taken.isNotEmpty()) result["places"] = JsonArray((result["places"] as? JsonArray).orEmpty() + taken)
        return JsonObject(result).toString()
    }

    /** The request body's value: a JSON object, not its text. */
    public fun column(text: String): JsonElement = parse(text) ?: JsonNull

    /** A row's value as [shared] writes it. */
    public fun text(remote: JsonElement?): String? = (remote as? JsonObject)?.let { shared(it.toString()) }

    private fun isTaken(place: JsonElement): Boolean = ((place as? JsonObject)?.get("role") as? JsonPrimitive)?.content == "taken"

    private fun parse(text: String?): JsonObject? {
        if (text.isNullOrEmpty() || text.toByteArray().size > MAX_BYTES * 4) return null
        val value = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        val version = value["v"] as? JsonPrimitive ?: return null
        return value.takeIf { !version.isString && version.content.toDoubleOrNull() != null }
    }

    private fun bounded(value: JsonObject): String? {
        var separators = 0

        fun written(element: JsonElement): JsonElement =
            when (element) {
                is JsonArray -> {
                    separators += maxOf(0, element.size - 1)
                    JsonArray(element.map(::written))
                }
                is JsonObject -> {
                    separators += maxOf(0, element.size * 2 - 1)
                    JsonObject(element.entries.sortedBy { it.key }.associate { it.key to written(it.value) })
                }
                is JsonPrimitive -> number(element)
            }
        val text = written(value).toString()
        return text.takeIf { it.toByteArray().size + separators <= MAX_BYTES }
    }

    /** "24.50", "2.45e1" and 24.5 are one number to the server, which writes it its own way. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun number(value: JsonPrimitive): JsonPrimitive {
        if (value.isString || value is JsonNull) return value
        val number = value.content.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return value
        val plain =
            if (number == Math.rint(number) && Math.abs(number) < 9e15) {
                number.toLong().toString()
            } else {
                BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()
            }
        return JsonUnquotedLiteral(plain)
    }

    /** A list's purpose as it is sent: cut at the server's limit; null for none, and while the server has no column. */
    public fun purpose(text: String?): String? =
        text?.takeIf { UniversalColumns.live }?.let { ServerBounds.text(it, ServerBounds.PURPOSE_LENGTH) }
}
