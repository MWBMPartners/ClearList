package com.mwbm.clearlist.core.data

/** One event of the device's calendar, as clash warnings and Undo read it (ARCHITECTURE A9). Times are seconds since 1970. */
public data class PhoneEvent(
    val id: Long,
    val title: String,
    val start: Long,
    /** The first moment after the event. */
    val end: Long,
    val allDay: Boolean,
    val busy: Boolean = true,
    /** The person's own reply was no. */
    val declined: Boolean = false,
    val cancelled: Boolean = false,
    val repeats: Boolean = false,
    /** Somebody besides the person is invited. */
    val hasGuests: Boolean = false,
)

/** What became of looking one event up. */
public sealed interface PhoneEventLookup {
    public data class Found(
        val event: PhoneEvent,
    ) : PhoneEventLookup

    public data object Gone : PhoneEventLookup

    public data object NoAccess : PhoneEventLookup
}

/**
 * The device's calendar for adding to it (ARCHITECTURE A9): the clash warning, finding the event the calendar app saved,
 * and taking that one event back. Separate from [CalendarEvents], which the travel scan reads. Every call is off the main
 * thread, and a refusal at any point answers "no access" (null or [PhoneEventLookup.NoAccess]), never a crash. It never
 * asks for access: the screen does, on the tap.
 */
public interface PhoneCalendar {
    /** READ_CALENDAR: enough for the warning. */
    public fun canRead(): Boolean

    /** READ_CALENDAR and WRITE_CALENDAR: what Undo needs. */
    public fun canWrite(): Boolean

    /** The events overlapping [from]..[to] in the calendars the person sees; null without access. */
    public suspend fun overlapping(
        from: Long,
        to: Long,
    ): List<PhoneEvent>?

    /** The highest event id there is (0 for none), so events made later can be told apart; null without access. */
    public suspend fun latestEventId(): Long?

    /** The events made after [after] that are named [title] or start at [start]; null without access. */
    public suspend fun addedSince(
        after: Long,
        title: String,
        start: Long,
    ): List<PhoneEvent>?

    public suspend fun event(id: Long): PhoneEventLookup

    /** Removes one event. False when nothing was removed; null without access. */
    public suspend fun remove(id: Long): Boolean?
}
