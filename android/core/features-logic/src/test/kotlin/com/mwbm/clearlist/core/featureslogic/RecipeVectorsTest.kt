package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RecipeMath.Amount
import com.mwbm.clearlist.core.featureslogic.RecipeMath.Convention
import com.mwbm.clearlist.core.featureslogic.RecipeMath.Fraction
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every case of iOS's ClearlistTests/RecipeVectors.json, which iOS runs in `check-recipes.sh`, through `RecipeMath`. */
class RecipeVectorsTest {
    private val root = Json.parseToJsonElement(IosSources.read("ClearlistTests/RecipeVectors.json")).jsonObject

    private fun cases(
        group: String,
        count: Int,
    ): List<JsonObject> {
        val cases = root.getValue(group).jsonArray.map { it.jsonObject }
        // A vector dropped from the file fails here, not silently.
        assertEquals(count, cases.size, group)
        return cases
    }

    private fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull

    private fun JsonObject.flag(key: String): Boolean = get(key)?.jsonPrimitive?.boolean ?: false

    private fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.long

    private fun fraction(text: String): Fraction {
        val parts = text.split("/").map { it.toLong() }
        return Fraction.of(parts[0], parts.getOrElse(1) { 1L })!!
    }

    private fun amount(text: String?): Amount? {
        val ends = text?.split("..") ?: return null
        return Amount(fraction(ends[0]), fraction(ends.getOrElse(1) { ends[0] }))
    }

    private fun unit(id: String?): RecipeMath.Unit? = RecipeMath.Unit.entries.firstOrNull { it.id == id }

    private fun convention(id: String?): Convention? = Convention.entries.firstOrNull { it.id == id }

    @Test
    fun `lines are read, or kept whole`() {
        for (c in cases("parse", 150)) {
            val line = c.text("line")!!
            val got = RecipeMath.parse(line)
            val actual = listOf(got.amount?.text, got.unit?.id, got.name, got.note, got.optional, got.pack?.text)
            val expected =
                listOf(c.text("amount"), c.text("unit"), c.text("name"), c.text("note"), c.flag("optional"), c.text("pack"))
            assertEquals(expected, actual, line)
            assertEquals(line, got.original)
        }
    }

    @Test
    fun `fractions are exact and refuse overflow`() {
        for (c in cases("fractions", 14)) {
            val a = fraction(c.text("a")!!)
            val b = fraction(c.text("b")!!)
            val got =
                when (c.text("op")) {
                    "add" -> a.adding(b)?.text
                    "mul" -> a.multiplied(b)?.text
                    "div" -> a.divided(b)?.text
                    else -> a.compare(b).toString()
                }
            assertEquals(c.text("result"), got, c.toString())
        }
    }

    @Test
    fun scaling() {
        for (c in cases("scale", 14)) {
            val got = RecipeMath.scale(RecipeMath.parse(c.text("line")!!), c.number("from"), c.number("to"))
            assertEquals(c.flag("fails"), got == null, c.toString())
            if (got != null) assertEquals(c.text("amount"), got.amount?.text, c.toString())
        }
    }

    @Test
    fun conversion() {
        for (c in cases("convert", 32)) {
            val got =
                RecipeMath.convert(
                    amount(c.text("amount"))!!,
                    unit(c.text("from"))!!,
                    unit(c.text("to"))!!,
                    convention(c.text("stated")),
                    convention(c.text("assumed"))!!,
                )
            assertEquals(c.text("result"), got?.amount?.text, c.toString())
            assertEquals(c.flag("approximate"), got?.approximate ?: false, c.toString())
        }
    }

    @Test
    fun `amounts as shown`() {
        for (c in cases("show", 39)) {
            val got = RecipeMath.show(amount(c.text("amount"))!!, unit(c.text("unit")))
            assertEquals(c.text("text") to c.flag("rounded"), got.text to got.rounded, c.toString())
        }
    }

