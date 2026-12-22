package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test

/**
 * The Kotlin side of ios/scripts/parity/run.sh: the same generated inputs as ParityRun.swift, one answer a line. Does
 * nothing unless `parity.in` and `parity.out` name its directories.
 */
class ParityRunTest {
    @Test
    fun `answers the parity inputs`() {
        val from = System.getProperty("parity.in") ?: return
        val to = System.getProperty("parity.out") ?: return
        for (file in File(from).listFiles().orEmpty().filter { it.name.endsWith(".jsonl") }) {
            val answer = engine(file.name.removeSuffix(".jsonl"))
            File(to, file.name).bufferedWriter().use { out ->
                file.forEachLine { line ->
                    val result =
                        try {
                            answer(Json.parseToJsonElement(line).jsonObject).toString()
                        } catch (e: Throwable) {
                            json("crash" to e.toString()).toString()
                        }
                    out.write(result)
                    out.write("\n")
                }
            }
        }
    }

    private fun engine(name: String): (JsonObject) -> Any {
        val stay = StayVectorsTest()
        val shape = BookingShapeVectorsTest()
        val destination = DestinationVectorsTest()
        val trips = TripToolsVectorsTest()
        return when (name) {
            "shape" -> { o -> shape.encode(BookingShape.classify(shape.input(o))) }
            "stay" -> { o -> stay.encode(StayPlanner.plan(stay.input(o))) }
            "recipe_parse" -> ::parse
            "recipe_math" -> ::math
            "recipe_combine" -> ::combine
            "cook" -> ::cook
            "destination" -> { o -> destination.encode(DestinationSuggest.suggest(destination.suggestInput(o))) }
            "learning" -> destination::learn
            "calendar" -> { o ->
                CalendarDraft
                    .make(
                        CalendarDraftInput(
                            calendar = destination.calendar(o.obj("calendar")!!),
                            deviceZone = o.text("deviceZone")!!,
                            fallbackTitle = o.text("fallbackTitle"),
                            reference = o.text("reference"),
                            includeReference = o["includeReference"]?.jsonPrimitive?.boolean ?: false,
                        ),
                    )?.let(destination::encode) ?: JsonNull
            }
            "tripcopy" -> { o ->
                var next = 0
                trips.encode(TripCopy.plan(trips.copyInput(o)) { "new${++next}" })
            }
            "triphub" -> { o -> trips.encode(TripHub.make(trips.hubInput(o))) }
            "change" -> { o -> trips.encode(BookingChange.compare(trips.changeInput(o))) }
            "item_facts" -> ItemFactsVectorsTest()::answer
            "item_dates" -> ItemDatesVectorsTest()::answer
            "list_purpose" -> ListPurposeVectorsTest()::answer
            "place_match" -> PlaceMatchVectorsTest()::answer
            "text_blocks" -> TextBlocksVectorsTest()::answer
            "item_details" -> ItemDetailsVectorsTest()::answer
            else -> error("unknown engine $name")
        }
    }

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long

    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun unit(id: String?) = RecipeMath.Unit.entries.firstOrNull { it.id == id }

    private fun convention(id: String?) = RecipeMath.Convention.entries.firstOrNull { it.id == id }

    private fun line(l: RecipeMath.Line) =
        json(
            "key" to l.key,
            "name" to l.name,
            "amount" to l.amount?.text,
            "unit" to l.unit?.id,
            "pack" to l.pack?.text,
            "optional" to l.optional,
            "approximate" to l.approximate,
            "sources" to l.sources.map { it.recipe },
        )

    private fun parse(o: JsonObject): JsonObject {
        val item = RecipeMath.parse(o.text("line")!!)
        val scaled = RecipeMath.scale(item, o.number("from"), o.number("to"))
        val back = scaled?.let { RecipeMath.scale(it, o.number("to"), o.number("from")) }
        val shown = item.amount?.let { RecipeMath.show(it, item.unit) }
        return json(
            "amount" to item.amount?.text,
            "unit" to item.unit?.id,
            "name" to item.name,
            "note" to item.note,
            "optional" to item.optional,
            "pack" to item.pack?.text,
            "original" to item.original,
            "shown" to shown?.text,
            "rounded" to shown?.rounded,
            "scaled" to scaled?.let { it.amount?.text ?: "-" },
            "back" to back?.let { it.amount?.text ?: "-" },
            "key" to RecipeMath.itemKey(item.name, item.unit, item.amount != null, item.pack),
        )
    }

