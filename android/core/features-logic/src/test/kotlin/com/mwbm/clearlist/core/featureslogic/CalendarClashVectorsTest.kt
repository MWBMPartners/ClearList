package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ios/ClearlistTests/CalendarClashVectors.json, shared with the iPhone. */
class CalendarClashVectorsTest {
    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long

    @Test
    fun `every clash vector`() {
        val cases = VectorCases.read("CalendarClashVectors.json")
        assertTrue(cases.size >= 17)
        for (case in cases) {
            val name = case.text("name")
            val draft = case.obj("draft")!!
            val found =
                CalendarClash.check(
                    ClashDraft(draft.text("title")!!, draft.number("start"), draft.number("end"), draft.flag("allDay")),
                    case.objects("events").map {
                        ClashEvent(
                            it.text("id")!!,
                            it.text("title")!!,
                            it.number("start"),
                            it.number("end"),
                            it.flag("allDay"),
                            it.flag("busy"),
                            it.flag("declined"),
                            it.flag("cancelled"),
                        )
                    },
                )
            val expected = case.obj("expected")!!
            val already =
                expected
                    .getValue("already")
                    .takeIf { it != JsonNull }
                    ?.jsonPrimitive
                    ?.content
            assertEquals(already, found.already?.id, name)
            assertEquals(expected.getValue("clashes").jsonArray.map { it.jsonPrimitive.content }, found.clashes.map { it.id }, name)
        }
    }

    @Test
    fun `punctuation and accents are aside, vowel marks are not`() {
        fun already(
            a: String,
            b: String,
        ) = CalendarClash.check(ClashDraft(a, 0, 3600, false), listOf(ClashEvent("e", b, 0, 3600, false))).already?.id
        assertEquals("e", already("Sam's café: 1-2-1", "sams CAFE 121"))
        assertNull(already("की", "का"))
        assertNull(already("!!!", "!!!"))
    }
}
