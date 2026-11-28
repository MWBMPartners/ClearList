package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** TripVectors.json ([TripVectors.JSON]), read as iOS's TripVectors (TripDaysTests.swift) reads it. */
internal object TripVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(TripVectors.JSON).jsonObject }

    fun rows(
        section: String,
        key: String? = null,
    ): List<JsonObject> {
        val array = if (key == null) root.getValue(section) else root.getValue(section).jsonObject.getValue(key)
        return array.jsonArray.map { it.jsonObject }
    }

    fun time(key: String): List<JsonObject> = rows("time", key)

    fun zone(id: String): ZoneId = ZoneId.of(id)

    fun instant(text: String): Instant = Instant.parse(text)
}

internal fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

internal fun JsonObject.stringOrNull(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull

internal fun JsonObject.intOrNull(key: String): Int? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull

internal fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

/**
 * Ports of iOS TripDaysTests (ClearlistTests/TripDaysTests.swift), under the same names, against the same vectors
 * (docs/plans/designs/M5-trips.md §5). They run on ART through `:compat:device` too.
 */
class TripTimeTest {
    private fun zone(row: JsonObject): ZoneId = TripVectorFile.zone(row.string("zone"))

    private fun days(row: JsonObject): List<String> {
        val zone = zone(row)
        val start = TripTime.noon(row.string("startDay"), zone)
        val end = TripTime.noon(row.string("endDay"), zone)
        return TripTime.days(start, end, zone)
    }

    private fun dayRows(vararg names: String): List<JsonObject> = TripVectorFile.time("days").filter { it.string("name") in names }

    private fun checkInstants(vararg names: String) {
        for (row in TripVectorFile.time("instant").filter { it.string("name") in names }) {
            val expected = row.stringOrNull("expect")?.let(TripVectorFile::instant)
            assertEquals(
                expected,
                TripTime.instant(row.string("day"), row.getValue("minute").jsonPrimitive.int, zone(row)),
                row.string("name"),
            )
        }
    }

    /** iOS `daysComeFromTheStopsRangeInItsZone`. */
    @Test
    fun `days come from the stops range in its zone`() {
        for (row in dayRows("days", "one day")) assertEquals(row.strings("expect"), days(row), row.string("name"))
        assertEquals(4, days(dayRows("days")[0]).size)
    }

    /** iOS `dstDaysAreStillOneDayEach`. */
    @Test
    fun `DST days are still one day each`() {
        for (row in dayRows("spring forward", "fall back")) {
            assertEquals(row.strings("expect"), days(row), row.string("name"))
            assertEquals(3, days(row).size)
        }
    }

    /** iOS `theSameInstantIsADifferentDayInOtherZones`. */
    @Test
    fun `the same instant is a different day in other zones`() {
        for (row in TripVectorFile.time("localDate")) {
            assertEquals(row.string("expect"), TripTime.localDate(TripVectorFile.instant(row.string("instant")), zone(row)), "$row")
        }
    }

    /** iOS `minutesOfTheDayAreLocalWallMinutes`. */
    @Test
    fun `minutes of the day are local wall minutes`() {
        for (row in TripVectorFile.time("minuteOfDay")) {
            val minute = TripTime.minuteOfDay(TripVectorFile.instant(row.string("instant")), zone(row))
            assertEquals(row.intOrNull("expect"), minute, "$row")
        }
    }

    /** iOS `localTimesThatDontExistMoveForward`. */
    @Test
    fun `local times that do not exist move forward`() = checkInstants("gap", "midnight before the gap", "plain")

    /** iOS `repeatedLocalTimesTakeTheFirst`. */
    @Test
    fun `repeated local times take the first`() = checkInstants("repeat")

    /** iOS `halfHourDSTZones`. */
    @Test
    fun `half hour DST zones`() = checkInstants("half-hour DST")

    /** iOS `rangesAreStoredAtLocalNoon`. */
    @Test
    fun `ranges are stored at local noon`() {
        checkInstants("noon", "noon London", "not a date", "not a date either")
        val tokyo = TripVectorFile.zone("Asia/Tokyo")
        val noon = checkNotNull(TripTime.noon("2026-06-02", tokyo))
        assertEquals("2026-06-02", TripTime.localDate(noon, tokyo))
        assertEquals("2026-06-01", TripTime.localDate(noon, TripVectorFile.zone("Pacific/Honolulu")))
        // Noon survives a zone error of up to 11 hours without changing the date.
        assertEquals("2026-06-02", TripTime.localDate(noon.minusSeconds(11 * 3600), tokyo))
        assertEquals("2026-06-02", TripTime.localDate(noon.plusSeconds(11 * 3600), tokyo))
    }

    /** iOS `dayNumbersCountFromTheTripsFirstDay`. */
    @Test
    fun `day numbers count from the trips first day`() {
        for (row in TripVectorFile.time("dayNumber")) {
            assertEquals(row.intOrNull("expect"), TripTime.dayNumber(row.string("day"), row.strings("days")), "$row")
        }
    }

    /** iOS `tripDaysAreTheSortedUnion`. */
    @Test
    fun `trip days are the sorted union`() {
        val row =
            TripVectorFile.root
                .getValue("time")
                .jsonObject
                .getValue("tripDays")
                .jsonObject
        val nodes = row.getValue("nodes").jsonArray.map { node -> (node as JsonArray).map { it.jsonPrimitive.content } }
        assertEquals(row.strings("expect"), TripTime.tripDays(nodes))
        assertEquals(emptyList(), TripTime.tripDays(emptyList()))
    }

    /** iOS `movingKeepsTheTimeOfDay`. */
    @Test
    fun `moving keeps the time of day`() {
        for (row in TripVectorFile.time("moveTime")) {
            val moved =
                TripTime.moveTime(
                    TripVectorFile.instant(row.string("instant")),
                    TripVectorFile.zone(row.string("from")),
                    row.string("toDay"),
                    TripVectorFile.zone(row.string("to")),
                )
            assertEquals(row.stringOrNull("expect"), moved?.toString(), row.string("name"))
        }
    }

    /** iOS `rezoningKeepsWallClockTimes`. */
    @Test
    fun `rezoning keeps wall clock times`() {
        for (row in TripVectorFile.time("rezone")) {
            val moved =
                TripTime.rezone(
                    TripVectorFile.instant(row.string("instant")),
                    TripVectorFile.zone(row.string("from")),
                    TripVectorFile.zone(row.string("to")),
                )
            assertEquals(row.stringOrNull("expect"), moved?.toString(), row.string("name"))
        }
    }

    /** iOS `stopsWithoutDatesHaveNoDays`. */
    @Test
    fun `stops without dates have no days`() {
        val london = TripVectorFile.zone("Europe/London")
        assertEquals(emptyList(), TripTime.days(null, null, london))
        assertEquals(emptyList(), TripTime.days(null, Instant.now(), london))
    }

    /** iOS `daysAreCappedAt92`. */
    @Test
    fun `days are capped at 92`() {
        val row = dayRows("limit")[0]
        val all = days(row)
        assertEquals(row.intOrNull("count"), all.size)
        assertEquals(row.stringOrNull("first"), all.first())
        assertEquals(row.stringOrNull("last"), all.last())
        val now = Instant.now()
        assertEquals(92, TripTime.days(now, now.plusSeconds(400 * 86_400L), zone(row)).size)
    }

    @Test
    fun `the vector file is the one iOS reads`() {
        // TripVectorsSourcesTest compares the text; this pins that the file parses and carries every section.
        assertEquals(setOf("about", "time", "parser", "reflow", "shrink"), TripVectorFile.root.keys)
        assertEquals(JsonPrimitive("R1"), TripVectorFile.rows("reflow")[0].getValue("id"))
    }
}
