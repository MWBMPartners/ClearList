package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ports of iOS ReflowTests (ClearlistTests/ReflowTests.swift), under the same names, against the same vectors
 * (docs/plans/designs/M5-trips.md §7.5): R1..R14 and R16..R18 (R15 is `movingKeepsTheTimeOfDay` in [TripTimeTest]). They
 * run on ART through `:compat:device` too.
 */
class ReflowTest {
    /** A vector's time: "HH:mm" local on its day, or a full UTC instant. */
    private fun epoch(
        text: String,
        day: String,
        zone: ZoneId,
    ): Long {
        if ('T' in text) return TripVectorFile.instant(text).epochSecond
        val (hour, minute) = text.split(":").map { it.toInt() }
        return checkNotNull(TripTime.instant(day, hour * 60 + minute, zone)).epochSecond
    }

    private fun slot(
        json: JsonObject,
        day: String,
        zone: ZoneId,
    ): PlanSlot =
        PlanSlot(
            id = json.string("id"),
            sortOrder = json.intOrNull("sort") ?: 0,
            start = json.stringOrNull("start")?.let { epoch(it, day, zone) },
            end = json.stringOrNull("end")?.let { epoch(it, day, zone) },
            duration = json.intOrNull("dur"),
            crossedOut = json["crossed"]?.jsonPrimitive?.content == "true",
        )

    /** Runs the vector's change and checks the day after: order, times, the slots to write and where it stopped. */
    private fun run(id: String) {
        val row = TripVectorFile.rows("reflow").first { it.string("id") == id }
        val zone = TripVectorFile.zone(row.string("zone"))
        val day = row.string("day")
        val enabled = row.getValue("enabled").jsonPrimitive.content == "true"
        var slots = row.getValue("before").jsonArray.map { slot(it.jsonObject, day, zone) }
        val op = row.getValue("op").jsonObject
        val result =
            when (op.string("kind")) {
                "change" -> {
                    val target = op.string("changed")
                    val index = slots.indexOfFirst { it.id == target }
                    val old = slots[index]
                    val set = op.getValue("set").jsonObject
                    slots =
                        slots.toMutableList().also {
                            it[index] =
                                old.copy(
                                    end = set.stringOrNull("end")?.let { text -> epoch(text, day, zone) } ?: old.end,
                                    duration = set.intOrNull("dur") ?: old.duration,
                                )
                        }
                    val before = old.planEnd?.let { PlanSpan(checkNotNull(old.start), it) }
                    Reflow.apply(slots, target, before, enabled, zone)
                }
                "arrive" -> {
                    val arriving = slot(op.getValue("slot").jsonObject, day, zone)
                    slots = slots + arriving
                    Reflow.apply(slots, arriving.id, null, enabled, zone)
                }
                "reorder" -> Reflow.reorder(slots, op.string("moving"), op.intOrNull("to") ?: 0, enabled, zone)
                else -> DayOrder.normalize(slots).let { Reflow.Result(it, Reflow.changedIds(slots, it)) }
            }
        val expected = row.getValue("after").jsonArray.map { slot(it.jsonObject, day, zone) }
        assertEquals(expected.map { it.id }, result.slots.map { it.id }, "$id order")
        for ((actual, want) in result.slots.zip(expected)) {
            assertEquals(want.start, actual.start, "$id ${want.id} start")
            assertEquals(want.end, actual.end, "$id ${want.id} end")
            assertEquals(want.duration, actual.duration, "$id ${want.id} duration")
            assertEquals(want.crossedOut, actual.crossedOut, "$id ${want.id} crossed out")
        }
        assertTrue(result.slots.withIndex().all { it.index == it.value.sortOrder }, "$id sortOrder is the position")
        assertEquals(row.strings("writes"), result.changed, "$id writes")
        assertEquals(row.stringOrNull("stoppedAt"), result.stoppedAt, "$id stopped at")
    }

    /** iOS `laterPlansShiftByTheChangeOnlyWhenTheyOverlap`. */
    @Test
    fun `later plans shift by the change only when they overlap`() {
        run("R1")
        run("R2")
        run("R3")
    }

    /** iOS `turningReflowOffOnlyChangesThePlan`. */
    @Test
    fun `turning reflow off only changes the plan`() = run("R4")

