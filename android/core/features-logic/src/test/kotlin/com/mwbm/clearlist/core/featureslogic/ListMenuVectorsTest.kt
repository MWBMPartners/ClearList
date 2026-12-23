package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the menu says a list is for, and the sensitive check under it: the same cases as the iPhone's and the server's. */
class ListMenuVectorsTest {
    @Test
    fun `every vector`() = UniversalVectors.check("ListMenuVectors.json", 20, ::answer)

    private fun answer(o: JsonObject): JsonObject =
        json(
            "words" to
                ListMenu.words(
                    o.text("name")!!,
                    o.text("purpose"),
                    strings(o, "about"),
                    o.objects("items").map {
                        PurposeItem(
                            it.text("title")!!,
                            chosen = it["chosen"]?.jsonPrimitive?.booleanOrNull ?: false,
                            belongs = strings(it, "belongs"),
                        )
                    },
                    o.text("language")!!,
                ),
        )

    private fun strings(
        o: JsonObject,
        key: String,
    ): List<String> = (o[key] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }

    @Test
    fun `the sensitive check is the server's`() {
        val cases = VectorCases.read("SensitiveWordsVectors.json")
        assertTrue(cases.size >= 25)
        for (case in cases) {
            val text = case.text("text")!!
            assertEquals(case["held"]!!.jsonPrimitive.booleanOrNull, SensitiveWords.isHeld(text), text)
        }
    }
}
