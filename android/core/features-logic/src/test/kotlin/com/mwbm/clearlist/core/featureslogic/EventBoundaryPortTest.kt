package com.mwbm.clearlist.core.featureslogic

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Ports of iOS `EventBoundaryTests` (EventBoundaryTests.swift, TB6 IOS-T38): the widget's event countdown changes shape at fixed
 * instants (24 hours before, the event, one hour after), whatever the clock does. iOS `EventPhase.boundaries(of:after:)` and
 * `WidgetListSnapshot.liveEvent(at:)` are Android's [WidgetCountdown.boundaries] and [WidgetCountdown.of] (null once the
 * event's hour is over, as `liveEvent` is nil then).
 */
class EventBoundaryPortTest {
    private fun wall(
        instant: Instant,
        zone: String,
    ): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx", Locale.UK).withZone(ZoneId.of(zone)).format(instant)

    private fun event(
        zone: String,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0,
    ): Instant = LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.of(zone)).toInstant()

    /** "2026-03-29 12:00 +01:00" as an instant. */
    private fun instant(wall: String): Instant {
        val (day, time, offset) = wall.split(" ")
        return OffsetDateTime.parse("${day}T$time:00$offset").toInstant()
    }

    private data class Case(
        val zone: String,
        val before: String,
        val start: String,
        val end: String,
    )

    private val cases =
        listOf(
            // London springs forward at 01:00 UTC on 29 March 2026: the day before noon BST is 11:00 GMT.
            Case("Europe/London", "2026-03-28 11:00 +00:00", "2026-03-29 12:00 +01:00", "2026-03-29 13:00 +01:00"),
            // ... and falls back at 01:00 UTC on 25 October: the day before noon GMT is 13:00 BST.
            Case("Europe/London", "2026-10-24 13:00 +01:00", "2026-10-25 12:00 +00:00", "2026-10-25 13:00 +00:00"),
            // New York springs forward on 8 March 2026 and falls back on 1 November.
            Case("America/New_York", "2026-03-07 11:00 -05:00", "2026-03-08 12:00 -04:00", "2026-03-08 13:00 -04:00"),
            Case("America/New_York", "2026-10-31 13:00 -04:00", "2026-11-01 12:00 -05:00", "2026-11-01 13:00 -05:00"),
            // An event at 00:30 GMT on the spring-forward night: the hour after is 02:30 BST (01:30 UTC).
            Case("Europe/London", "2026-03-28 00:30 +00:00", "2026-03-29 00:30 +00:00", "2026-03-29 02:30 +01:00"),
            // An event at 01:30 BST (the first 01:30) on the fall-back night: an hour later is 01:30 GMT (the second).
            Case("Europe/London", "2026-10-24 01:30 +01:00", "2026-10-25 01:30 +01:00", "2026-10-25 01:30 +00:00"),
        )

    @Test
    fun boundariesAreFixedHoursFromTheEventAcrossClockChanges() {
        for (case in cases) {
            val date = instant(case.start)
            val boundaries = WidgetCountdown.boundaries(date, date.minus(Duration.ofDays(3)))
            assertEquals(3, boundaries.size, "${case.zone} ${case.start}")
            assertEquals(Duration.ofSeconds(86_400), Duration.between(boundaries[0], boundaries[1]))
            assertEquals(Duration.ofSeconds(3_600), Duration.between(boundaries[1], boundaries[2]))
            assertEquals(case.before, wall(boundaries[0], case.zone), "${case.zone} before ${case.start}")
            assertEquals(case.start, wall(boundaries[1], case.zone))
            assertEquals(case.end, wall(boundaries[2], case.zone), "${case.zone} end ${case.start}")
        }
    }

    @Test
    fun theEventAtLocalTimeAlsoGivesTheSameBoundaries() {
        // Built from wall-clock parts (what a person types), then the same three instants read back.
        val london = event("Europe/London", 2026, 3, 29, 12)
        assertEquals(
            listOf("2026-03-28 11:00 +00:00", "2026-03-29 12:00 +01:00", "2026-03-29 13:00 +01:00"),
            WidgetCountdown.boundaries(london, Instant.MIN).map { wall(it, "Europe/London") },
        )
        val ny = event("America/New_York", 2026, 11, 1, 12)
        assertEquals(
            listOf("2026-10-31 13:00 -04:00", "2026-11-01 12:00 -05:00", "2026-11-01 13:00 -05:00"),
            WidgetCountdown.boundaries(ny, Instant.MIN).map { wall(it, "America/New_York") },
        )
    }

    @Test
    fun eachBoundaryIsDroppedOnceItHasPassed() {
        val date = event("Europe/London", 2026, 10, 25, 12)
        val all = WidgetCountdown.boundaries(date, Instant.MIN)
        assertEquals(3, all.size)
        // Inside the final day: two left. At the event: only the end. Exactly at a boundary: it is not "after".
        assertEquals(listOf(date, all[2]), WidgetCountdown.boundaries(date, date.minusSeconds(3_600)))
        assertEquals(listOf(date, all[2]), WidgetCountdown.boundaries(date, all[0]))
        assertEquals(listOf(all[2]), WidgetCountdown.boundaries(date, date))
        assertEquals(emptyList(), WidgetCountdown.boundaries(date, all[2]))
    }

    @Test
    fun theLiveWindowIsOneFixedHourAfterTheEventInAnyZone() {
        for ((zone, parts) in listOf(
            "Europe/London" to listOf(2026, 3, 29, 0, 30),
            "Europe/London" to listOf(2026, 10, 25, 0, 30),
            "America/New_York" to listOf(2026, 3, 8, 1, 30),
            "America/New_York" to listOf(2026, 11, 1, 0, 30),
        )) {
            val (y, m, d, h, minute) = parts
            val date = event(zone, y, m, d, h, minute)
            val id = ZoneId.of(zone)
            // Shown from a month out, through the event, until an hour after it.
            assertEquals(
                WidgetCountdown.Relative::class,
                WidgetCountdown.of(date, date.minus(Duration.ofDays(30)), id)!!::class,
                "$zone $d",
            )
            assertEquals(WidgetCountdown.ItsTime, WidgetCountdown.of(date, date, id))
            assertEquals(WidgetCountdown.ItsTime, WidgetCountdown.of(date, date.plusSeconds(3_599), id))
            assertNull(WidgetCountdown.of(date, date.plusSeconds(3_600), id), "$zone $d over at +1h")
            assertEquals(EventPhase.UPCOMING, EventPhase.of(date, date.minusSeconds(1)))
            assertEquals(EventPhase.CELEBRATING, EventPhase.of(date, date))
            assertEquals(EventPhase.OVER, EventPhase.of(date, date.plusSeconds(3_600)))
        }
        assertNull(WidgetCountdown.of(null, Instant.now()))
    }
}
