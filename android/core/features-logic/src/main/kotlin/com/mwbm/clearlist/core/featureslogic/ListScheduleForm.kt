package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Schedule & Reminders' rules (iOS `ListScheduleSheet`, ViewsListScheduleSheet.swift): what the sheet shows of a list
 * and each change it makes to it. iOS binds the sheet straight to the list; here each change is a function of the list
 * as stored, which the screen writes back (the repository marks it updated, as iOS's `apply` does).
 */
public object ListScheduleForm {
    /** "On"'s days, Sunday first, as iOS's `weekdaySymbols` (Sunday = 1). */
    public val weekdaySymbols: List<String> = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    /** "Day of month": 1 to 28, so every month has it. */
    public val daysOfMonth: IntRange = 1..28

    /** A shared list repeats for everyone, so only its owner sets that (iOS `canRepeat`). */
    public fun canRepeat(list: ClearList): Boolean = !list.isSharedRemotely || list.shareRole == ShareRole.OWNER

    /** The weekday "On" shows: the list's, else Sunday (iOS `withDefault(1)`). */
    public fun weekday(list: ClearList): Int = list.recurrenceWeekday ?: 1

    /** The day "Day of month" shows: the list's, else the 1st. */
    public fun dayOfMonth(list: ClearList): Int = list.recurrenceDay ?: 1

    /**
     * "Repeat" set to [frequency]. Anything but Off starts the reset clock now (iOS `onChange` of `recurrenceFrequency`:
     * `lastResetAt = Date()`), so the first reset is the next one, not one already past.
     */
    public fun repeating(
        list: ClearList,
        frequency: RecurrenceFrequency,
        now: Instant,
    ): ClearList = list.copy(recurrence = frequency, lastResetAt = if (frequency != RecurrenceFrequency.OFF) now else list.lastResetAt)

    /** "Remind me to finish" switched on or off. */
    public fun reminding(
        list: ClearList,
        enabled: Boolean,
    ): ClearList = list.copy(reminderEnabled = enabled)

    /**
     * The one-time reminder's picker ("Remind at" with a date): the list's date, else an hour from [now] (iOS's binding
     * reads `list.reminderDate ?? Date().addingTimeInterval(3600)` and stores nothing until it's changed).
     */
    public fun shownReminderDate(
        list: ClearList,
        now: Instant,
    ): Instant = list.reminderDate ?: now.plus(Duration.ofHours(1))

    /**
     * The one-time reminder moved to [date]: stored, with its hour and minute as the repeating reminder's (iOS
     * `reminderDate`'s setter). Whole minutes, as iOS's picker gives and its trigger matches.
     */
    public fun remindingAt(
        list: ClearList,
        date: Instant,
        zone: ZoneId,
    ): ClearList {
        val minute = date.atZone(zone).truncatedTo(ChronoUnit.MINUTES)
        return list.copy(reminderDate = minute.toInstant(), reminderHour = minute.hour, reminderMinute = minute.minute)
    }

    /** The one-time reminder's day picked: the time shown is kept. */
    public fun reminderOn(
        list: ClearList,
        day: LocalDate,
        now: Instant,
        zone: ZoneId,
    ): ClearList {
        val shown = shownReminderDate(list, now).atZone(zone)
        return remindingAt(list, day.atTime(shown.toLocalTime()).atZone(zone).toInstant(), zone)
    }

    /** The one-time reminder's time picked: the day shown is kept. */
    public fun reminderAt(
        list: ClearList,
        hour: Int,
        minute: Int,
        now: Instant,
        zone: ZoneId,
    ): ClearList {
        val shown = shownReminderDate(list, now).atZone(zone)
        return remindingAt(
            list,
            shown
                .toLocalDate()
                .atTime(hour, minute)
                .atZone(zone)
                .toInstant(),
            zone,
        )
    }

    /** A time of day as the pickers show it (today at [hour]:[minute]), for its words. */
    public fun timeOfDay(
        hour: Int,
        minute: Int,
        now: Instant,
        zone: ZoneId,
    ): Instant =
        now
            .atZone(zone)
            .toLocalDate()
            .atTime(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            .atZone(zone)
            .toInstant()
}
