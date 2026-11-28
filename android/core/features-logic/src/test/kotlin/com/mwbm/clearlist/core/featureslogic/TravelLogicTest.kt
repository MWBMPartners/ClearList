package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TravelVectors.json ([TravelVectors.JSON]), read as iOS's `TravelVectors` (TravelTests.swift) reads it. */
internal object TravelVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(TravelVectors.JSON).jsonObject }

    fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }

    fun point(value: kotlinx.serialization.json.JsonElement): TravelPoint =
        value.jsonArray.let { TravelPoint(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }

    fun JsonObject.long(key: String): Long? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long

    fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.boolean
}

/**
 * Ports of iOS TravelLogicTests (ClearlistTests/TravelTests.swift), under the same names, against the same vectors
 * (TravelVectors.json). They run on ART through `:compat:device` too.
 */
class TravelLogicTest {
    private val root get() = TravelVectorFile.root

    private fun rows(key: String) = TravelVectorFile.rows(key)

    private fun JsonObject.long(key: String): Long? = with(TravelVectorFile) { long(key) }

    private fun JsonObject.flag(key: String): Boolean = with(TravelVectorFile) { flag(key) }

    private fun JsonObject.text(key: String): String = string(key)

    private fun ints(key: String): List<List<Long>> =
        root.getValue(key).jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.long } }

    @Test
    fun gapsFollowTheVectors() {
        for (row in rows("gaps")) {
            val plans =
                row.getValue("plans").jsonArray.map {
                    val plan = it.jsonObject
                    TravelPlan(
                        plan.text("id"),
                        if (plan.flag("place")) TravelPoint(1.0, 2.0) else null,
                        plan.long("start"),
                        plan.long("end"),
                        plan.flag("crossedOut"),
                        plan["endsElsewhere"]?.let { it.jsonPrimitive.boolean } ?: false,
                    )
                }
            val expected =
                row.getValue("expect").jsonArray.map { pair ->
                    pair.jsonArray.let { TravelPair(it[0].jsonPrimitive.content, it[1].jsonPrimitive.content) }
                }
            assertEquals(expected, TravelGaps.pairs(plans), row.text("name"))
        }
    }

    @Test
    fun minutesRoundUpAndFreeTimeRoundsDown() {
        for (row in ints("minutes")) assertEquals(row[1].toInt(), TravelMath.minutes(row[0]), "${row[0]} s")
        for (row in ints("free")) assertEquals(row[2].toInt(), TravelMath.freeMinutes(row[0], row[1]), "$row")
    }

    @Test
    fun lateAndLeaveByFollowTheVectors() {
        for (row in rows("verdict")) {
            val verdict =
                TravelMath.verdict(
                    row.long("travelMinutes")!!.toInt(),
                    row.long("end"),
                    row.long("nextStart"),
                    row.flag("showsLeaveBy"),
                    row.long("now")!!,
                )
            val expect = row.getValue("expect").jsonObject
            val expected =
                when (expect.text("kind")) {
                    "late" -> TravelMath.Verdict.Late(expect.long("value")!!.toInt())
                    "leaveBy" -> TravelMath.Verdict.LeaveBy(expect.long("value")!!)
                    else -> TravelMath.Verdict.None
                }
            assertEquals(expected, verdict, row.text("name"))
        }
    }

    @Test
    fun leaveByShowsOnlyDuringTheTrip() {
        for (row in rows("showsLeaveBy")) {
            assertEquals(
                row.flag("expect"),
                TravelMath.showsLeaveBy(row.text("day"), row.text("today"), row.stringOrNull("first"), row.stringOrNull("last")),
                "$row",
            )
        }
    }

    @Test
    fun cacheKeysFollowTheVectors() {
        for (row in root.getValue("coordinate").jsonArray) {
            val pair = row.jsonArray
            assertEquals(pair[1].jsonPrimitive.content, TravelKey.coordinate(pair[0].jsonPrimitive.double), "${pair[0]}")
        }
        for (row in rows("hourOfWeek")) {
            assertEquals(
                row.long("expect")!!.toInt(),
                TravelKey.hourOfWeek(row.long("epoch")!!, ZoneId.of(row.text("zone"))),
                row.text("name"),
            )
        }
        for (row in rows("key")) {
            val key =
                TravelKey.key(
                    TravelVectorFile.point(row.getValue("from")),
                    TravelVectorFile.point(row.getValue("to")),
                    TravelMode.fromRaw(row.text("mode"))!!,
                    row.long("departure"),
                    ZoneId.of(row.text("zone")),
                )
            assertEquals(row.text("expect"), key)
        }
    }

    @Test
    fun batchesGroupByOriginModeAndHourUpToTen() {
        for (row in rows("batches")) {
            val requests =
                row.getValue("requests").jsonArray.map {
                    val request = it.jsonObject
                    TravelRequest(
                        request.text("id"),
                        TravelVectorFile.point(request.getValue("from")),
                        TravelPoint(0.0, 0.0),
                        TravelMode.fromRaw(request.text("mode"))!!,
                        request.long("departure"),
                    )
                }
            val expected = row.getValue("expect").jsonArray.map { batch -> batch.jsonArray.map { it.jsonPrimitive.content } }
            assertEquals(expected, TravelBatcher.batches(requests).map { batch -> batch.map { it.key } }, row.text("name"))
        }
    }

    @Test
    fun theQueueDebouncesAndReplaces() {
        for (row in rows("queue")) {
            val queue = TravelQueue()

            fun request(key: String) = TravelRequest(key, TravelPoint(0.0, 0.0), TravelPoint(1.0, 1.0), TravelMode.WALK, null)
            for (element in row.getValue("steps").jsonArray) {
                val step = element.jsonObject
                when (step.text("op")) {
                    "add" -> queue.add(step.text("slot"), request(step.text("key")), step.long("at")!!)
                    "take" ->
                        assertEquals(
                            step.getValue("expect").jsonArray.map { it.jsonPrimitive.content },
                            queue.take(step.long("at")!!).map { it.first },
                            "$step",
                        )
                    else -> assertEquals(step.long("expect"), queue.nextReadyAt, "$step")
                }
            }
        }
    }

    @Test
    fun aQueuedRequestCanBeTakenBackAndADeferralNeverOverwrites() {
        fun request(key: String) = TravelRequest(key, TravelPoint(0.0, 0.0), TravelPoint(1.0, 1.0), TravelMode.WALK, null)
        val queue = TravelQueue()
        queue.add("s", request("k1"), 0)
        queue.remove("s", request("other"))
        assertEquals(false, queue.isEmpty, "Only the request the slot holds can be taken back")
        queue.remove("s", request("k1"))
        assertEquals(true, queue.isEmpty)
        queue.add("s", request("new"), 0)
        queue.defer("s", request("old"), 50_000)
        assertEquals(1_000L, queue.nextReadyAt, "A deferred old request does not replace a newer one")
        assertEquals(listOf("new"), queue.take(1_000).map { it.second.key })
        queue.defer("s", request("old"), 50_000)
        assertEquals(50_000L, queue.nextReadyAt, "An empty slot takes the deferral")
    }

    @Test
    fun walkingIsOneKeyAllWeek() {
        val a = TravelPoint(51.5, -0.1)
        val b = TravelPoint(51.6, -0.2)
        val zone = ZoneId.of("Europe/London")
        assertEquals(
            TravelRequests.of(a, b, TravelMode.WALK, 1_800_003_600, zone).key,
            TravelRequests.of(a, b, TravelMode.WALK, 1_800_090_000, zone).key,
        )
        assertEquals(null, TravelRequests.of(a, b, TravelMode.WALK, 1_800_003_600, zone).departure)
        assertEquals(
            false,
            TravelRequests.of(a, b, TravelMode.DRIVE, 1_800_003_600, zone).key ==
                TravelRequests.of(a, b, TravelMode.DRIVE, 1_800_090_000, zone).key,
        )
        assertEquals(
            "v1|drive|51.5000,-0.1000|51.6000,-0.2000|",
            TravelKey.withoutHour(TravelRequests.of(a, b, TravelMode.DRIVE, 1_800_003_600, zone).key),
        )
    }

    @Test
    fun theBudgetAllowsALimitPerMinute() {
        val spec = root.getValue("budget").jsonObject
        val budget = TravelBudget(spec.long("limit")!!.toInt())
        for (element in spec.getValue("steps").jsonArray) {
            val step = element.jsonObject
            val at = step.long("at")!!
            if (step.text("op") == "spend") {
                assertEquals(step.flag("expect"), budget.spend(at), "$step")
            } else {
                assertEquals(step.long("expect"), budget.wait(at), "$step")
            }
        }
    }

    @Test
    fun backoffDoublesUpToFifteenMinutes() {
        for (row in ints("backoff")) assertEquals(row[1], TravelBackoff.delayMs(row[0].toInt()), "${row[0]}")
    }

    @Test
    fun directionsLinks() {
        for (row in rows("directions")) {
            val from = TravelVectorFile.point(row.getValue("from"))
            val to = TravelVectorFile.point(row.getValue("to"))
            val mode = TravelMode.fromRaw(row.text("mode"))!!
            assertEquals(row.text("apple"), TravelDirections.appleMaps(from, to, mode))
            assertEquals(row.text("google"), TravelDirections.googleMaps(from, to, mode))
        }
    }

    @Test
    fun wordsAndModes() {
        assertEquals("14 min", TravelText.time(14))
        assertEquals("1 h 5 min", TravelText.time(65))
        assertEquals("8 min late", TravelText.late(8))
        assertEquals("Leave by 10:42", TravelText.leaveBy("10:42"))
        assertEquals("14 minutes", TravelText.spoken(14))
        assertEquals("1 hour, 5 minutes", TravelText.spoken(65))
        assertEquals("2 hours", TravelText.spoken(120))
        assertEquals(TravelMode.TRANSIT, TravelMode.effective("transit", TravelMode.WALK))
        assertEquals(TravelMode.DRIVE, TravelMode.effective("hover", TravelMode.DRIVE))
        assertEquals(TravelMode.WALK, TravelMode.effective(null, TravelMode.WALK))
        assertEquals(listOf("figure.walk", "car.fill", "tram.fill"), TravelMode.entries.map(TravelText::symbol))
        assertEquals(
            "14 minutes walking to Tower of London; leave by 10:42",
            TravelText.sentence(14, TravelMode.WALK, "Tower of London", TravelMath.Verdict.LeaveBy(0), "10:42", false),
        )
        assertEquals(
            "37 minutes walking to West End show; 7 minutes late",
            TravelText.sentence(37, TravelMode.WALK, "West End show", TravelMath.Verdict.Late(7), null, false),
        )
        assertEquals(
            "Directions by public transport to Dinner",
            TravelText.sentence(null, TravelMode.TRANSIT, "Dinner", TravelMath.Verdict.None, null, true),
        )
        assertEquals(
            "5 minutes driving to A; last known",
            TravelText.sentence(5, TravelMode.DRIVE, "A", TravelMath.Verdict.None, null, true),
        )
    }

    /** M9b §1.9: the "none" gap value, on the vector rows that carry `endsElsewhere` (iOS `noneEndsTheGapAfterAPlan`). */
    @Test
    fun `none ends the gap after a plan`() {
        val rows = rows("gaps").filter { row -> row.getValue("plans").jsonArray.any { it.jsonObject["endsElsewhere"] != null } }
        assertTrue(rows.size >= 3, "The vectors carry the none cases")
        val a = TravelPlan("a", TravelPoint(1.0, 2.0), null, null, endsElsewhere = true)
        val b = TravelPlan("b", TravelPoint(3.0, 4.0), null, null)
        val c = TravelPlan("c", TravelPoint(5.0, 6.0), null, null)
        assertEquals(listOf(TravelPair("b", "c")), TravelGaps.pairs(listOf(a, b, c)))
        assertEquals(listOf(TravelPair("b", "a")), TravelGaps.pairs(listOf(b, a, c)), "The gap before it stays")
    }

    /**
     * M9b §1.9: "none" is stored on the earlier plan, syncs as a word, and is not a mode, so no request exists for it (iOS
     * `noneModeHasNoRequest`).
     */
    @Test
    fun `none mode has no request`() {
        val a =
            ListItem(
                name = "Flight",
                place = Place(name = "LHR", latitude = 51.47, longitude = -0.45),
                travelModeToNext = TravelMode.NO_GAP,
            )
        val b = ListItem(name = "Hotel", place = Place(name = "Hotel", latitude = 51.5, longitude = -0.1))
        assertEquals("none", TravelMode.NO_GAP)
        assertNull(TravelMode.fromRaw(TravelMode.NO_GAP), "It is not a mode")
        assertEquals(TravelMode.DRIVE, TravelMode.effective(a.travelModeToNext, TravelMode.DRIVE))
        assertEquals("none", ServerBounds.travelMode(a.travelModeToNext), "The wire rule lets it through")
        assertTrue(TripPlanEdits.travelPlan(a).endsElsewhere)
        assertFalse(TripPlanEdits.travelPlan(b).endsElsewhere)
        val walking = a.copy(travelModeToNext = TravelMode.WALK.raw)
        assertFalse(TripPlanEdits.travelPlan(walking).endsElsewhere)
        assertTrue(TravelGaps.pairs(listOf(a, b).map(TripPlanEdits::travelPlan)).isEmpty())
    }
}
