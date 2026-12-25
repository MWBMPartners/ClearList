package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.flag
import com.mwbm.clearlist.core.featureslogic.VectorCases.number
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.strings
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/AtHomeVectors.json through [AtHome] (iOS `AtHomeTests`). */
class AtHomeVectorsTest {
    private val today = VectorCases.root("AtHomeVectors.json").text("today")!!

    private fun entry(case: JsonObject) =
        Pantry.Entry(case.text("id")!!, case.text("name")!!, case.text("quantity").orEmpty(), case.text("day")!!, case.flag("gone") == true)

    private fun cases(section: String) = VectorCases.read("AtHomeVectors.json", section).also { check(it.isNotEmpty()) }

    private fun page(case: JsonObject): AtHome.Page {
        val now = LocalDate.parse(today).atTime(12, 0).toInstant(ZoneOffset.UTC)
        val stock =
            case.obj("stock")!!.map { (name, days) ->
                HomeStockFact(name, purchases = days.jsonArray.map { now.minusSeconds(it.jsonPrimitive.int * 86_400L) })
            }
        return AtHome.page(stock, case.objects("entries").map(::entry), now, ZoneOffset.UTC)
    }

    @Test
    fun pages() {
        for (case in cases("pages")) {
            val name = case.text("name")
            val page = page(case)
            assertEquals(case.flag("ready"), page.isReady, name)
            assertEquals(case.strings("enough"), page.enough.map { it.name }.sorted(), name)
            assertEquals(case.strings("low"), page.low.map { it.name }.sorted(), name)
            assertEquals(case.strings("noted"), page.noted.map { it.name }, name)
            assertEquals(page.things.map { it.left }.sortedDescending(), page.things.map { it.left }, "$name: the most left first")
        }
    }

    @Test
    fun recipes() {
        val pages = cases("pages")
        for (case in cases("recipes")) {
            val name = case.text("name")
            val page = page(pages[case.number("page").toInt()])
            val ingredients = case.strings("ingredients")
            val enough = case.obj("enough")!!.mapValues { it.value.jsonPrimitive.content }
            assertEquals(enough, AtHome.enough(ingredients, page, today), name)
            val count = AtHome.toBuy(ingredients, page, today)
            assertEquals(case.getValue("toBuy").jsonPrimitive.intOrNull, count, name)
            assertEquals(case.text("summary"), count?.let(AtHome::summary), name)
        }
    }

    @Test
    fun saying() {
        for (case in cases("saying")) {
            val entries = case.objects("entries").map(::entry)
            val left = Pantry.saying(case.text("say")!!, case.flag("gone")!!, "2026-12-25", "new", entries)
            assertEquals(
                case.objects("left").map { it.text("name") to it.flag("gone") },
                Pantry.sorted(left).map { it.name to it.gone },
                case.text("name"),
            )
        }
    }
}
