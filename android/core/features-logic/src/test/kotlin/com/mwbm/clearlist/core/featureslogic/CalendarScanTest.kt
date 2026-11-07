package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Android's calendar read as iOS's travel scan reads EventKit's (ServicesTravelDetectionService.swift:84-128). */
class CalendarScanTest {
    private val london = ZoneId.of("Europe/London")

    private fun local(text: String) = LocalDateTime.parse(text).atZone(london).toInstant()

    /** Midnight UTC on [day], as Android keeps an all-day event's days. */
    private fun utcDay(day: String) = Instant.parse("${day}T00:00:00Z").toEpochMilli()

    @Test
    fun `the window runs sixty calendar days from now, across the clocks changing`() {
        val now = local("2026-10-20T09:30:00")
        val window = CalendarScan.window(now, london)
        assertEquals(now, window.start)
        // 19 December 09:30 in London: 60 days and an hour (the clocks went back on 25 October).
        assertEquals(local("2026-12-19T09:30:00"), window.endInclusive)
    }

    @Test
    fun `only calendars the person can add to are scanned`() {
        // CAL_ACCESS_READ (200: birthdays, holidays, subscriptions), FREEBUSY (100), CONTRIBUTOR (500), EDITOR (600), OWNER (700).
        assertFalse(CalendarScan.isScanned(100))
        assertFalse(CalendarScan.isScanned(200))
        assertTrue(CalendarScan.isScanned(500))
        assertTrue(CalendarScan.isScanned(600))
        assertTrue(CalendarScan.isScanned(700))
    }

    @Test
    fun `an all-day event runs from midnight on its first day to 23 59 59 on its last, in the device's zone`() {
        val (start, end) = CalendarScan.eventTimes(utcDay("2026-07-15"), utcDay("2026-07-16"), allDay = true, london)
        assertEquals(local("2026-07-15T00:00:00"), start)
        assertEquals(local("2026-07-15T23:59:59"), end)
        // So a one-day entry with no place is a day marker, as iOS's own test has it (Cycle1HomeTests).
        assertTrue(TravelDetection.isDayMarker(true, "", start, end, london))

        val (from, to) = CalendarScan.eventTimes(utcDay("2026-11-12"), utcDay("2026-11-17"), allDay = true, london)
        assertEquals(local("2026-11-12T00:00:00"), from)
        assertEquals(local("2026-11-16T23:59:59"), to)
        assertFalse(TravelDetection.isDayMarker(true, "", from, to, london))
    }

    @Test
    fun `a timed event keeps its times, and an end before its start is its start`() {
        val begin = Instant.parse("2026-11-12T06:40:00Z")
        val end = Instant.parse("2026-11-12T09:15:00Z")
        assertEquals(begin to end, CalendarScan.eventTimes(begin.toEpochMilli(), end.toEpochMilli(), allDay = false, london))
        assertEquals(begin to begin, CalendarScan.eventTimes(begin.toEpochMilli(), begin.toEpochMilli() - 1, allDay = false, london))
        // An all-day event with no length still covers its day.
        val (start, endOfDay) = CalendarScan.eventTimes(utcDay("2026-07-15"), utcDay("2026-07-15"), allDay = true, london)
        assertEquals(local("2026-07-15T23:59:59"), endOfDay)
        assertEquals(local("2026-07-15T00:00:00"), start)
    }

    @Test
    fun `a calendar flight becomes a trip with iOS's guesses, and a one-day reminder doesn't`() {
        val (start, end) = CalendarScan.eventTimes(utcDay("2026-11-12"), utcDay("2026-11-17"), allDay = true, london)
        val trip =
            assertNotNull(TravelDetection.trip("Flight to Lisbon", "", null, start, end, isAllDay = true, eventId = "42", zone = london))
        assertEquals("Lisbon", trip.destination)
        assertEquals("42", trip.calendarEventId)
        assertEquals(local("2026-11-16T23:59:59"), trip.endDate)
        assertEquals(4, trip.durationDays(london))

        val (day, dayEnd) = CalendarScan.eventTimes(utcDay("2026-11-02"), utcDay("2026-11-03"), allDay = true, london)
        assertNull(TravelDetection.trip("Book flights", null, null, day, dayEnd, isAllDay = true, eventId = "43", zone = london))
    }
}
