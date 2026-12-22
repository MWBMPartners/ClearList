package com.mwbm.clearlist.core.featureslogic

import java.time.ZoneId

// When to remind someone before a booking's cancel-by date (ClearList V2 G1): 10:00 the day before in the deadline's zone,
// else 09:00 on the day while that is still before the deadline, else not at all. A date with no time lasts the whole day.
// iOS UtilitiesCancelByReminder.swift, on ios/ClearlistTests/CancelByReminderVectors.json. Pure.

public object CancelByReminder {
    public const val DAY_BEFORE_MINUTE: Int = 10 * 60
    public const val SAME_DAY_MINUTE: Int = 9 * 60

    /** Seconds since 1970; null when there is nothing left to remind of. [stored] is [StoredCancelBy.text]. */
    public fun fireAt(
        stored: String?,
        now: Long,
    ): Long? {
        val by = StoredCancelBy.parse(stored)?.by ?: return null
        val zone: ZoneId = BookingShape.zone(by.zone) ?: return null
        val day = TripTime.parseDay(by.date) ?: return null
        val deadline = TripTime.instant(by.date, by.time?.let(CancelBy::minute) ?: (24 * 60 - 1), zone)?.epochSecond ?: return null
        val before = day.minusDays(1).toString()
        return listOf(before to DAY_BEFORE_MINUTE, by.date to SAME_DAY_MINUTE)
            .asSequence()
            .mapNotNull { (date, minute) -> TripTime.instant(date, minute, zone)?.epochSecond }
            .firstOrNull { it > now && it < deadline }
    }
}
