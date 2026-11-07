package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Schedule & Reminders' rules (iOS `ListScheduleSheet`, ViewsListScheduleSheet.swift): who can make a list repeat, what
 * the pickers show before anything's chosen, the reset clock starting as a repeat is chosen, and the one-time reminder
 * picked by its day or its time (whole minutes), with its hour and minute kept as the repeating reminder's.
 */
class ListScheduleFormTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-28T09:41:27Z")
    private val list = ClearList(name = "Packing", createdAt = now, updatedAt = now)

    @Test
    fun `a personal list or a shared list's owner can repeat it, a member can't`() {
        assertTrue(ListScheduleForm.canRepeat(list))
        assertTrue(ListScheduleForm.canRepeat(list.copy(isSharedRemotely = true, shareRole = ShareRole.OWNER)))
        assertFalse(ListScheduleForm.canRepeat(list.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)))
        assertFalse(ListScheduleForm.canRepeat(list.copy(isSharedRemotely = true, shareRole = null)))
    }

    @Test
    fun `the pickers show Sunday and the 1st until chosen`() {
        assertEquals(1, ListScheduleForm.weekday(list))
        assertEquals(1, ListScheduleForm.dayOfMonth(list))
        assertEquals(4, ListScheduleForm.weekday(list.copy(recurrenceWeekday = 4)))
        assertEquals(28, ListScheduleForm.dayOfMonth(list.copy(recurrenceDay = 28)))
        assertEquals(1..28, ListScheduleForm.daysOfMonth)
    }

    @Test
    fun `choosing a repeat starts the reset clock now, and Off leaves it`() {
        val weekly = ListScheduleForm.repeating(list, RecurrenceFrequency.WEEKLY, now)
        assertEquals(RecurrenceFrequency.WEEKLY, weekly.recurrence)
        assertEquals(now, weekly.lastResetAt)
        val off = ListScheduleForm.repeating(weekly, RecurrenceFrequency.OFF, now.plusSeconds(60))
        assertEquals(RecurrenceFrequency.OFF, off.recurrence)
        assertEquals(now, off.lastResetAt)
    }

    @Test
    fun `the one-time reminder shows an hour from now until a date is picked, and is stored in whole minutes`() {
        assertEquals(now.plusSeconds(3_600), ListScheduleForm.shownReminderDate(list, now))
        assertNull(ListScheduleForm.reminding(list, true).reminderDate)

        // The day picked keeps the time shown (10:41 in London, an hour from now).
        val onSunday = ListScheduleForm.reminderOn(list, LocalDate.of(2026, 11, 1), now, london)
        assertEquals(Instant.parse("2026-11-01T10:41:00Z"), onSunday.reminderDate)
        assertEquals(10, onSunday.reminderHour)
        assertEquals(41, onSunday.reminderMinute)

        // The time picked keeps the day shown.
        val at6 = ListScheduleForm.reminderAt(onSunday, 18, 0, now, london)
        assertEquals(Instant.parse("2026-11-01T18:00:00Z"), at6.reminderDate)
        assertEquals(18, at6.reminderHour)
        assertEquals(0, at6.reminderMinute)
    }

    @Test
    fun `a time of day is today's, in the zone, for the pickers' words`() {
        assertEquals(Instant.parse("2026-10-28T20:00:00Z"), ListScheduleForm.timeOfDay(20, 0, now, london))
        // British Summer Time: 08:00 there is 07:00 UTC.
        assertEquals(Instant.parse("2026-07-01T07:00:00Z"), ListScheduleForm.timeOfDay(8, 0, Instant.parse("2026-07-01T12:00:00Z"), london))
    }
}
