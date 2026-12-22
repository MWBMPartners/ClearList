package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RecipeDocument.Edit
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.int
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.obj
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.string
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Every case of iOS's ClearlistTests/RecipeDocumentVectors.json, which iOS runs in `check-recipe-document.sh`, through
 * `RecipeDocument`, `RecipeReading` and `RecipeCooking`.
 */
class RecipeDocumentVectorsTest {
    private val root = RecipeVectorFile(IosSources.read("ClearlistTests/RecipeDocumentVectors.json"))

    @Test
    fun `stored text is read and written back byte for byte`() {
        for (c in root.cases("decode", 28)) {
            val name = c.text("case")
            val doc = RecipeDocument.decode(c.source("in"))
            assertEquals(c.text("out"), doc?.encoded(), name)
            if (doc == null) continue
            assertEquals(c.flag("readOnly") ?: false, doc.isReadOnly, name)
            assertEquals(c.text("out"), doc.encoded()?.let(RecipeDocument::decode)?.encoded(), name)
        }
    }

    private fun RecipeJson.plain() =
        RecipeDocument.Plain(
            title = text("title").orEmpty(),
            sourceUrl = text("sourceURL"),
            imageUrl = text("imageURL"),
            servings = text("servings"),
            prepTime = text("prepTime"),
            cookTime = text("cookTime"),
            ingredients = strings("ingredients"),
            instructions = strings("instructions"),
        )

    @Test
    fun `V1's fields become a document and come back unchanged`() {
        for (c in root.cases("plain", 3)) {
            val input = assertNotNull(c["in"]).plain()
            val doc = RecipeDocument.from(input)
            assertSame(c["expect"], written(doc), c.text("case"))
            assertEquals(input, doc?.encoded()?.let(RecipeDocument::decode)?.plain, c.text("case"))
        }
    }

    @Test
    fun `times, servings and page text are read`() {
        for (c in root.cases("durations", 27)) {
            val found =
                RecipeReading.durations(c.text("text")!!).map { RecipeJson.Arr(listOf(int(it.low), int(it.high), RecipeJson.Str(it.text))) }
            assertSame(c["expect"], RecipeJson.Arr(found), c.text("text"))
        }

        fun pairs(
            group: String,
            count: Int,
            read: (RecipeJson) -> RecipeJson,
        ) {
            for (pair in root.cases(group, count)) {
                val (input, expected) = (pair as RecipeJson.Arr).items
                assertSame(expected, read(input), "$group: ${input.text}")
            }
        }

        fun RecipeJson.asText() = (this as RecipeJson.Str).value

        fun number(n: Int?): RecipeJson = n?.let(::int) ?: RecipeJson.Null
        pairs("wholeMinutes", 10) { number(RecipeReading.wholeMinutes(it.asText())) }
        pairs("iso", 18) { number(RecipeReading.isoMinutes(it.asText())) }
        pairs("servings", 14) { words -> number(RecipeReading.servings((words as RecipeJson.Arr).items.map { it.asText() })) }
        pairs("lines", 13) { text -> RecipeJson.Arr(RecipeReading.lines(text.asText()).map { RecipeJson.Str(it) }) }
        pairs("hosts", 6) { string(RecipeReading.host(it.asText())) ?: RecipeJson.Null }
    }

    @Test
    fun `a page's JSON-LD becomes a document`() {
        for (c in root.cases("jsonld", 19)) {
            val blocks = c.items("blocks").map { it.asSource() }
            assertSame(c["expect"], written(RecipeReading.document(blocks, c.text("url"))), c.text("case"))
        }
    }

    private fun draft(e: RecipeJson) =
        RecipeDocument.StepDraft(
            text = e.text("text").orEmpty(),
            section = e.text("section"),
            minutes = e.number("minutes"),
            handsOn = e.flag("handsOn"),
            after = if ((e as RecipeJson.Obj)["after"] == null) null else e.strings("after"),
            equipment = e.strings("equipment"),
        )