    private fun math(o: JsonObject): JsonObject {
        fun fraction(key: String) =
            o
                .getValue(key)
                .jsonArray
                .map { it.jsonPrimitive.long }
                .let { RecipeMath.Fraction.of(it[0], it[1]) }
        val a = fraction("a")
        val b = fraction("b")
        if (a == null || b == null) return json("bad" to true)
        val converted =
            RecipeMath.convert(
                RecipeMath.Amount(a),
                unit(o.text("from"))!!,
                unit(o.text("to"))!!,
                convention(o.text("stated")),
                convention(o.text("assumed"))!!,
            )
        val shown = RecipeMath.show(RecipeMath.Amount(a, if (b.compare(a) > 0) b else a), unit(o.text("unit")))
        return json(
            "add" to a.adding(b)?.text,
            "mul" to a.multiplied(b)?.text,
            "div" to a.divided(b)?.text,
            "compare" to a.compare(b),
            "convert" to converted?.amount?.text,
            "approximate" to converted?.approximate,
            "shown" to shown.text,
            "rounded" to shown.rounded,
        )
    }

    private fun combine(o: JsonObject): JsonObject {
        val sources =
            o.objects("sources").map {
                RecipeMath.Source(it.text("recipe")!!, RecipeMath.parse(it.text("line")!!), convention(it.text("convention")))
            }
        val lines = RecipeMath.combine(sources, convention(o.text("assumed"))!!)
        val existing =
            o.objects("existing").map {
                val item = RecipeMath.parse(it.text("line")!!)
                RecipeMath.Existing(
                    it.text("id")!!,
                    item.name,
                    item.amount,
                    item.unit,
                    it.getValue("edited").jsonPrimitive.boolean,
                    item.pack,
                )
            }
        val allergens = RecipeMath.allergens(o.getValue("stated").jsonArray.map { it.jsonPrimitive.contentOrNull })
        return json(
            "lines" to lines.map(::line),
            "statements" to allergens.statements,
            "unknown" to allergens.unknown,
            "proposals" to
                RecipeMath.propose(lines, existing).map { json("kind" to it.kind.id, "item" to it.itemId, "line" to line(it.line)) },
        )
    }

    private fun describe(failure: CookPlan.Failure): List<String> =
        when (failure) {
            CookPlan.Failure.TooManySteps -> listOf("tooManySteps")
            CookPlan.Failure.TooManyCooks -> listOf("tooManyCooks")
            CookPlan.Failure.NoCooks -> listOf("noCooks")
            CookPlan.Failure.BadTime -> listOf("badTime")
            CookPlan.Failure.EmptyStepId -> listOf("emptyStepID")
            is CookPlan.Failure.DuplicateCook -> listOf("duplicateCook", failure.cook)
            is CookPlan.Failure.BadEquipmentCount -> listOf("badEquipmentCount", failure.equipment)
            is CookPlan.Failure.DuplicateStep -> listOf("duplicateStep", failure.step)
            is CookPlan.Failure.BadDuration -> listOf("badDuration", failure.step)
            is CookPlan.Failure.ImpossibleEquipment -> listOf("impossibleEquipment", failure.step, failure.equipment)
            is CookPlan.Failure.MissingDependency -> listOf("missingDependency", failure.step, failure.dependency)
            is CookPlan.Failure.Cycle -> listOf("cycle") + failure.steps
        }

    private fun cook(o: JsonObject): JsonObject {
        val input =
            CookPlan.Input(
                steps =
                    o.objects("steps").map {
                        CookPlan.Step(
                            it.text("id")!!,
                            it.getValue("minutes").jsonPrimitive.int,
                            it.getValue("handsOn").jsonPrimitive.boolean,
                            it.strings("after"),
                            it.strings("equipment"),
                        )
                    },
                cooks = o.strings("cooks"),
                serveAt = o.number("serveAt"),
                notBefore = o.number("notBefore"),
                equipment = o.getValue("equipment").jsonObject.mapValues { it.value.jsonPrimitive.int },
            )
        val plan =
            when (val outcome = CookPlan.plan(input)) {
                is CookPlan.Outcome.Refused -> return json("error" to describe(outcome.failure))
                is CookPlan.Outcome.Planned -> outcome.plan
            }
        val events =
            o.getValue("events").jsonArray.map {
                val e = it as JsonArray
                CookPlan.Event(
                    CookPlan.EventKind.valueOf(e[0].jsonPrimitive.content.uppercase()),
                    e[1].jsonPrimitive.content,
                    e[2].jsonPrimitive.long,
                    e[3].jsonPrimitive.content,
                )
            }
        val live = CookPlan.live(input, plan, events, o.number("now"))
        return json(
            "start" to plan.start,
            "finish" to plan.finish,
            "lateBy" to plan.lateBy,
            "steps" to plan.steps.map { json("id" to it.id, "start" to it.start, "end" to it.end, "cook" to it.cook) },
            "live" to
                json(
                    "steps" to
                        live.steps.map {
                            json(
                                "id" to it.id,
                                "status" to it.status.id,
                                "endsAt" to it.endsAt,
                                "remaining" to it.remaining,
                                "by" to it.by,
                                "doneAt" to it.doneAt,
                                "overdue" to it.overdue,
                                "late" to it.lateToStart,
                            )
                        },
                    "cooks" to live.cooks.map { json("id" to it.id, "current" to it.current, "next" to it.next) },
                    "waiting" to live.readyWaiting,
                ),
        )
    }
}
