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

    /**
     * "Remind me to finish" switched on or off. Switched on with no date on a list that doesn't repeat, the one-time
     * reminder stores the time its picker shows (an hour from [now], to the minute, iOS `armReminder`; F3 §7), so a
     * reminder left at that time fires. A date already chosen, and a repeating list (which reminds at a time of day),
     * are left as they are.
     */
    public fun reminding(
        list: ClearList,
        enabled: Boolean,
        now: Instant,
        zone: ZoneId,
    ): ClearList {
        val switched = list.copy(reminderEnabled = enabled)
        val arms = enabled && switched.recurrence == RecurrenceFrequency.OFF && switched.reminderDate == null
        return if (arms) remindingAt(switched, shownReminderDate(switched, now), zone) else switched
    }

    /**
     * The one-time reminder's picker ("Remind at" with a date): the list's date, else an hour from [now] (iOS's binding
     * reads `list.reminderDate ?? Date().addingTimeInterval(3600)`; switching the reminder on stores it, [reminding]).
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
