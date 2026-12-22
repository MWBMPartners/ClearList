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
 * from (`source`) are never sent, and a value arriving from the server keeps this device's own. A row for a shared list
 * carries less still: only what a preview shows (§19.2). The cases both phones run: ItemFactsWireVectors.json.
 */
public object ItemFactsWire {
    /** The column's CHECK, counted as Postgres writes it: a space after each comma and colon. */
    private const val MAX_BYTES = 16_384

    /**
     * What a row only its owner reads gets (the personal backup): the same text whoever wrote it, without `source` or a
     * taken place. Null for none, for something that isn't a `facts` object, for one too big to send (never cut), and while
     * the server has no column.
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

    /**
     * What everyone on a shared list gets: [shared], and of that only what a preview shows. No quote, nothing of the
     * camera's position, no key this version doesn't know. A newer version's value can't be told apart, so it travels as
     * it is.
     */
    public fun forList(text: String?): String? {
        val sent = shared(text) ?: return null
        val value = parse(sent)?.takeIf(::isCurrent) ?: return sent
        val out = only(value, listOf("v", "type", "look", "summary")).toMutableMap()
        (value["concepts"] as? JsonArray)
            ?.filter { (it as? JsonPrimitive)?.isString == true }
            ?.takeIf { it.isNotEmpty() }
            ?.let { out["concepts"] = JsonArray(it) }
        (value["status"] as? JsonObject)?.let { out["status"] = only(it, listOf("value", "basis")) }
        val rows: List<Pair<String, (JsonObject) -> JsonObject?>> =
            listOf("fields" to ::field, "dates" to ::date, "places" to ::place, "links" to ::link)
        for ((list, row) in rows) {
            val kept = (value[list] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(row) }.orEmpty()
            if (kept.isNotEmpty()) out[list] = JsonArray(kept)
        }
        return bounded(JsonObject(out))
    }

    private val WHEN = listOf("start", "end", "time", "endTime", "zone", "exact")

    private fun field(row: JsonObject): JsonObject? {
        val kind = word(row, "kind").orEmpty()
        val values =
            when (kind) {
                "text", "place", "choice" -> listOf("text")
                "number" -> listOf("number", "unit")
                "money" -> listOf("minor", "currency", "per")
                "flag" -> listOf("flag")
                "date" -> WHEN
                "link" -> listOf("url")
                else -> emptyList()
            }
        val out = only(row, listOf("id", "label", "kind", "basis") + values).toMutableMap()
        if (kind == "date") repeats(row)?.let { out["repeats"] = it }
        if (values.isNotEmpty() && values.first() in out) return JsonObject(out)
        // A value that can't be read is seen as its own words, so those are what is shared.
        val said = word(row, "said") ?: return null
        return JsonObject(only(row, listOf("id", "label", "basis")) + ("kind" to JsonPrimitive("text")) + ("text" to JsonPrimitive(said)))
    }

    private fun date(row: JsonObject): JsonObject {
        val out = only(row, listOf("id", "role", "basis") + WHEN)
        return repeats(row)?.let { JsonObject(out + ("repeats" to it)) } ?: out
    }

    private fun place(row: JsonObject): JsonObject? =
        row
            .takeIf { word(it, "role") in listOf("shows", "event") }
            ?.let { only(it, listOf("id", "role", "name", "address", "lat", "lon", "maps", "basis")) }

    private fun link(row: JsonObject): JsonObject = only(row, listOf("id", "url", "from"))

    private fun repeats(row: JsonObject): JsonObject? = (row["repeats"] as? JsonObject)?.let { only(it, listOf("every", "unit")) }

    /** The named keys, each only when it holds one value: nothing can hide inside one. */
    private fun only(
        row: JsonObject,
        keys: List<String>,
    ): JsonObject = JsonObject(keys.mapNotNull { key -> (row[key] as? JsonPrimitive)?.let { key to it } }.toMap())

    private fun word(
        row: JsonElement,
        key: String,
    ): String? = ((row as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * The server's value with what this device keeps to itself put back: `source`, taken places, and for each row the list
     * left as it was, this device's quotes and other unsent keys.
     */
    public fun keepingLocal(
        incoming: String,
        local: String?,
    ): String {
        val mine = parse(local) ?: return incoming
        val server = parse(incoming) ?: return incoming
        val result = server.toMutableMap()
        mine["source"]?.let { result["source"] = it }
        val sent = if (isCurrent(mine) && isCurrent(server)) parse(forList(local)) else null
        if (sent != null) {
            for ((key, value) in mine) if (key !in KNOWN && key !in result) result[key] = value
            val status = mine["status"]
            if (status != null && sent["status"] != null && sent["status"] == result["status"]) result["status"] = status
        }
        for (list in listOf("fields", "dates", "places", "links")) {
            val rows = (result[list] as? JsonArray).orEmpty().toMutableList()
            val own = (mine[list] as? JsonArray).orEmpty()
            val sentIds = mutableSetOf<String>()
            for (row in (sent?.get(list) as? JsonArray).orEmpty()) {
                val id = word(row, "id") ?: continue
                sentIds.add(id)
                val index = rows.indexOf(row)
                val kept = own.firstOrNull { word(it, "id") == id }
                if (index >= 0 && kept != null) rows[index] = kept
            }
            val taken = rows.mapNotNull { word(it, "id") }.toSet()
            // Never sent, so nobody else can have removed it.
            rows +=
                own.filter { row ->
                    if (list == "places" && isTaken(row)) return@filter true
                    val id = word(row, "id")
                    sent != null && id != null && id !in sentIds && id !in taken
                }
            if (rows.isNotEmpty()) result[list] = JsonArray(rows)
        }
        return JsonObject(result).toString()
    }

    private val KNOWN =
        setOf("v", "type", "look", "concepts", "summary", "fields", "dates", "places", "links", "status", "source")

    private fun isCurrent(value: JsonObject): Boolean = (value["v"] as? JsonPrimitive)?.content?.toDoubleOrNull() == 1.0

    /** The request body's value: a JSON object, not its text. */
    public fun column(text: String): JsonElement = parse(text) ?: JsonNull

    /** A shared list row's value as [forList] writes it. */
    public fun text(remote: JsonElement?): String? = (remote as? JsonObject)?.let { forList(it.toString()) }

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
