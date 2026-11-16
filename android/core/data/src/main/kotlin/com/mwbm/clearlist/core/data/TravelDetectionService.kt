package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.CalendarScan
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.TravelDetection
import java.time.Instant
import java.time.ZoneId

/** One occurrence of a calendar event, as the travel scan reads it (iOS `EKEvent`). */
public data class CalendarEvent(
    /** The event's id, the same for every occurrence of a repeating event (iOS `eventIdentifier`). */
    val id: String?,
    val title: String?,
    val location: String?,
    val notes: String?,
    val start: Instant,
    val end: Instant?,
    val isAllDay: Boolean,
)

/** The device's calendar (iOS `EKEventStore`; Android's `CalendarContract`, which the platform reads). */
public interface CalendarEvents {
    /** Whether the app may read the calendar (iOS `.fullAccess`; Android's READ_CALENDAR). */
    public fun hasAccess(): Boolean

    /**
     * The occurrences overlapping [from]..[to] in the person's own calendars (iOS leaves out birthday and subscribed
     * calendars, [CalendarScan.isScanned]), with EventKit's times ([CalendarScan.eventTimes]); none without access.
     */
    public suspend fun events(
        from: Instant,
        to: Instant,
    ): List<CalendarEvent>
}

/**
 * Trips found in the calendar (iOS `TravelDetectionService`, ServicesTravelDetectionService.swift): the next 60 days'
 * events that read as travel, each with iOS's guesses at the place, the kind of trip and the weather (J2's
 * [TravelDetection]), kept for Home's trip card once per event ([scanAndSave]). Asking for the calendar is the screens'.
 */
public class TravelDetectionService(
    private val calendar: CalendarEvents,
    private val trips: HomeCardsStore,
    private val clock: () -> Instant,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** iOS `hasCalendarAccess`. */
    public fun hasCalendarAccess(): Boolean = calendar.hasAccess()

    /** iOS `scanCalendar`: the trips in the next 60 days' events, none without access. */
    public suspend fun scanCalendar(): List<DetectedTrip> {
        if (!calendar.hasAccess()) return emptyList()
        val now = clock()
        val zone = zone()
        val window = CalendarScan.window(now, zone)
        return calendar.events(window.start, window.endInclusive).mapNotNull { event ->
            TravelDetection.trip(
                title = event.title,
                location = event.location,
                notes = event.notes,
                start = event.start,
                end = event.end,
                isAllDay = event.isAllDay,
                eventId = event.id,
                zone = zone,
                now = now,
            )
        }
    }

    /**
     * Home's scan as it shows and Settings' Scan Calendar Now (ViewsHomeView.swift:378-385, ViewsSettingsView.swift:723-731):
     * the calendar's trips never suggested before are kept; returns how many (Settings' "Found N new upcoming trips.").
     */
    public suspend fun scanAndSave(): Int {
        val found = scanCalendar()
        if (found.isEmpty()) return 0
        return trips.addUnseenCalendarTrips(found).size
    }
}
