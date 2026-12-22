package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.NativeCommand.Outcome
import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/NativeCommandVectors.json through [NativeCommand], as ios/scripts/check-commands.sh reads it. */
class NativeCommandVectorsTest {
    private val contexts =
        Json
            .parseToJsonElement(IosSources.read("ClearlistTests/NativeCommandVectors.json"))
            .jsonObject
            .getValue("contexts")
            .jsonObject

    @Test
    fun `every command vector`() {
        val cases = VectorCases.read("NativeCommandVectors.json")
        assertTrue(cases.size >= 200)
        val differences =
            cases.mapNotNull { case ->
                val expected = case.obj("expected")
                val actual = encode(NativeCommand.read(input(case)))
                if (actual == expected) null else "${case.text("name")}: \"${case.text("text")}\" expected $expected, got $actual"
            }
        assertEquals(emptyList(), differences)
    }

    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.intOrNull

    private fun input(case: JsonObject): NativeCommand.Input {
        val context = contexts.getValue(case.text("context")!!).jsonObject
        return NativeCommand.Input(
            text = case.text("text")!!,
            targets =
                context.objects("targets").map { t ->
                    NativeCommand.Target(
                        t.text("id")!!,
                        t.text("name")!!,
                        NativeCommand.Kind.entries.first { it.id == t.text("kind") },
                        ListType.entries.firstOrNull { it.raw == t.text("listType") } ?: ListType.GENERAL,
                        t.flag("canEdit") ?: true,
                        t.text("start"),
                        t.text("end"),
                        t.number("servings"),
                    )
                },
            items =
                context.objects("items").map { i ->
                    NativeCommand.Item(i.text("id")!!, i.text("name")!!, i.text("list")!!, i.flag("done") ?: false)
                },
            currentListId = case.text("current"),
            defaultListId = context.text("default"),
            now = Instant.parse(case.text("now") ?: "2026-12-22T10:00:00Z"),
            zone = ZoneId.of(case.text("zone") ?: "Europe/London"),
            localeTag = case.text("locale") ?: "en-GB",
            firstWeekday = case.number("firstWeekday") ?: 2,
            spoken = case.flag("spoken") ?: false,
        )
    }

    private fun item(item: NativeCommand.NewItem): String {
        if (item.quantity == 1.0 && item.unit == "each") return item.name
        val whole = item.quantity.toLong()
        val quantity = if (item.quantity == whole.toDouble()) whole.toString() else item.quantity.toString()
        return "${item.name}|$quantity|${item.unit}"
    }

    private fun encode(outcome: Outcome): JsonObject =
        when (outcome) {
            is Outcome.Add ->
                json(
                    "add" to outcome.listId,
                    "items" to outcome.items.map(::item),
                    "other" to outcome.other?.map(::item),
                    "now" to outcome.now.takeIf { it },
                )
            is Outcome.Open -> json("open" to outcome.id)
            is Outcome.Show -> json("show" to outcome.id)
            is Outcome.Due -> json("due" to outcome.scope.id, "from" to outcome.from, "to" to outcome.to)
            is Outcome.SetDate ->
                json("date" to outcome.itemId, "kind" to outcome.kind.id, "day" to outcome.day, "time" to outcome.time)
            is Outcome.Tick -> json("tick" to outcome.itemId, "done" to outcome.done)
            is Outcome.ScaleRecipe -> json("scale" to outcome.id, "from" to outcome.from, "to" to outcome.to)
            is Outcome.ScaleLine ->
                json("line" to outcome.name, "amount" to outcome.amount, "unit" to outcome.unit, "rounded" to outcome.rounded)
            is Outcome.Convert ->
                json(
                    "convert" to outcome.from,
                    "exact" to outcome.exact,
                    "shown" to outcome.shown,
                    "unit" to outcome.unit,
                    "rounded" to outcome.rounded,
                    "approx" to outcome.approximate,
                )
            is Outcome.DaysUntil ->
                json(
                    "target" to outcome.targetId,
                    "day" to outcome.day,
                    "days" to outcome.days,
                    "weeks" to outcome.weeks.takeIf { it },
                )
            is Outcome.DayInfo -> json("target" to outcome.targetId, "day" to outcome.day, "weekday" to outcome.weekday)
            is Outcome.Clashes -> json("target" to outcome.targetId, "clashes" to outcome.from, "to" to outcome.to)
            is Outcome.Choose ->
                json(
                    "choose" to outcome.reason.id,
                    "options" to outcome.candidates.map { JsonObject(encode(it.outcome) + json("label" to it.label)) },
                )
            is Outcome.Refused -> json("refused" to outcome.kind.id, "by" to outcome.by.id, "target" to outcome.targetId)
            is Outcome.NotUnderstood -> json("no" to outcome.reason.id)
        }
}