    private fun sources(c: JsonObject): List<RecipeMath.Source> =
        c.getValue("sources").jsonArray.map {
            val s = it.jsonObject
            RecipeMath.Source(s.text("recipe")!!, RecipeMath.parse(s.text("line")!!), convention(s.text("convention")))
        }

    @Test
    fun combining() {
        for (c in cases("combine", 24)) {
            val actual =
                RecipeMath.combine(sources(c), convention(c.text("assumed"))!!).map { line ->
                    listOf(
                        line.name,
                        line.amount?.text,
                        line.unit?.id,
                        line.sources.joinToString(",") { it.recipe },
                        line.approximate,
                        line.pack?.text,
                        line.optional,
                    )
                }
            val expected =
                c.getValue("expect").jsonArray.map {
                    val e = it.jsonObject
                    listOf(
                        e.text("name"),
                        e.text("amount"),
                        e.text("unit"),
                        e.getValue("recipes").jsonArray.joinToString(",") { r -> r.jsonPrimitive.content },
                        e.flag("approximate"),
                        e.text("pack"),
                        e.flag("optional"),
                    )
                }
            assertEquals(expected, actual, c.text("case"))
        }
    }

    @Test
    fun `proposals never change what is there`() {
        for (c in cases("propose", 9)) {
            val existing =
                c.getValue("existing").jsonArray.map {
                    val e = it.jsonObject
                    val item = RecipeMath.parse(e.text("line")!!)
                    RecipeMath.Existing(e.text("id")!!, item.name, item.amount, item.unit, e.flag("edited"), item.pack)
                }
            val actual =
                RecipeMath
                    .propose(RecipeMath.combine(sources(c), Convention.METRIC), existing)
                    .map { listOf(it.kind.id, it.itemId, it.line.name, it.line.amount?.text, it.line.unit?.id) }
            val expected =
                c.getValue("expect").jsonArray.map {
                    val e = it.jsonObject
                    listOf(e.text("kind"), e.text("item"), e.text("name"), e.text("amount"), e.text("unit"))
                }
            assertEquals(expected, actual, c.text("case"))
        }
    }

    @Test
    fun `allergen text is only passed on`() {
        for (c in cases("allergens", 7)) {
            val got = RecipeMath.allergens(c.getValue("stated").jsonArray.map { it.jsonPrimitive.contentOrNull })
            assertEquals(c.getValue("statements").jsonArray.map { it.jsonPrimitive.content }, got.statements, c.toString())
            assertEquals(c.flag("unknown"), got.unknown, c.toString())
        }
    }

    @Test
    fun `scaling by n and then 1 over n gives the line back`() {
        for (c in cases("parse", 150)) {
            val item = RecipeMath.parse(c.text("line")!!)
            for (n in listOf(1L, 2L, 3L, 7L, 12L, 1000L)) {
                val there = RecipeMath.scale(item, 1, n)
                assertEquals(item, there?.let { RecipeMath.scale(it, n, 1) }, "${item.original} by $n")
            }
        }
    }

    @Test
    fun `any text is read without throwing`() {
        val pieces =
            listOf(
                "1",
                "2",
                "0",
                "999999",
                "/",
                ".",
                ",",
                " ",
                " ",
                "-",
                "½",
                "g",
                "x",
                "(",
                ")",
                "cup",
                "can",
                "a",
                "to",
                "of",
                "%",
                "plus",
                "optional",
                "é",
                "🍋",
            )
        var seed = 7uL
        repeat(4000) {
            val line =
                buildString {
                    repeat(12) {
                        seed = seed * 6_364_136_223_846_793_005uL + 1_442_695_040_888_963_407uL
                        append(pieces[((seed shr 33) % pieces.size.toULong()).toInt()])
                    }
                }
            val got = RecipeMath.parse(line)
            assertEquals(line, got.original)
            val amount = got.amount
            if (amount != null) assertTrue(amount.low.num > 0 && amount.high.compare(amount.low) >= 0, line)
            assertTrue(amount != null || (got.unit == null && got.pack == null), line)
        }
    }
}
