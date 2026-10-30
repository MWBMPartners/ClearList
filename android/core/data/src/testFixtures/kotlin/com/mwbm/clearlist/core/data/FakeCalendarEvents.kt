package com.mwbm.clearlist.core.data

import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** A calendar a test fills: its events, whether the app may read it, and every window asked for. */
public class FakeCalendarEvents(
    @Volatile public var access: Boolean = false,
    events: List<CalendarEvent> = emptyList(),
) : CalendarEvents {
    public val events: MutableList<CalendarEvent> = CopyOnWriteArrayList(events)
    public val windows: MutableList<ClosedRange<Instant>> = CopyOnWriteArrayList()

    override fun hasAccess(): Boolean = access

    override suspend fun events(
        from: Instant,
        to: Instant,
    ): List<CalendarEvent> {
        if (!access) return emptyList()
        windows += from..to
        return events.filter { it.start <= to && (it.end ?: it.start) >= from }
    }
}