    private fun edit(e: RecipeJson): Edit {
        val id = e.text("id").orEmpty()
        val line = e.text("line").orEmpty()
        val section = e.text("section")
        val to = e.number("to") ?: 0
        val at = e.number("at")
        return when (val op = e.text("op")) {
            "title" -> Edit.Title(e.text("title").orEmpty())
            "servings" -> Edit.Servings(e.number("servings"), e.text("text"))
            "times" -> Edit.Times(e.number("prep"), e.number("cook"))
            "dietary" -> Edit.Dietary(e.strings("notes"))
            "addIngredient" -> Edit.AddIngredient(line, section, at)
            "setIngredient" -> Edit.SetIngredient(id, line, section, e.flag("optional"), e.text("note"))
            "moveIngredient" -> Edit.MoveIngredient(id, to)
            "removeIngredient" -> Edit.RemoveIngredient(id)
            "addStep" -> Edit.AddStep(draft(e), at)
            "setStep" -> Edit.SetStep(id, draft(e))
            "moveStep" -> Edit.MoveStep(id, to)
            "removeStep" -> Edit.RemoveStep(id)
            else -> error("unknown op $op")
        }
    }

    @Test
    fun edits() {
        for (c in root.cases("edits", 26)) {
            val name = c.text("case")
            var doc = document(c["doc"])
            var refused: RecipeDocument.EditError? = null
            for (e in c.items("edits")) {
                if (refused != null) break
                when (val result = doc.applying(edit(e))) {
                    is RecipeDocument.EditResult.Done -> doc = result.document
                    is RecipeDocument.EditResult.Refused -> refused = result.error
                }
            }
            assertEquals(c.text("error"), refused?.id, name)
            val expected = (c as RecipeJson.Obj)["expect"]
            if (expected != null) assertSame(expected, written(doc), name)
        }
    }

    @Test
    fun `dishes become cooking steps or questions`() {
        for (c in root.cases("cooking", 3)) {
            val name = c.text("case")
            val dishes = c.items("dishes").map { RecipeCooking.Dish(it.text("key")!!, document(it["doc"])) }
            val outcome = RecipeCooking.steps(dishes)

            fun strings(values: List<String>) = RecipeJson.Arr(values.map { RecipeJson.Str(it) })
            val steps =
                outcome.steps.map {
                    obj(
                        "id" to string(it.id),
                        "dish" to string(it.dish),
                        "minutes" to int(it.minutes),
                        "handsOn" to RecipeJson.Bool(it.handsOn),
                        "after" to strings(it.after),
                        "equipment" to strings(it.equipment),
                    )
                }
            val questions =
                outcome.questions.map { q ->
                    val times = q.suggestions.map { RecipeJson.Arr(listOf(int(it.low), int(it.high))) }
                    RecipeJson.Arr(
                        listOf(RecipeJson.Str(q.dish), string(q.step) ?: RecipeJson.Null, RecipeJson.Str(q.kind.id), RecipeJson.Arr(times)),
                    )
                }
            assertSame(c["expect"], obj("steps" to RecipeJson.Arr(steps), "questions" to RecipeJson.Arr(questions)), name)
            if (outcome.steps.isNotEmpty()) {
                val input =
                    CookPlan.Input(outcome.steps, listOf("A"), 1_000_000, 0, mapOf("oven" to 1, "hob" to 4))
                assertNull(CookPlan.validate(input), name)
            }
        }
    }

    /** The same made-up hostile input as iOS's `check-recipe-document.sh`, compared by an FNV-1a hash of what comes back. */
    @Test
    fun `generated input reads the same on both platforms`() {
        for (c in root.cases("generated", 3)) {
            assertEquals(c.text("hash"), generated(c.text("kind")!!, c.number("count")!!), c.text("kind"))
        }
    }

    private val pieces =
        listOf(
            "{",
            "}",
            "[",
            "]",
            ",",
            ":",
            "\"",
            "\\",
            "\\u",
            "d83d",
            "de00",
            " ",
            "\n",
            "0",
            "1",
            "2",
            "12",
            ".",
            "-",
            "/",
            "e",
            "true",
            "null",
            "\"version\"",
            "\"title\"",
            "\"steps\"",
            "\"id\"",
            "\"text\"",
            "½",
            "é",
            "e\u0301",
            "\uD83D\uDE00",
            "hour",
            "hr",
            "h",
            "min",
            "m",
            "and",
            "a",
            "half",
            "an",
            "to",
            "or",
            "–",
            "&",
            "amp;",
            "#x41;",
            "<br>",
            "<",
            ">",
            "PT",
            "P",
            "H",
            "M",
            "D",
            "T",
            "serves",
            "inch",
        )

