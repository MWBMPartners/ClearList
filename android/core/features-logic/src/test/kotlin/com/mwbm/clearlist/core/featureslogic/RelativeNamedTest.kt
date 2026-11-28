package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.DAY
import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.HOUR
import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.MINUTE
import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.MONTH
import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.SECOND
import com.mwbm.clearlist.core.featureslogic.RelativeAge.Field.WEEK
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What `Date.formatted(.relative(presentation: .named))` picks (the invite expiry, ViewsShareListSheet.swift:368-371).
 * Every expectation was read from Foundation on macOS 26 (`swift`, the same offsets from Thursday 29 October 2026
 * 00:05:34 in Europe/London, en_GB, whose weeks start on Monday): the words in the comments are what it printed.
 */
class RelativeNamedTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-29T00:05:34Z")

    private fun at(seconds: Long): RelativeNamed = RelativeNamed.of(now.plusSeconds(seconds), now, london, DayOfWeek.MONDAY)

    private val m = 60L
    private val h = 3_600L
    private val d = 86_400L

    @Test
    fun `a new invite's seven days read as next week, and a day less as six days`() {
        assertEquals(RelativeNamed(WEEK, 1), at(7 * d - 1)) // next week
        assertEquals(RelativeNamed(WEEK, 1), at(7 * d - 60)) // next week
        assertEquals(RelativeNamed(WEEK, 1), at(7 * d)) // next week
        assertEquals(RelativeNamed(DAY, 6), at(6 * d + h)) // in 6 days
        assertEquals(RelativeNamed(DAY, 6), at(6 * d + 23 * h)) // in 6 days
        assertEquals(RelativeNamed(WEEK, 1), at(6 * d + 23 * h + 59 * m)) // next week
    }

    @Test
    fun `days count from the start of today`() {
        assertEquals(RelativeNamed(DAY, 2), at(2 * d)) // in 2 days
        assertEquals(RelativeNamed(DAY, 1), at(d + 12 * h)) // tomorrow
        assertEquals(RelativeNamed(DAY, 1), at(d + 23 * h)) // tomorrow
        assertEquals(RelativeNamed(DAY, 2), at(d + 23 * h + 59 * m)) // in 2 days
        assertEquals(RelativeNamed(DAY, 1), at(d)) // tomorrow
        assertEquals(RelativeNamed(DAY, 1), at(d - 1)) // tomorrow
        assertEquals(RelativeNamed(DAY, 2), at(2 * d + 23 * h)) // in 2 days
    }

    @Test
    fun `weeks count from the start of this week`() {
        assertEquals(RelativeNamed(WEEK, 1), at(10 * d)) // next week
        assertEquals(RelativeNamed(WEEK, 2), at(11 * d)) // in 2 weeks
        assertEquals(RelativeNamed(WEEK, 2), at(14 * d - 5)) // in 2 weeks
        assertEquals(RelativeNamed(MONTH, 1), at(30 * d)) // next month
    }

    @Test
    fun `hours, minutes and seconds round, and carry into the next unit`() {
        assertEquals(RelativeNamed(HOUR, 23), at(23 * h)) // in 23 hours
        assertEquals(RelativeNamed(HOUR, 23), at(23 * h + 29 * m)) // in 23 hours
        assertEquals(RelativeNamed(DAY, 1), at(23 * h + 30 * m)) // tomorrow
        assertEquals(RelativeNamed(HOUR, 2), at(h + 30 * m)) // in 2 hours
        assertEquals(RelativeNamed(HOUR, 1), at(h + 29 * m)) // in 1 hour
        assertEquals(RelativeNamed(HOUR, 1), at(h)) // in 1 hour
        assertEquals(RelativeNamed(HOUR, 1), at(h - 1)) // in 1 hour
        assertEquals(RelativeNamed(MINUTE, 59), at(59 * m + 29)) // in 59 minutes
        assertEquals(RelativeNamed(HOUR, 1), at(59 * m + 30)) // in 1 hour
        assertEquals(RelativeNamed(MINUTE, 2), at(m + 30)) // in 2 minutes
        assertEquals(RelativeNamed(MINUTE, 1), at(m + 29)) // in 1 minute
        assertEquals(RelativeNamed(SECOND, 59), at(59)) // in 59 seconds
        assertEquals(RelativeNamed(SECOND, 1), at(1)) // in 1 second
        assertEquals(RelativeNamed(SECOND, 0), at(0)) // now
    }

    @Test
    fun `the past counts from the end of today or this week`() {
        assertEquals(RelativeNamed(SECOND, -1), at(-1)) // 1 second ago
        assertEquals(RelativeNamed(MINUTE, -1), at(-m)) // 1 minute ago
        assertEquals(RelativeNamed(HOUR, -1), at(-h)) // 1 hour ago
        assertEquals(RelativeNamed(HOUR, -2), at(-(h + 30 * m))) // 2 hours ago
        assertEquals(RelativeNamed(DAY, -1), at(-(d + 10))) // yesterday
        assertEquals(RelativeNamed(DAY, -2), at(-(d + 12 * h))) // 2 days ago
        assertEquals(RelativeNamed(WEEK, -1), at(-(6 * d + 23 * h))) // last week
        assertEquals(RelativeNamed(WEEK, -1), at(-8 * d)) // last week
    }

    @Test
    fun `a fraction of a second rounds to the nearest second`() {
        assertEquals(RelativeNamed(SECOND, 1), RelativeNamed.of(now.plusMillis(600), now, london, DayOfWeek.MONDAY)) // in 1 second
        assertEquals(RelativeNamed(SECOND, 0), RelativeNamed.of(now.plusMillis(400), now, london, DayOfWeek.MONDAY)) // now
        assertEquals(RelativeNamed(SECOND, -1), RelativeNamed.of(now.minusMillis(600), now, london, DayOfWeek.MONDAY)) // 1 second ago
        assertEquals(RelativeNamed(SECOND, 0), RelativeNamed.of(now.minusMillis(400), now, london, DayOfWeek.MONDAY)) // now
    }
}
