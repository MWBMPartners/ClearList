package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max

// [BookingShape]'s calendar entry as the exact fields the platform's event editor is opened with: iOS
// UtilitiesCalendarDraft.swift, on ios/ClearlistTests/DestinationVectors.json. The rules:
// - No printed start time: all day. The last day is the printed end date (kept inclusive in `lastDate`), else the
//   start. EventKit takes local midnight of the first and of the LAST day; Android takes UTC midnight of the first day
//   and of the day AFTER the last.
// - No printed end: a timed event gets one hour, as the calendar apps default to, and `endAssumed` says so.
// - A printed end date on a later day but no end time (a hotel's check-out): all day across the days, so no time is
//   made up; `droppedTime` keeps the printed start time for the screen to show.
// - Different start and end zones: each end is turned into its instant in its own zone.
// - Clock changes: a time the clocks skip is one hour later, a time they repeat is the earlier one.
// - The booking reference goes in the notes only when asked for.
// Pure: no clock; the device's zone is passed in.

public data class CalendarDraftInput(
    val calendar: ShapeCalendar,
    val deviceZone: String,
    /** Used when the item has no title. */
    val fallbackTitle: String? = null,
    /** The line for the notes, as the screen words it. */
    val reference: String? = null,
    val includeReference: Boolean = false,
)

@Serializable
public data class CalendarDraft(
    val title: String,
    val allDay: Boolean,
    val startDate: String,
    /** The last day the event is on. */
    val lastDate: String,
    val startZone: String,
    val endZone: String,
    val location: String?,
    val notes: String?,
    val endAssumed: Boolean,
    val droppedTime: String?,
    /** Seconds since 1970, as iOS's `EKEvent.startDate` and `endDate` take them. */
    val eventKitStart: Long,
    val eventKitEnd: Long,
    /** Seconds since 1970, for `CalendarContract`'s begin and end. */
    val androidBegin: Long,
    val androidEnd: Long,
) {
    public companion object {
        private const val DEFAULT_SECONDS = 3600L
        private const val DAY = 86_400L
        private const val MAX_SPAN_DAYS = 366

        /** null when there is no usable start date. */
        public fun make(input: CalendarDraftInput): CalendarDraft? {
            val entry = input.calendar
            val startDay = CivilDate.day(entry.startDate) ?: return null

            fun zone(name: String?): Pair<String, ZoneId>? = name?.let { text -> BookingShape.zone(text)?.let { text to it } }
            val device = zone(input.deviceZone) ?: ("UTC" to ZoneOffset.UTC)
            val startZone = zone(entry.startZone) ?: device
            val endZone = zone(entry.endZone) ?: startZone
            val endDay = entry.endDate?.let(CivilDate::day)?.takeIf { abs(it - startDay) <= MAX_SPAN_DAYS }
            val startMinute = if (entry.allDay) null else entry.startTime?.let(CivilDate::minutes)
            val endMinute = entry.endTime?.let(CivilDate::minutes)

            val title = BookingShape.clean(entry.title) ?: BookingShape.clean(input.fallbackTitle) ?: ""
            val location = BookingShape.clean(entry.place)
            val notes = if (input.includeReference) BookingShape.clean(input.reference) else null

            if (startMinute != null && (endMinute != null || (endDay ?: startDay) <= startDay)) {
                val start = BookingShape.instant(startDay * DAY + startMinute * 60L, startZone.second)
                var end: Long? = null
                var lastDay: Int = startDay
                if (endDay != null && endMinute != null) {
                    val instant = BookingShape.instant(endDay * DAY + endMinute * 60L, endZone.second)
                    if (instant >= start) {
                        end = instant
                        lastDay = endDay
                    }
                }
                val finish = end ?: (start + DEFAULT_SECONDS)
                return CalendarDraft(
                    title = title,
                    allDay = false,
                    startDate = CivilDate.text(startDay),
                    lastDate = CivilDate.text(lastDay),
                    startZone = startZone.first,
                    endZone = if (end == null) startZone.first else endZone.first,
                    location = location,
                    notes = notes,
                    endAssumed = end == null,
                    droppedTime = null,
                    eventKitStart = start,
                    eventKitEnd = finish,
                    androidBegin = start,
                    androidEnd = finish,
                )
            }
            val lastDay = max(endDay ?: startDay, startDay)
            return CalendarDraft(
                title = title,
                allDay = true,
                startDate = CivilDate.text(startDay),
                lastDate = CivilDate.text(lastDay),
                startZone = "UTC",
                endZone = "UTC",
                location = location,
                notes = notes,
                endAssumed = false,
                droppedTime = if (startMinute != null) entry.startTime else null,
                eventKitStart = BookingShape.instant(startDay * DAY, device.second),
                eventKitEnd = BookingShape.instant(lastDay * DAY, device.second),
                androidBegin = startDay * DAY,
                androidEnd = (lastDay + 1) * DAY,
            )
        }
    }
}
