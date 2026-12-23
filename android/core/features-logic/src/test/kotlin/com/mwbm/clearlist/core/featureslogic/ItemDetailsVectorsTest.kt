package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test

/** ios/ClearlistTests/ItemDetailsVectors.json through [ItemDetailsLayout]; UniversalAnswers.swift answers the same way. */
class ItemDetailsVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("ItemDetailsVectors.json", 100, ::answer)
    }

    internal fun answer(o: JsonObject): JsonObject {
        val builtIn =
            o.objects("builtIn").map { place ->
                ItemDetailsLayout.BuiltIn(
                    ItemDetailsLayout.Slot.entries.first { it.raw == place.text("slot") },
                    place.text("label")!!,
                    place.obj("value")?.let { ItemFactsVectorsTest().value(it) },
                )
            }
        val out = mutableMapOf<String, JsonElement>()
        UniversalVectors.facts(o["facts"])?.let { facts ->
            val today = CivilDate.day(o.text("today") ?: "2027-03-01")!!
            val sections = ItemDetailsLayout.layout(facts, builtIn, today, o.flag("largeText"))
            val rows = sections.flatMap { it.rows }
            out +=
                json(
                    "sections" to JsonObject(sections.associate { it.name to UniversalVectors.encode(it.rows.map { row -> row.part }) }),
                    "names" to sections.map { it.name },
                    "half" to rows.filter { it.isHalf }.map { it.part },
                    "folded" to rows.filter { it.isFolded }.map { it.part },
                    "days" to JsonObject(rows.filter { it.days != null }.associate { it.part to JsonPrimitive(it.days) }),
                    "placed" to facts.fields.map { UniversalVectors.encode(ItemDetailsLayout.placedAs(it, builtIn)) },
                )
        }
        o.text("text")?.let { text ->
            val value = ItemDetailsLayout.guessKind(text, Json.decodeFromJsonElement(o.getValue("writing")))
            if (value != null) {
                val shown = ItemFacts.shown(ItemFacts().setField("L", value)!!.fields[0])!!
                val start = (value as? ItemFacts.Value.Date)?.date?.start
                out +=
                    json(
                        "guess" to JsonObject(UniversalVectors.encode(shown).jsonObject + json("start" to start)),
                        "storable" to true,
                    )
            }
        }
        UniversalVectors.facts(o["item"])?.let {
            out +=
                json(
                    "labels" to
                        UniversalVectors.encode(ItemDetailsLayout.suggestedLabels(it, all(o["others"]), strings(o["missing"]), builtIn)),
                )
        }
        UniversalVectors.facts(o["new"])?.let { new ->
            val existing = UniversalVectors.facts(o["existing"]) ?: ItemFacts()
            val merged = o["choosing"]?.let { existing.merge(new, strings(it).toSet()).facts.stored }
            out +=
                json(
                    "offers" to UniversalVectors.encode(ItemDetailsLayout.offer(new, existing, builtIn)),
                    "merged" to merged?.let(Json::parseToJsonElement),
                )
        }
        o.text("by")?.let { by ->
            out +=
                json(
                    "runs" to UniversalVectors.encode(ItemDetailsLayout.order(all(o["items"]), by, o.flag("descending"))),
                    "choices" to UniversalVectors.encode(ItemDetailsLayout.choices(all(o["items"]), by)),
                )
        }
        o["chosen"]?.let { chosen ->
            val columns = ItemDetailsLayout.rowDetails(all(o["items"]), strings(chosen))
            out += json("columns" to columns.map { row -> row.map { shown -> shown?.let { UniversalVectors.encode(it) } ?: JsonNull } })
        }
        return JsonObject(out)
    }

    private fun JsonObject.flag(key: String): Boolean = this[key]?.jsonPrimitive?.boolean ?: false

    private fun all(json: JsonElement?): List<ItemFacts> = (json as? JsonArray).orEmpty().map { UniversalVectors.facts(it)!! }

    private fun strings(json: JsonElement?): List<String> = (json as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
}
