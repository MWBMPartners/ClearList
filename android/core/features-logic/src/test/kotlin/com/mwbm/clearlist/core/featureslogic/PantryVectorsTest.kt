package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/PantryVectors.json through [Pantry] (iOS `PantryVectorTests`); the words are the screen's tests'. */
class PantryVectorsTest {
    private fun entry(case: JsonObject) = Pantry.Entry(case.text("id")!!, case.text("name")!!, case.text("quantity")!!, case.text("day")!!)

    private fun cases(section: String) = VectorCases.read("PantryVectors.json", section).also { check(it.isNotEmpty()) }

    @Test
    fun `an entry is trimmed and cut`() {
        for (case in cases("made")) {
            val given = entry(case.obj("in")!!)
            val made = Pantry.entry(given.id, given.name, given.quantity, given.day)
            assertEquals(case.obj("expect")?.let(::entry), made, case.text("name"))
        }
    }

    @Test
    fun `saving adds or changes, by name`() {
        for (case in cases("saving")) {
            val got = Pantry.sorted(Pantry.saving(entry(case.obj("save")!!), case.objects("entries").map(::entry)))
            assertEquals(case.objects("expect").map(::entry), got, case.text("name"))
        }
    }

    @Test
    fun `what is at home`() {
        for (case in cases("have")) {
            val names = case.getValue("names").jsonArray.map { it.jsonPrimitive.content }
            val got = Pantry.have(names, case.objects("entries").map(::entry), case.text("today")!!)
            val want = case.obj("expect")!!.mapValues { it.value.jsonPrimitive.content }
            assertEquals(want, got.mapValues { it.value.id }, case.text("name"))
        }
    }

    @Test
    fun `how old`() {
        for (case in cases("words")) {
            val given = entry(case.obj("entry")!!)
            val today = case.text("today")!!
            assertEquals(case.getValue("days").jsonPrimitive.int, Pantry.age(given, today), case.text("name"))
            assertEquals(case.getValue("old").jsonPrimitive.boolean, Pantry.isOld(given, today), case.text("name"))
        }
    }
}
