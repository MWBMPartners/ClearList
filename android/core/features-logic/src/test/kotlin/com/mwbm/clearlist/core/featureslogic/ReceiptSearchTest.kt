package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.flag
import com.mwbm.clearlist.core.featureslogic.VectorCases.number
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.strings
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Receipts found by what they say: the shared cases, as iOS's ReceiptSearchTests runs them. */
class ReceiptSearchTest {
    private val root = VectorCases.root(FILE)

    private val records: List<ReceiptSearch.Record> =
        VectorCases.read(FILE, "receipts").map { receipt ->
            ReceiptSearch.Record(
                id = receipt.text("id")!!,
                store = receipt.text("store")!!,
                address = receipt.text("address"),
                payment = receipt.text("payment"),
                notes = receipt.text("notes"),
                day = receipt.text("day")!!,
                total = receipt.getValue("total").jsonPrimitive.double,
                lines =
                    receipt.getValue("lines").jsonArray.map {
                        val line = it.jsonArray
                        ReceiptSearch.Line(line[0].jsonPrimitive.content, line[1].jsonPrimitive.int, line[2].jsonPrimitive.double)
                    },
            )
        }

    @Test
    fun `every shared case`() {
        val today = LocalDate.parse(root.text("today"))
        val firstWeekday = root.number("firstWeekday").toInt()
        val cases = VectorCases.read(FILE)
        assertTrue(cases.size > 80 && records.size == 6)
        val failures =
            cases.mapNotNull { case ->
                val typed = case.text("text")!!
                val question = ReceiptSearch.read(typed, today, firstWeekday)
                val answer = question?.let { ReceiptSearch.answer(it, records.reversed()) }
                val days = if (answer == null) null else question.span?.words
                val got = "${shown(answer)} | $days"
                val wanted = "${wanted(case.obj("answer"))} | ${case.text("span")}"
                if (got == wanted) null else "$typed: expected $wanted, got $got"
            }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `the page search looks at everything on a receipt`() {
        for (case in VectorCases.read(FILE, "search")) {
            val typed = case.text("typed")!!
            val found = records.filter { ReceiptSearch.matches(typed, ReceiptSearch.text(it)) }.map { it.id }
            assertEquals(case.strings("found"), found, typed)
        }
    }

    private fun money(value: Double) = String.format(Locale.ROOT, "%.2f", value)

    private fun listed(lines: List<ReceiptSearch.Line>) = lines.map { "${it.name} ${it.quantity} ${money(it.total)}" }

    private fun listed(lines: JsonElement?) =
        (lines as? JsonArray).orEmpty().map {
            val line = it.jsonArray
            "${line[0].jsonPrimitive.content} ${line[1].jsonPrimitive.int} ${money(line[2].jsonPrimitive.double)}"
        }

    private fun shown(answer: ReceiptSearch.Answer?): String =
        when (answer) {
            null -> "-"
            ReceiptSearch.Answer.Page -> "page"
            is ReceiptSearch.Answer.Found -> "found ${answer.ids}"
            is ReceiptSearch.Answer.Nothing -> "nothing ${answer.known}"
            is ReceiptSearch.Answer.Spent -> "spent ${money(answer.total)} ${answer.from} ${listed(answer.items)}"
            is ReceiptSearch.Answer.Bought -> "bought ${listed(answer.lines)} ${answer.from}"
            is ReceiptSearch.Answer.Named -> "line ${answer.line.name} ${answer.on}"
        }

    private fun wanted(answer: JsonObject?): String {
        if (answer == null) return "-"
        val from = if ("from" in answer) answer.strings("from") else emptyList()
        return when {
            "page" in answer -> "page"
            "found" in answer -> "found ${answer.strings("found")}"
            "nothing" in answer -> "nothing ${answer.flag("nothing")}"
            "spent" in answer -> "spent ${money(answer.getValue("spent").jsonPrimitive.double)} $from ${listed(answer["items"])}"
            "bought" in answer -> "bought ${listed(answer["bought"])} $from"
            else -> "line ${answer.text("line")} ${answer.text("on")}"
        }
    }

    private companion object {
        const val FILE = "ReceiptSearchVectors.json"
    }
}
