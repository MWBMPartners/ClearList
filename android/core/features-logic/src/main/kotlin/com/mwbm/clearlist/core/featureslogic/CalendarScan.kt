package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Reading Android's calendar as iOS's travel scan reads EventKit's (ServicesTravelDetectionService.swift:84-128): the
 * window, which calendars count, and an occurrence's times as EventKit would give them.
 */
public object CalendarScan {
    /** iOS scans the next 60 days. */
    public const val DAYS: Long = 60

    /**
     * Android's `CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR`: a calendar the person can add events to. iOS leaves
     * out birthday and subscribed calendars; Android names no calendar's kind, and those (with public holidays and other
     * people's calendars shared read-only) are the ones the person can only read.
     */
    public const val CONTRIBUTOR_ACCESS: Int = 500

    /** The window: from [now] to the same time 60 calendar days on (iOS `Calendar.current.date(byAdding: .day, value: 60, to: now)`). */
    public fun window(
        now: Instant,
        zone: ZoneId,
    ): ClosedRange<Instant> = now..now.atZone(zone).plusDays(DAYS).toInstant()

    /** Whether a calendar with [accessLevel] (`CALENDAR_ACCESS_LEVEL`) is the person's own, so its events are scanned. */
    public fun isScanned(accessLevel: Int): Boolean = accessLevel >= CONTRIBUTOR_ACCESS

    /**
     * An occurrence's start and end as EventKit gives them (`CalendarContract.Instances.BEGIN`/`END`, milliseconds). Android
     * keeps an all-day event as whole days in UTC, its end the midnight after its last day; EventKit gives it in the
     * device's zone from midnight on its first day to 23:59:59 on its last, so a one-day entry ends the day it starts
     * (iOS `isDayMarker` counts no whole day in it). Others are as stored.
     */
    public fun eventTimes(
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        zone: ZoneId,
    ): Pair<Instant, Instant> {
        val begin = Instant.ofEpochMilli(beginMillis)
        val end = Instant.ofEpochMilli(maxOf(endMillis, beginMillis))
        if (!allDay) return begin to end
        val firstDay = begin.atZone(ZoneOffset.UTC).toLocalDate()
        val dayAfter = maxOf(end.atZone(ZoneOffset.UTC).toLocalDate(), firstDay.plusDays(1))
        val start = firstDay.atStartOfDay(zone).toInstant()
        return start to dayAfter.atStartOfDay(zone).toInstant().minusSeconds(1)
    }
}