    private fun generated(
        kind: String,
        count: Int,
    ): String {
        var seed = 2027uL

        fun random(below: Int): Int {
            seed = seed * 6_364_136_223_846_793_005uL + 1_442_695_040_888_963_407uL
            return ((seed shr 33) % below.toULong()).toInt()
        }
        var hash = 1_469_598_103_934_665_603uL

        fun add(text: String) {
            for (byte in (text + "\u0001").toByteArray(Charsets.UTF_8)) {
                hash = (hash xor byte.toUByte().toULong()) * 1_099_511_628_211uL
            }
        }

        fun words(): String = buildString { repeat(1 + random(24)) { append(pieces[random(pieces.size)]) } }

        fun line() = RecipeJson.Str(words())
        repeat(count) {
            when (kind) {
                "string" -> add(RecipeJson.parse("\"" + words() + "\"", 10_000)?.text ?: "-")
                "reading" -> {
                    val text = words()
                    add(RecipeReading.durations(text).joinToString(";") { "${it.low},${it.high},${it.text}" })
                    add(RecipeReading.lines(text).joinToString("\n"))
                    add(RecipeReading.isoMinutes(text)?.toString() ?: "-")
                    add(RecipeReading.servings(listOf(text))?.toString() ?: "-")
                }
                else -> {
                    // A page's recipe with made-up words: read, written, read back and given to V1.
                    val name = line()
                    val ingredients = listOf(line(), RecipeJson.Str(random(2000).toString() + " " + words()), line())
                    val instructions = listOf(line(), line())
                    val recipe =
                        obj(
                            "@type" to string("Recipe"),
                            "name" to name,
                            "recipeIngredient" to RecipeJson.Arr(ingredients),
                            "recipeInstructions" to RecipeJson.Arr(instructions),
                            "recipeYield" to line(),
                            "prepTime" to line(),
                        )
                    val text = RecipeReading.document(listOf(recipe.text), words())?.encoded()
                    add(text ?: "-")
                    val again = text?.let(RecipeDocument::decode)
                    add(again?.encoded() ?: "-")
                    add(
                        again
                            ?.plain
                            ?.ingredients
                            .orEmpty()
                            .joinToString("\n"),
                    )
                }
            }
        }
        return hash.toString(16)
    }

    @Test
    fun `what is too big is refused, not cut`() {
        val long = "x".repeat(RecipeDocument.MAX_INGREDIENT_LINE + 1)
        val plain = RecipeDocument.Plain("")
        assertNull(RecipeDocument.from(plain.copy(ingredients = listOf(long))))
        assertNull(RecipeDocument.from(plain.copy(ingredients = List(RecipeDocument.MAX_INGREDIENTS + 1) { "salt" })))
        assertNull(RecipeDocument.from(plain.copy(instructions = List(200) { "x".repeat(9000) })))
        assertNull(RecipeJson.parse("[".repeat(100_000), 1_000_000))
        assertNull(RecipeJson.parse("[" + "0,".repeat(RecipeJson.MAX_VALUES) + "0]", 1_000_000))
        val recipe = "{\"@type\":\"Recipe\",\"name\":\"n\",\"recipeIngredient\":[\""
        assertNull(RecipeReading.document(listOf("$recipe$long\"]}"), null))
        val lots = "salt\",\"".repeat(RecipeDocument.MAX_INGREDIENTS) + "salt\"]}"
        assertNull(RecipeReading.document(listOf(recipe + lots), null))
        assertEquals(1, RecipeReading.lines("<a".repeat(45_000)).size)
        assertEquals(0, RecipeReading.lines("x".repeat(RecipeReading.MAX_FIELD_LENGTH + 1)).size)
        assertEquals(RecipeReading.MAX_DURATIONS, RecipeReading.durations("1 min ".repeat(100)).size)
    }
}