    /** iOS `anArrivingPlanPushesLaterOnesByTheOverlap`. */
    @Test
    fun `an arriving plan pushes later ones by the overlap`() = run("R5")

    /** iOS `plansThatStartBeforeTheChangeNeverShift`. */
    @Test
    fun `plans that start before the change never shift`() = run("R6")

    /** iOS `untimedPlansKeepTheirPositions`. */
    @Test
    fun `untimed plans keep their positions`() {
        run("R7")
        run("R7b")
    }

    /** iOS `reorderTakesTheSlotAndPushesLaterPlans`. */
    @Test
    fun `reorder takes the slot and pushes later plans`() {
        run("R8")
        run("R9")
    }

    /** iOS `reorderWithReflowOffKeepsTheDropOrderOnTies`. */
    @Test
    fun `reorder with reflow off keeps the drop order on ties`() = run("R10")

    /** iOS `plansWithoutLengthsShiftToThePlansEnd`. */
    @Test
    fun `plans without lengths shift to the plans end`() = run("R11")

    /** iOS `shiftsNeverCrossMidnight`. */
    @Test
    fun `shifts never cross midnight`() = run("R12")

    /** iOS `crossedOutPlansNeverShift`. */
    @Test
    fun `crossed out plans never shift`() = run("R13")

    /** iOS `shiftsAreRealMinutesAcrossAClockChange`. */
    @Test
    fun `shifts are real minutes across a clock change`() {
        run("R14")
        // A displays 00:30-03:00 (GMT then BST): its end is 90 real minutes after its start.
        val london = TripVectorFile.zone("Europe/London")
        val start = TripVectorFile.instant("2026-03-29T00:30:00Z")
        assertEquals(30, TripTime.minuteOfDay(start, london))
        assertEquals(180, TripTime.minuteOfDay(start.plusSeconds(90 * 60), london))
    }

    /** iOS `everyRowOfThePlanIsCovered`. */
    @Test
    fun `every row of the plan is covered`() {
        val ids = TripVectorFile.rows("reflow").map { it.string("id") }
        assertEquals(listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R7b", "R8", "R9", "R10", "R11", "R12", "R13", "R14"), ids)
        assertEquals(listOf("R16", "R17", "R18"), TripVectorFile.rows("shrink").map { it.string("id") })
    }

    private fun shrink(id: String): Pair<JsonObject, StopRange.Shrink> {
        val row = TripVectorFile.rows("shrink").first { it.string("id") == id }
        val plans = row.getValue("plans").jsonArray.map { StopRange.PlanDay(it.jsonObject.string("id"), it.jsonObject.stringOrNull("day")) }
        val result = StopRange.shrink(row.strings("oldDays"), row.strings("newDays"), plans)
        assertEquals(row.strings("removed"), result.removedDays, "$id removed days")
        assertEquals(row.strings("moved"), result.moved.map { it.id }, "$id moved")
        assertEquals(row.stringOrNull("toast"), result.toast, "$id toast")
        return row to result
    }

    /** iOS `shrinkingARangeMovesPlansToIdeasWithUndo`. */
    @Test
    fun `shrinking a range moves plans to ideas with undo`() {
        val (row, result) = shrink("R16")
        // Undo puts each moved plan back on the day it had.
        val original = row.getValue("plans").jsonArray.associate { it.jsonObject.string("id") to it.jsonObject.stringOrNull("day") }
        for (plan in result.moved) assertEquals(original[plan.id], plan.dayDate)
    }

    /** iOS `movingARangeSendsTheDroppedDaysPlansToIdeas`. */
    @Test
    fun `moving a range sends the dropped days plans to ideas`() {
        shrink("R17")
    }

    /** iOS `growingARangeMovesNothing`. */
    @Test
    fun `growing a range moves nothing`() {
        shrink("R18")
    }

    /** iOS `theToastReadsOnePlanOrMany`. */
    @Test
    fun `the toast reads one plan or many`() {
        assertEquals("Moved 1 plan to Ideas", StopRange.movedToIdeas(1))
        assertEquals("Moved 2 plans to Ideas", StopRange.movedToIdeas(2))
    }
}
