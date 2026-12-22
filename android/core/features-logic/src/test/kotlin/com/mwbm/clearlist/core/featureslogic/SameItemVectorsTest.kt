package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test

/** ios/ClearlistTests/SameItemVectors.json through [SameItem]. */
class SameItemVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("SameItemVectors.json", 41, ::answer)
    }

    private fun answer(o: JsonObject): JsonObject {
        fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull == true
        val rows =
            if (o["rows"] == null) {
                emptyList()
            } else {
                o.objects("rows").map {
                    SameItem.Row(
                        it.text("id")!!,
                        it.text("same"),
                        it.flag("shared"),
                        it.flag("done"),
                        it.flag("records"),
                        it["amount"]?.jsonPrimitive?.doubleOrNull,
                        it.flag("since"),
                    )
                }
            }

        fun texts(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

        fun number(value: Double?) =
            value?.let { JsonPrimitive(if (it % 1.0 == 0.0) it.toLong() as Number else it) } ?: JsonNull
        return buildJsonObject {
            when (o.text("op")) {
                "combined" -> {
                    val counted = o.getValue("counted").jsonArray.map { it.jsonPrimitive.content }
                    val sum = SameItem.combined(rows, counted)
                    put("total", JsonPrimitive(sum.total))
                    put("done", JsonPrimitive(sum.done))
                    put("left", JsonPrimitive(sum.left))
                    put("shown", texts(sum.shown))
                    put("doneShown", texts(sum.doneShown))
                    put("amount", number(sum.amount))
                }
                "tick" -> {
                    val tick = SameItem.tick(rows, o.text("row")!!, o.flag("done"))
                    put("changed", texts(tick.changed))
                    put("purchase", JsonPrimitive(tick.purchase))
                    put("purchaseRow", JsonPrimitive(tick.purchaseRow))
                }
                "undo" -> {
                    val changed = o.getValue("changed").jsonArray.map { it.jsonPrimitive.content }
                    val undo = SameItem.undo(rows, changed, o.flag("done"))
                    put("changed", texts(undo.changed))
                    put("purchase", JsonPrimitive(undo.purchase))
                    put("purchaseRow", JsonPrimitive(undo.purchaseRow))
                }
                "reset" -> {
                    val unticked = o.getValue("unticked").jsonArray.map { it.jsonPrimitive.content }
                    put("changed", texts(SameItem.reset(rows, unticked)))
                }
                "amount" -> {
                    put("amountRow", JsonPrimitive(SameItem.amountRow(rows, o.text("row")!!)))
                    put("amount", number(SameItem.amount(rows, o.text("row")!!)))
                }
                else -> put("done", JsonPrimitive(SameItem.startsDone(o.flag("mainDone"), o.flag("shared"))))
            }
        }
    }
}
