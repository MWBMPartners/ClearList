package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/ItemFactsVectors.json through [ItemFacts]; UniversalAnswers.swift answers the same way. */
class ItemFactsVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("ItemFactsVectors.json", 100, ::answer)
    }

    internal fun answer(o: JsonObject): JsonObject =
        when (val read = ItemFacts.read(o.text("text") ?: o["facts"]?.toString())) {
            ItemFacts.Reading.None -> json("reading" to "none")
            ItemFacts.Reading.Newer -> json("reading" to "newer")
            ItemFacts.Reading.Damaged -> json("reading" to "damaged")
            is ItemFacts.Reading.Facts -> answer(o, read.facts)
        }

    private fun answer(
        o: JsonObject,
        read: ItemFacts,
    ): JsonObject {
        var facts = read
        val refused = mutableListOf<Int>()
        o.objects("you").forEachIndexed { index, op ->
            val next = apply(op, facts)
            if (next == null) refused.add(index) else facts = next
        }
        val merge = UniversalVectors.facts(o["merge"])?.let(facts::merge)
        if (merge != null) facts = merge.facts
        val stored = facts.stored
        val search = facts.searchText
        return json(
            "reading" to "facts",
            "text" to stored,
            "facts" to stored?.let(Json::parseToJsonElement),
            "empty" to facts.isEmpty,
            "refused" to refused.ifEmpty { null },
            "changes" to merge?.let { UniversalVectors.encode(it.changes) },
            "shown" to facts.fields.mapNotNull { ItemFacts.shown(it) }.map { UniversalVectors.encode(it) },
            "others" to
                facts.fields
                    .mapNotNull { ItemFacts.other(it) }
                    .mapNotNull { ItemFacts.shown(it) }
                    .map { UniversalVectors.encode(it) },
            "dates" to
                facts.dates.map { date ->
                    json(
                        "id" to date.id,
                        "role" to date.role?.raw,
                        "when" to ItemFacts.shown(date.date)?.let { UniversalVectors.encode(it) },
                        "other" to ItemFacts.other(date)?.let(ItemFacts::shown)?.let { UniversalVectors.encode(it) },
                    )
                },
            "search" to search,
            "parts" to facts.shareableParts,
            "shared" to strings(o["keep"])?.let { Json.parseToJsonElement(facts.sharedCopy(it.toSet()).stored ?: "{}") },
            "sort" to strings(o["sort"])?.map { by -> facts.sortKey(sortBy(by)) ?: JsonNull },
            "fits" to (o["filters"] as? JsonArray)?.map { facts.fits(Json.decodeFromJsonElement<ItemFacts.Filter>(it)) },
            "found" to strings(o["queries"])?.map { ItemFacts.matches(it, search) },
        )
    }

    private fun strings(json: JsonElement?): List<String>? = (json as? JsonArray)?.map { it.jsonPrimitive.content }

    /** "type", "status", "date" or "field:Label". */
    private fun sortBy(by: String): ItemFacts.SortBy =
        when (by) {
            "type" -> ItemFacts.SortBy.Type
            "status" -> ItemFacts.SortBy.Status
            "date" -> ItemFacts.SortBy.Date
            else -> ItemFacts.SortBy.Field(by.removePrefix("field:"))
        }

    private fun apply(
        op: JsonObject,
        facts: ItemFacts,
    ): ItemFacts? {
        val id = op.text("id")
        val text = op.text("text")
        return when (op.text("op")) {
            "field" -> facts.setField(op.text("label")!!, value(op.obj("value")!!), id)
            "date" -> facts.setDate(ItemFacts.DateRole.entries.first { it.raw == op.text("role") }, date(op.obj("when")!!), id)
            "place" ->
                facts.setPlace(
                    ItemFacts.Place(
                        role = ItemFacts.PlaceRole.entries.first { it.raw == op.text("role") },
                        name = op.text("name"),
                        address = op.text("address"),
                        lat = op.text("lat"),
                        lon = op.text("lon"),
                    ),
                    id,
                )
            "link" -> facts.addLink(text!!)
            "type" -> facts.setType(text)
            "summary" -> facts.setSummary(text)
            "concepts" -> facts.setConcepts(strings(op["list"])!!)
            "look" -> facts.setLook(ItemFacts.Look.entries.firstOrNull { it.raw == text })
            "status" -> facts.setStatus(ItemFacts.Status.entries.first { it.raw == text })
            "confirm" -> facts.confirm(text!!)
            "remove" -> facts.remove(text!!)
            else -> error("unknown op $op")
        }
    }

    internal fun value(o: JsonObject): ItemFacts.Value =
        when (o.text("kind")) {
            "text" -> ItemFacts.Value.Text(o.text("text")!!)
            "place" -> ItemFacts.Value.Place(o.text("text")!!)
            "choice" -> ItemFacts.Value.Choice(o.text("text")!!)
            "number" -> ItemFacts.Value.Number(o.text("number")!!, o.text("unit"))
            "money" -> ItemFacts.Value.Money(o.getValue("minor").jsonPrimitive.long, o.text("currency")!!, o.text("per"))
            "flag" -> ItemFacts.Value.Flag(o.getValue("flag").jsonPrimitive.boolean)
            "date" -> ItemFacts.Value.Date(date(o))
            "link" -> ItemFacts.Value.Link(o.text("url")!!)
            else -> error("unknown kind $o")
        }

    private fun date(o: JsonObject) =
        ItemFacts.When(
            o.text("start")!!,
            o.text("end"),
            o.text("zone"),
            o.obj("repeats")?.let { Json.decodeFromJsonElement<ItemFacts.Repeats>(it) },
            o.text("time"),
            o.text("endTime"),
        )
}

/** What the tests of the rules for things of any kind share. */
@OptIn(ExperimentalSerializationApi::class)
internal object UniversalVectors {
    val lean =
        Json {
            explicitNulls = false
            encodeDefaults = true
        }

    inline fun <reified T> encode(value: T): JsonElement = lean.encodeToJsonElement(value)

    fun facts(json: JsonElement?): ItemFacts? = json?.let { (ItemFacts.read(it.toString()) as? ItemFacts.Reading.Facts)?.facts }

    fun check(
        file: String,
        atLeast: Int,
        answer: (JsonObject) -> JsonObject,
    ) {
        val cases = VectorCases.read(file)
        check(cases.size >= atLeast) { "$file has only ${cases.size} cases" }
        assertEquals(
            emptyList(),
            cases.flatMap { VectorCases.differences(it.getValue("expected"), answer(it.obj("input")!!), it.text("name")!!) },
        )
    }
}
