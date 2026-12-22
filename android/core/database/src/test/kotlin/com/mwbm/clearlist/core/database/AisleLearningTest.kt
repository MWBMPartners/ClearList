package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Learning a shop's aisle order over many trips, through the app's own aisle memory on Room: every case and floor of
 * ClearlistTests/AisleLearningScenarios.json (made by supabase/eval/learning/aisles.mjs). iOS: AisleLearningTests.swift
 * reads the same file and prints the same table.
 */
@RunWith(AndroidJUnit4::class)
class AisleLearningTest : DatabaseTest() {
    private val all = Json.parseToJsonElement(IosSources.read("ClearlistTests/AisleLearningScenarios.json")).jsonObject
    private val checkpoints = all["checkpoints"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }
    private var made = 0L

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.texts(key: String): List<String> = this[key]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }

    /** A finished trip, as the app records one (`ShoppingTrip.pathToRecord`, then the store). */
    private suspend fun walk(
        memory: RoomAisleMemoryStore,
        store: String,
        aisles: List<String>,
    ) {
        AisleMemory.path(store, aisles, aisles.size, T0.plusSeconds(++made * 3600))?.let { memory.recordPath(it) }
    }

    /** The share, in a hundred, of [route]'s pairs of aisles that the learned order has the same way round. */
    private fun agreement(
        layout: LearnedStoreLayout?,
        route: List<String>,
    ): Int {
        val at =
            layout
                ?.learnedOrder
                .orEmpty()
                .withIndex()
                .associate { it.value to it.index }
        var right = 0
        var pairs = 0
        for (i in route.indices) {
            for (j in i + 1 until route.size) {
                pairs++
                val (a, b) = at[route[i]] to at[route[j]]
                if (a != null && b != null && a < b) right++
            }
        }
        return if (pairs == 0) 0 else right * 100 / pairs
    }

    private fun confident(layout: LearnedStoreLayout?) = layout != null && layout.confidence >= AisleMemory.CONFIDENCE_THRESHOLD

    @Test
    fun `each single behaviour of aisle learning holds, through Room`() =
        runTest {
            val failures = ArrayList<String>()
            for (case in all["cases"]!!.jsonArray.map { it.jsonObject }) {
                val memory = RoomAisleMemoryStore(db)
                // Each case starts with nothing known of its shops.
                case["steps"]!!
                    .jsonArray
                    .mapNotNull { it.jsonObject.text("store") }
                    .distinct()
                    .forEach { memory.deleteLayout(it) }
                for ((n, step) in case["steps"]!!.jsonArray.map { it.jsonObject }.withIndex()) {
                    val store = step.text("store")!!
                    when (step.text("op")) {
                        "trip" -> walk(memory, store, step.texts("aisles"))
                        "forget" -> memory.deleteLayout(store)
                        "expect" -> {
                            val layout = memory.learnedLayout(store)

                            fun fail(what: String) {
                                failures += "${case.text("name")}, step $n: $what"
                            }
                            step["learned"]?.jsonPrimitive?.booleanOrNull?.let {
                                if ((layout != null) !=
                                    it
                                ) {
                                    fail("learned: ${layout != null}")
                                }
                            }
                            step["confident"]?.jsonPrimitive?.booleanOrNull?.let {
                                if (confident(layout) !=
                                    it
                                ) {
                                    fail("confidence ${layout?.confidence}")
                                }
                            }
                            step["trips"]?.jsonPrimitive?.intOrNull?.let {
                                if (layout?.tripCount !=
                                    it
                                ) {
                                    fail("trips: ${layout?.tripCount}")
                                }
                            }
                            step["atLeast"]?.jsonPrimitive?.intOrNull?.let { least ->
                                val got = agreement(layout, step.texts("route"))
                                if (got < least) fail("the route is $got% right, under $least%: ${layout?.learnedOrder}")
                            }
                        }
                    }
                }
            }
            assertEquals(emptyList<String>(), failures)
        }

    @Test
    fun `a shop's route is learned better the more it is walked`() =
        runTest {
            val memory = RoomAisleMemoryStore(db)
            val floors = all["floors"]!!.jsonObject
            val lines =
                arrayListOf(
                    "aisle pairs in the shop's own order, %, after ${checkpoints.joinToString(
                        ", ",
                    )} trips (- none learned, * may sort by it)",
                )
            val failures = ArrayList<String>()
            val held = HashMap<Int, MutableList<Int>>()
            for (shop in all["shops"]!!.jsonArray.map { it.jsonObject }) {
                val name = shop.text("name")!!
                val route = shop.texts("route")
                val trips = shop["trips"]!!.jsonArray.map { trip -> trip.jsonArray.map { it.jsonPrimitive.content } }
                val cells = ArrayList<String>()
                for (count in 0..trips.size) {
                    if (count in checkpoints) {
                        val layout = memory.learnedLayout(name)
                        val got = agreement(layout, route)
                        cells += if (layout == null) "   -" else "%3d".format(got) + if (confident(layout)) "*" else " "
                        if (shop.text("set") == "assert") {
                            held.getOrPut(count) { ArrayList() } += got
                            if (count < AisleMemory.MINIMUM_TRIPS && layout != null) failures += "$name: a route after $count trips"
                            val from = floors["confidentFrom"]!!.jsonPrimitive.intOrNull!!
                            if (count >= from && !confident(layout)) failures += "$name: not sure of its route after $count trips"
                        }
                    }
                    if (count < trips.size) walk(memory, name, trips[count])
                }
                lines += "%-9s|%s".format(shop.text("key"), cells.joinToString(""))
            }
            val mean = checkpoints.associateWith { held.getValue(it).average().toInt() }
            lines += "%-9s|%s".format("ASSERT", checkpoints.joinToString("") { "%3d ".format(mean.getValue(it)) })
            println(lines.joinToString("\n"))
            for ((count, least) in floors["agreement"]!!.jsonObject) {
                val got = mean.getValue(count.toInt())
                if (got <
                    least.jsonPrimitive.intOrNull!!
                ) {
                    failures += "after $count trips the route is $got% right, under the floor of $least%"
                }
            }
            assertEquals(emptyList<String>(), failures)
        }
}
