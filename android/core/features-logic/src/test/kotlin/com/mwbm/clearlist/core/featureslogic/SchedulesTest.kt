package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS ListAssignmentsTests' recurring-reset tests,
 * CollaborationExtrasTests' wording, countdown and due-reminder tests, plus
 * the schedule rules (next reset and reminder, clock changes, who resets) and
 * the notification texts.
 */
class SchedulesTest {
    private val gmt = ZoneOffset.UTC
    private val london = ZoneId.of("Europe/London")
    private val gb = Locale.UK

    private fun utc(text: String) = Instant.parse(text)

    private fun london(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0,
    ) = LocalDateTime.of(year, month, day, hour, minute).atZone(london).toInstant()

    private fun chores(
        recurrence: RecurrenceFrequency = RecurrenceFrequency.DAILY,
        hour: Int = 8,
    ) = ClearList(
        name = "Chores",
        emoji = "🧹",
        listType = ListType.TODO,
        recurrence = recurrence,
        recurrenceHour = hour,
        recurrenceMinute = 0,
    )

    // Recurring resets

    @Test
    fun `reset unticks only earlier ticks and keeps who does what`() {
        val due = Instant.ofEpochSecond(1_800_000_000)
        val hoover = ListItem(name = "Hoover", isChecked = true, checkedAt = due.minusSeconds(60), checkedBy = "Sam", assignedTo = "Lily")
        val bins = ListItem(name = "Bins", isChecked = true, checkedAt = due.plusSeconds(60)) // already this cycle
        val list = chores().copy(completedAt = due)
        val (reset, items) = ListSchedule.resetForNewCycle(list, listOf(hoover, bins), due, due.plusSeconds(120))
        assertFalse(items[0].isChecked)
        assertNull(items[0].checkedAt)
        assertNull(items[0].checkedBy)
        assertEquals("Lily", items[0].assignedTo)
        assertTrue(items[1].isChecked)
        assertNull(reset.completedAt)
        assertEquals(due.plusSeconds(120), reset.lastResetAt)
        assertEquals(due.plusSeconds(120), reset.updatedAt)
        // The same reset again (the owner's other device) changes nothing.
        assertEquals(items, ListSchedule.resetForNewCycle(reset, items, due, due.plusSeconds(180)).second)
        // A tick with no time counts as before any reset.
        assertFalse(
            ListSchedule
                .resetForNewCycle(list, listOf(ListItem(name = "Old", isChecked = true)), due, due)
                .second
                .single()
                .isChecked,
        )
    }

    @Test
    fun `latest reset date skips to the most recent missed cycle`() {
        val start = Instant.ofEpochSecond(1_800_000_000) // 2027-01-15 08:00 UTC
        val now = start.plus(Duration.ofDays(3)).plusSeconds(3_600)
        assertEquals(start.plus(Duration.ofDays(3)), ListSchedule.latestResetDate(chores(), start, now, gmt))
        assertNull(ListSchedule.latestResetDate(chores(), start, start.plusSeconds(60), gmt))
        // A reset exactly now is due.
        assertEquals(start.plus(Duration.ofDays(1)), ListSchedule.latestResetDate(chores(), start, start.plus(Duration.ofDays(1)), gmt))
        assertNull(ListSchedule.latestResetDate(chores(RecurrenceFrequency.OFF), start, now, gmt))
    }

    @Test
    fun `resets fall on the chosen weekday or day of the month`() {
        // Weekly on Saturday (7) at 20:00; Tuesday 20 Oct 2026 12:00 → Saturday 24 Oct.
        val weekly = chores(RecurrenceFrequency.WEEKLY, 20).copy(recurrenceWeekday = 7)
        assertEquals(utc("2026-10-24T20:00:00Z"), ListSchedule.nextResetDate(weekly, utc("2026-10-20T12:00:00Z"), gmt))
        // No weekday chosen: Sunday.
        assertEquals(
            utc("2026-10-25T20:00:00Z"),
            ListSchedule.nextResetDate(chores(RecurrenceFrequency.WEEKLY, 20), utc("2026-10-20T12:00:00Z"), gmt),
        )
        // Strictly after: at the reset itself, the next one is a week on.
        assertEquals(utc("2026-10-31T20:00:00Z"), ListSchedule.nextResetDate(weekly, utc("2026-10-24T20:00:00Z"), gmt))
        val monthly = chores(RecurrenceFrequency.MONTHLY, 9).copy(recurrenceDay = 15)
        assertEquals(utc("2026-11-15T09:00:00Z"), ListSchedule.nextResetDate(monthly, utc("2026-10-15T09:00:00Z"), gmt))
        assertEquals(
            utc("2026-11-01T09:00:00Z"),
            ListSchedule.nextResetDate(chores(RecurrenceFrequency.MONTHLY, 9), utc("2026-10-15T09:00:00Z"), gmt),
        )
        // A day no month has finds nothing rather than looping forever.
        assertNull(
            ListSchedule.nextResetDate(chores(RecurrenceFrequency.MONTHLY, 9).copy(recurrenceDay = 32), utc("2026-10-15T09:00:00Z"), gmt),
        )
    }

    /**
     * Month-end schedules, with iOS's dates (read from Foundation on macOS and on an iOS 26.5 simulator; the PAR notes). A reset
     * (iOS `nextResetDate`: `Calendar.nextDate(after:matching:matchingPolicy: .nextTime)`) on a day a month doesn't have
     * falls at the first moment after that month, 00:00 on the 1st, and then on the day again: 31 Jan, 1 Mar 00:00, 31 Mar,
     * 1 May 00:00. A notice repeating on that day (iOS's repeating `UNCalendarNotificationTrigger`, which keeps the time of
     * day: Foundation's `.nextTimePreservingSmallerComponents`) comes on the 1st at its own time.
     */
    private fun monthly(day: Int) = chores(RecurrenceFrequency.MONTHLY, 9).copy(recurrenceDay = day)

    private fun resets(
        list: ClearList,
        from: String,
        count: Int,
        zone: ZoneId = gmt,
    ): List<Instant> {
        val out = mutableListOf<Instant>()
        var cursor = utc(from)
        repeat(count) {
            cursor = assertNotNull(ListSchedule.nextResetDate(list, cursor, zone))
            out += cursor
        }
        return out
    }

    /** [time]'s notices from [from], one after another, as a repeating notification trigger gives them. */
    private fun notices(
        time: RepeatingTime,
        from: String,
        count: Int,
        zone: ZoneId = gmt,
    ): List<Instant> {
        val out = mutableListOf<Instant>()
        var cursor = utc(from)
        repeat(count) {
            cursor = assertNotNull(time.nextTriggerAfter(cursor, zone))
            out += cursor
        }
        return out
    }

    @Test
    fun `a reset on the 31st falls at midnight on the 1st after a month without one`() {
        assertEquals(
            listOf(
                "2026-01-31T09:00:00Z",
                "2026-03-01T00:00:00Z",
                "2026-03-31T09:00:00Z",
                "2026-05-01T00:00:00Z",
                "2026-05-31T09:00:00Z",
                "2026-07-01T00:00:00Z",
                "2026-07-31T09:00:00Z",
                "2026-08-31T09:00:00Z",
                "2026-10-01T00:00:00Z",
                "2026-10-31T09:00:00Z",
                "2026-12-01T00:00:00Z",
                "2026-12-31T09:00:00Z",
                "2027-01-31T09:00:00Z",
                "2027-03-01T00:00:00Z",
            ).map(::utc),
            resets(monthly(31), "2026-01-01T00:00:00Z", 14),
        )
        // Strictly after: at the 31 Jan reset itself, the next one is 1 Mar at midnight; from anywhere in February too.
        assertEquals(utc("2026-03-01T00:00:00Z"), ListSchedule.nextResetDate(monthly(31), utc("2026-01-31T09:00:00Z"), gmt))
        assertEquals(utc("2026-03-01T00:00:00Z"), ListSchedule.nextResetDate(monthly(31), utc("2026-02-15T12:34:56Z"), gmt))
        assertEquals(utc("2026-03-01T00:00:00Z"), ListSchedule.nextResetDate(monthly(31), utc("2026-02-28T23:59:59Z"), gmt))
        // At that midnight reset itself, and later that day, the next one is 31 Mar.
        assertEquals(utc("2026-03-31T09:00:00Z"), ListSchedule.nextResetDate(monthly(31), utc("2026-03-01T00:00:00Z"), gmt))
        assertEquals(utc("2026-03-31T09:00:00Z"), ListSchedule.nextResetDate(monthly(31), utc("2026-03-01T09:00:00Z"), gmt))
        // A reset at midnight on the 31st looks the same either way.
        assertEquals(
            listOf("2026-01-31", "2026-03-01", "2026-03-31", "2026-05-01").map { utc("${it}T00:00:00Z") },
            resets(chores(RecurrenceFrequency.MONTHLY, 0).copy(recurrenceDay = 31), "2026-01-01T00:00:00Z", 4),
        )
    }

    @Test
    fun `a reset on the 30th falls on 1 March after February, and the 29th only after February of a common year`() {
        assertEquals(
            listOf(
                "2026-01-30T09:00:00Z",
                "2026-03-01T00:00:00Z",
                "2026-03-30T09:00:00Z",
                "2026-04-30T09:00:00Z",
                "2026-05-30T09:00:00Z",
                "2026-06-30T09:00:00Z",
            ).map(::utc),
            resets(monthly(30), "2026-01-01T00:00:00Z", 6),
        )
        // 2027 is a common year: no 29 Feb. 2028 is a leap year: there is.
        assertEquals(
            listOf("2027-01-29T09:00:00Z", "2027-03-01T00:00:00Z", "2027-03-29T09:00:00Z", "2027-04-29T09:00:00Z").map(::utc),
            resets(monthly(29), "2027-01-01T00:00:00Z", 4),
        )
        assertEquals(
            listOf("2028-01-29T09:00:00Z", "2028-02-29T09:00:00Z", "2028-03-29T09:00:00Z", "2028-04-29T09:00:00Z").map(::utc),
            resets(monthly(29), "2028-01-01T00:00:00Z", 4),
        )
        // 2100 is not a leap year though divisible by four; 2096 is.
        assertEquals(
            listOf("2100-03-01T00:00:00Z", "2100-03-29T09:00:00Z").map(::utc),
            resets(monthly(29), "2100-01-29T09:00:00Z", 2),
        )
        assertEquals(
            listOf("2096-02-29T09:00:00Z", "2096-03-29T09:00:00Z").map(::utc),
            resets(monthly(29), "2096-01-29T09:00:00Z", 2),
        )
    }

    @Test
    fun `a missed month end is caught up at the latest reset that was due`() {
        // Last reset 31 Jan; it is 15 May. The resets due since: 1 Mar 00:00, 31 Mar, 1 May 00:00 (no 31 Feb or 31 Apr).
        assertEquals(
            utc("2026-05-01T00:00:00Z"),
            ListSchedule.latestResetDate(monthly(31), utc("2026-01-31T09:00:00Z"), utc("2026-05-15T12:00:00Z"), gmt),
        )
        // Between 31 Jan and 28 Feb nothing is due; by 15 Mar, the midnight reset on 1 Mar is.
        assertNull(ListSchedule.latestResetDate(monthly(31), utc("2026-01-31T09:00:00Z"), utc("2026-02-28T23:59:59Z"), gmt))
        assertEquals(
            utc("2026-03-01T00:00:00Z"),
            ListSchedule.latestResetDate(monthly(31), utc("2026-01-31T09:00:00Z"), utc("2026-03-15T12:00:00Z"), gmt),
        )
    }

    @Test
    fun `a monthly reminder on the 31st follows the same days as the reset`() {
        val list = monthly(31).copy(reminderEnabled = true, reminderHour = 18)
        assertEquals(utc("2026-01-31T18:00:00Z"), ListSchedule.nextReminderDate(list, utc("2026-01-01T00:00:00Z"), gmt))
        // The reset is at midnight on 1 Mar; the reminder that day comes at its own time, as iOS's notification trigger fires.
        assertEquals(utc("2026-03-01T18:00:00Z"), ListSchedule.nextReminderDate(list, utc("2026-01-31T18:00:00Z"), gmt))
        assertEquals(utc("2026-03-31T18:00:00Z"), ListSchedule.nextReminderDate(list, utc("2026-03-01T18:00:00Z"), gmt))
        assertEquals(
            listOf(
                "2026-01-31T18:00:00Z",
                "2026-03-01T18:00:00Z",
                "2026-03-31T18:00:00Z",
                "2026-05-01T18:00:00Z",
                "2026-05-31T18:00:00Z",
            ).map(::utc),
            notices(RepeatingTime(18, 0, dayOfMonth = 31), "2026-01-01T00:00:00Z", 5),
        )
        // The 30th and the 29th: 1 Mar at the notice's time after February (2027: no 29 Feb; 2028: there is).
        assertEquals(
            listOf("2026-01-30T09:00:00Z", "2026-03-01T09:00:00Z", "2026-03-30T09:00:00Z").map(::utc),
            notices(RepeatingTime(9, 0, dayOfMonth = 30), "2026-01-01T00:00:00Z", 3),
        )
        assertEquals(
            listOf("2027-01-29T09:00:00Z", "2027-03-01T09:00:00Z", "2027-03-29T09:00:00Z").map(::utc),
            notices(RepeatingTime(9, 0, dayOfMonth = 29), "2027-01-01T00:00:00Z", 3),
        )
        assertEquals(
            listOf("2028-01-29T09:00:00Z", "2028-02-29T09:00:00Z", "2028-03-29T09:00:00Z").map(::utc),
            notices(RepeatingTime(9, 0, dayOfMonth = 29), "2028-01-01T00:00:00Z", 3),
        )
        assertEquals(
            listOf("2100-03-01T09:00:00Z", "2100-03-29T09:00:00Z").map(::utc),
            notices(RepeatingTime(9, 0, dayOfMonth = 29), "2100-01-29T09:00:00Z", 2),
        )
    }

    @Test
    fun `month-end resets and notices keep the clock of the zone they are in`() {
        // London: GMT, then BST from 29 March (1 May 00:00 BST is 30 April 23:00 UTC).
        assertEquals(
            listOf(
                "2026-01-31T09:00:00Z",
                "2026-03-01T00:00:00Z",
                "2026-03-31T08:00:00Z",
                "2026-04-30T23:00:00Z",
                "2026-05-31T08:00:00Z",
                "2026-06-30T23:00:00Z",
                "2026-07-31T08:00:00Z",
                "2026-08-31T08:00:00Z",
            ).map(::utc),
            resets(monthly(31), "2026-01-01T00:00:00Z", 8, london),
        )
        assertEquals(
            listOf(
                "2026-01-31T09:00:00Z",
                "2026-03-01T09:00:00Z",
                "2026-03-31T08:00:00Z",
                "2026-05-01T08:00:00Z",
                "2026-05-31T08:00:00Z",
                "2026-07-01T08:00:00Z",
                "2026-07-31T08:00:00Z",
                "2026-08-31T08:00:00Z",
            ).map(::utc),
            notices(RepeatingTime(9, 0, dayOfMonth = 31), "2026-01-01T00:00:00Z", 8, london),
        )
        // New York at 23:30: EST, then EDT from 8 March.
        val newYork = ZoneId.of("America/New_York")
        val late = chores(RecurrenceFrequency.MONTHLY, 23).copy(recurrenceMinute = 30, recurrenceDay = 31)
        assertEquals(
            listOf(
                "2026-01-01T04:30:00Z",
                "2026-02-01T04:30:00Z",
                "2026-03-01T05:00:00Z",
                "2026-04-01T03:30:00Z",
                "2026-05-01T04:00:00Z",
            ).map(::utc),
            resets(late, "2026-01-01T00:00:00Z", 5, newYork),
        )
        assertEquals(
            listOf(
                "2026-01-01T04:30:00Z",
                "2026-02-01T04:30:00Z",
                "2026-03-02T04:30:00Z",
                "2026-04-01T03:30:00Z",
                "2026-05-02T03:30:00Z",
            ).map(::utc),
            notices(RepeatingTime(23, 30, dayOfMonth = 31), "2026-01-01T00:00:00Z", 5, newYork),
        )
        // Sydney at 07:15: AEDT (+11), then AEST (+10) from 4 April 2027.
        val sydney = ZoneId.of("Australia/Sydney")
        val early = chores(RecurrenceFrequency.MONTHLY, 7).copy(recurrenceMinute = 15, recurrenceDay = 31)
        assertEquals(
            listOf(
                "2027-01-30T20:15:00Z",
                "2027-02-28T13:00:00Z",
                "2027-03-30T20:15:00Z",
                "2027-04-30T14:00:00Z",
                "2027-05-30T21:15:00Z",
            ).map(::utc),
            resets(early, "2027-01-01T00:00:00Z", 5, sydney),
        )
        assertEquals(
            listOf(
                "2027-01-30T20:15:00Z",
                "2027-02-28T20:15:00Z",
                "2027-03-30T20:15:00Z",
                "2027-04-30T21:15:00Z",
                "2027-05-30T21:15:00Z",
            ).map(::utc),
            notices(RepeatingTime(7, 15, dayOfMonth = 31), "2027-01-01T00:00:00Z", 5, sydney),
        )
    }

    @Test
    fun `a day no month has is never matched, for a reset or a notice`() {
        for (day in listOf(0, 32)) {
            assertNull(ListSchedule.nextResetDate(monthly(day), utc("2026-01-01T00:00:00Z"), gmt))
            assertNull(RepeatingTime(9, 0, dayOfMonth = day).nextTriggerAfter(utc("2026-01-01T00:00:00Z"), gmt))
        }
    }

    @Test
    fun `times the clocks skip or repeat resolve like iOS`() {
        // 29 March 2026: London skips 01:00–02:00. A 01:30 reset happens at 02:00 BST.
        val skipped = chores(hour = 1).copy(recurrenceMinute = 30)
        assertEquals(london(2026, 3, 29, 2), ListSchedule.nextResetDate(skipped, london(2026, 3, 28, 12), london))
        // 25 October 2026: 01:30 happens twice; only the first is used, and the next is a day on (iOS `repeatedTimePolicy` `.first`).
        val repeated = chores(hour = 1).copy(recurrenceMinute = 30)
        val first = assertNotNull(ListSchedule.nextResetDate(repeated, utc("2026-10-24T12:00:00Z"), london))
        assertEquals(utc("2026-10-25T00:30:00Z"), first)
        assertEquals(utc("2026-10-26T01:30:00Z"), ListSchedule.nextResetDate(repeated, first, london))
        // An 08:00 reset stays at 08:00 local across the change.
        assertEquals(london(2026, 3, 29, 8), ListSchedule.nextResetDate(chores(), london(2026, 3, 28, 9), london))
    }

    /**
     * Each rule built on [RepeatingTime] takes only the first of a repeated wall time, so a fall-back night brings one reset and
     * one notice: the reset, the notices ListReminders arms ([RepeatingTime.nextTriggerAfter], [ListSchedule.nextReminderDate])
     * and the reset the foreground pass finds due ([ListSchedule.dueReset]). 25 October 2026 in London: 01:30 BST, then 01:30
     * GMT an hour later.
     */
    @Test
    fun `a time the clocks repeat resets and notifies once that night`() {
        val before = utc("2026-10-24T12:00:00Z")
        val first = utc("2026-10-25T00:30:00Z")
        val second = utc("2026-10-25T01:30:00Z")
        val daily = chores(hour = 1).copy(recurrenceMinute = 30, reminderEnabled = true, reminderHour = 1, reminderMinute = 30)
        val cycles =
            listOf(
                daily to london(2026, 10, 26, 1, 30),
                daily.copy(recurrence = RecurrenceFrequency.WEEKLY, recurrenceWeekday = 1) to london(2026, 11, 1, 1, 30),
                daily.copy(recurrence = RecurrenceFrequency.MONTHLY, recurrenceDay = 25) to london(2026, 11, 25, 1, 30),
            )
        for ((list, next) in cycles) {
            val reset = assertNotNull(ListSchedule.resetTime(list))
            val reminder = assertNotNull(ListSchedule.repeatingReminderTime(list))
            assertEquals(first, reset.nextAfter(before, london), "${list.recurrence}")
            assertEquals(first, reset.nextTriggerAfter(before, london), "${list.recurrence}")
            // Once the first has passed, in the hour before the second too, the next is a cycle on.
            for (after in listOf(first, first.plusSeconds(1_800), second)) {
                assertEquals(next, reset.nextAfter(after, london), "${list.recurrence} $after")
                assertEquals(next, reset.nextTriggerAfter(after, london), "${list.recurrence} $after")
                assertEquals(next, reminder.nextTriggerAfter(after, london), "${list.recurrence} $after")
                assertEquals(next, ListSchedule.nextReminderDate(list, after, london), "${list.recurrence} $after")
            }
            // Past the second 01:30, the night's one reset is the first, and a list reset then has nothing more due.
            assertEquals(first, ListSchedule.dueReset(list.copy(lastResetAt = before), second.plusSeconds(60), london))
            assertNull(ListSchedule.dueReset(list.copy(lastResetAt = first), second.plusSeconds(60), london), "${list.recurrence}")
        }
    }

    @Test
    fun `only the owner's devices reset a shared list`() {
        val now = utc("2027-01-20T12:00:00Z")
        val list = chores().copy(createdAt = utc("2027-01-10T00:00:00Z"))
        assertEquals(utc("2027-01-20T08:00:00Z"), ListSchedule.dueReset(list, now, gmt))
        assertNotNull(ListSchedule.dueReset(list.copy(isSharedRemotely = true, shareRole = ShareRole.OWNER), now, gmt))
        assertNull(ListSchedule.dueReset(list.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR), now, gmt))
        assertNull(ListSchedule.dueReset(list.copy(isArchived = true), now, gmt))
        // The clock starts at the last reset.
        assertNull(ListSchedule.dueReset(list.copy(lastResetAt = utc("2027-01-20T09:00:00Z")), now, gmt))
        // Arming a schedule starts the clock now, so nothing is due retroactively.
        val armed = ListSchedule.startingClock(list, now)
        assertEquals(now, armed.lastResetAt)
        assertEquals(armed, ListSchedule.startingClock(armed, now.plusSeconds(60)))
        val off = chores(RecurrenceFrequency.OFF)
        assertEquals(off, ListSchedule.startingClock(off, now))
    }

    @Test
    fun `reminders repeat each cycle or fire once`() {
        val weekly = chores(RecurrenceFrequency.WEEKLY, 20).copy(recurrenceWeekday = 7, reminderEnabled = true, reminderHour = 17)
        // The reset's weekday unless the reminder has its own.
        assertEquals(utc("2026-10-24T17:00:00Z"), ListSchedule.nextReminderDate(weekly, utc("2026-10-20T12:00:00Z"), gmt))
        assertEquals(
            utc("2026-10-23T17:00:00Z"),
            ListSchedule.nextReminderDate(weekly.copy(reminderWeekday = 6), utc("2026-10-20T12:00:00Z"), gmt),
        )
        val once = ClearList(name = "Party", reminderEnabled = true, reminderDate = utc("2026-10-25T10:00:00Z"))
        assertEquals(utc("2026-10-25T10:00:00Z"), ListSchedule.nextReminderDate(once, utc("2026-10-20T12:00:00Z"), gmt))
        assertNull(ListSchedule.nextReminderDate(once, utc("2026-10-26T12:00:00Z"), gmt))
        assertNull(ListSchedule.nextReminderDate(once.copy(reminderEnabled = false), utc("2026-10-20T12:00:00Z"), gmt))
        assertTrue(ListSchedule.hasSchedule(once))
        assertFalse(ListSchedule.hasSchedule(ClearList(name = "Plain")))
        assertEquals("Weekly", ListSchedule.label(RecurrenceFrequency.WEEKLY))
    }

    // Notifications

    @Test
    fun `reset and reminder notices say what iOS says`() {
        val weekly = chores(RecurrenceFrequency.WEEKLY, 20).copy(reminderEnabled = true)
        val (resetNotice, resetTrigger) = assertNotNull(ListNotifications.reset(weekly))
        assertEquals("🧹 Chores", resetNotice.title)
        assertEquals("Your list has reset — time to get everything ready.", resetNotice.body)
        assertEquals(RepeatingTime(20, 0, weekday = 1), (resetTrigger as ListNotifications.Trigger.Repeating).time)
        assertNull(ListNotifications.reset(weekly.copy(isArchived = true)))
        assertNull(ListNotifications.reset(ClearList(name = "x")))

        val open = listOf(ListItem(name = "A"), ListItem(name = "B", isChecked = true))
        assertEquals("Check you have everything on your list.", ListNotifications.reminder(weekly, open)?.first?.body)
        val now = utc("2026-10-20T12:00:00Z")
        val party = ClearList(name = "Party", emoji = "🎉", reminderEnabled = true, reminderDate = utc("2026-10-25T10:00:00Z"))
        val (notice, trigger) = assertNotNull(ListNotifications.reminder(party, open, now))
        assertEquals("1 item still to collect. Check you have everything.", notice.body)
        assertIs<ListNotifications.Trigger.Once>(trigger)
        assertEquals(
            "2 items still to collect. Check you have everything.",
            ListNotifications.reminder(party, open + ListItem(name = "C"), now)?.first?.body,
        )
        // A finished or empty list never nags, nor does a past one-time reminder.
        assertNull(ListNotifications.reminder(party, open.map { it.copy(isChecked = true) }, now))
        assertNull(ListNotifications.reminder(party, emptyList(), now))
        assertNull(ListNotifications.reminder(party, open, utc("2026-10-26T00:00:00Z")))
        assertEquals("clearlist.reset.${weekly.id.toString().uppercase()}", ListNotifications.resetId(weekly.id))
    }

    @Test
    fun `due reminders go to the user for their own and nobody's items`() {
        val chores = ClearList(name = "Chores", emoji = "🧹", listType = ListType.TODO)
        val due = utc("2030-01-01T18:00:00Z")
        val mine = ListItem(name = "Mine", dueDate = due).assigned(AssignablePerson("Me", "ME", "#000000", isMe = true))
        val theirs = ListItem(name = "Theirs", dueDate = due).assigned(AssignablePerson("Sam", "sam", "#000000"))
        val nobodys = ListItem(name = "Nobody's", dueDate = due)
        val done = ListItem(name = "Done", dueDate = due, isChecked = true)
        val items = listOf(mine, theirs, nobodys, done)
        // A personal list reminds about everything open.
        assertEquals(listOf(true, true, true, false), items.map { ListNotifications.remindsHere(it, chores, "me") })
        val shared = chores.copy(isSharedRemotely = true)
        assertEquals(listOf(true, false, true, false), items.map { ListNotifications.remindsHere(it, shared, "me") })
        assertFalse(ListNotifications.remindsHere(nobodys.copy(dueDate = null), shared, "me"))
        assertFalse(ListNotifications.remindsHere(mine, shared.copy(isArchived = true), "me"))
        assertFalse(ListNotifications.remindsHere(mine, chores.copy(isTemplate = true), "me"))
    }

    @Test
    fun `due notices are the nearest few and name who it's for on a personal list`() {
        val now = utc("2026-10-20T12:00:00Z")
        val party = ClearList(name = "Party", emoji = "🎉")
        val cake = ListItem(name = "Cake", emoji = "🎂", dueDate = utc("2026-10-21T18:00:00Z"), assignedTo = "Lily")
        val dip = ListItem(name = "Dip", emoji = "🥣", dueDate = utc("2026-10-20T18:00:00Z"), assignedTo = "You")
        val late = ListItem(name = "Late", dueDate = utc("2026-10-20T11:00:00Z"))
        val notices =
            ListNotifications.dueReminders(
                listOf(cake to party, dip to party, late to party, cake to party),
                null,
                room = 5,
                now = now,
            )
        assertEquals(listOf("⏰ 🥣 Dip", "⏰ 🎂 Cake"), notices.map { it.notice.title })
        assertEquals(listOf("Due now · 🎉 Party", "Due now for Lily · 🎉 Party"), notices.map { it.notice.body })
        assertEquals(1, ListNotifications.dueReminders(listOf(cake to party, dip to party), null, room = 1, now = now).size)
        assertEquals(0, ListNotifications.dueReminders(listOf(cake to party), null, room = -3, now = now).size)
        // On a shared list only the user's own and nobody's items remind, and the person isn't named.
        val shared = party.copy(isSharedRemotely = true)
        val napkins = ListItem(name = "Napkins", emoji = "🧻", dueDate = utc("2026-10-21T18:00:00Z"))
        val sharedNotices = ListNotifications.dueReminders(listOf(cake to shared, napkins to shared), null, 5, now = now)
        assertEquals(listOf("⏰ 🧻 Napkins"), sharedNotices.map { it.notice.title })
        val mine = napkins.copy(assignedTo = "Lily", assignedToUserId = "me")
        assertEquals(
            "Due now · 🎉 Party",
            ListNotifications
                .dueReminders(listOf(mine to shared), "ME", 5, now = now)
                .single()
                .notice.body,
        )
    }

    // Wording

    @Test
    fun `due text says when in plain words`() {
        val now = utc("2026-10-20T12:00:00Z") // a Tuesday
        assertEquals("Due today, 18:00", DueText.text(utc("2026-10-20T18:00:00Z"), now, gmt, gb))
        assertEquals("Due tomorrow, 09:00", DueText.text(utc("2026-10-21T09:00:00Z"), now, gmt, gb))
        assertEquals("Due Fri, 18:00", DueText.text(utc("2026-10-23T18:00:00Z"), now, gmt, gb))
        assertEquals("Due 5 Nov", DueText.text(utc("2026-11-05T18:00:00Z"), now, gmt, gb))
        assertEquals("Overdue · Mon, 18:00", DueText.text(utc("2026-10-19T18:00:00Z"), now, gmt, gb))
        assertEquals("Overdue · today, 09:00", DueText.text(utc("2026-10-20T09:00:00Z"), now, gmt, gb))
        assertEquals("Due Nov 5", DueText.text(utc("2026-11-05T18:00:00Z"), now, gmt, Locale.US))
        // The device's 12/24-hour choice, as iOS's formats follow its 24-Hour Time switch.
        assertEquals("Due today, 6:00 pm", DueText.text(utc("2026-10-20T18:00:00Z"), now, gmt, gb, use24Hour = false))
        assertEquals("Due tomorrow, 09:00", DueText.text(utc("2026-10-21T09:00:00Z"), now, gmt, Locale.US, use24Hour = true))
        assertEquals("Due today, 6:00 PM", DueText.text(utc("2026-10-20T18:00:00Z"), now, gmt, Locale.US).replace('\u202F', ' '))
    }

    @Test
    fun `due text is the same with cached formatters in every locale`() {
        val now = utc("2026-10-20T12:00:00Z")
        val evening = utc("2026-10-20T18:00:00Z")
        val far = utc("2026-11-05T18:00:00Z")
        val nbsp = { text: String -> text.replace('\u202F', ' ').replace('\u00A0', ' ') }
        val berlin = ZoneId.of("Europe/Berlin")
        repeat(3) {
            assertEquals("Due today, 18:00", DueText.text(evening, now, gmt, Locale.UK))
            assertEquals("Due today, 6:00 PM", nbsp(DueText.text(evening, now, gmt, Locale.US)))
            assertEquals("Due today, 18:00", DueText.text(evening, now, gmt, Locale.GERMANY))
            assertEquals("Due today, 6:00 pm", nbsp(DueText.text(evening, now, gmt, Locale.UK, use24Hour = false)))
            assertEquals("Due today, 18:00", DueText.text(evening, now, gmt, Locale.US, use24Hour = true))
            assertEquals("Due today, 18:00", DueText.text(evening, now, gmt, Locale.GERMANY, use24Hour = true))
            assertEquals("Due 5 Nov", DueText.text(far, now, gmt, Locale.UK))
            assertEquals("Due Nov 5", DueText.text(far, now, gmt, Locale.US))
            assertEquals("Due Fri, 18:00", DueText.text(utc("2026-10-23T18:00:00Z"), now, gmt, Locale.UK))
            assertEquals("Due Fri, 18:00", DueText.text(utc("2026-10-23T18:00:00Z"), now, gmt, Locale.US, use24Hour = true))
            // A time-zone change moves the clock and nothing else.
            assertEquals("Due today, 20:00", DueText.text(evening, now, berlin, Locale.UK))
            assertEquals("Due today, 18:00", DueText.text(evening, now, gmt, Locale.UK))
            assertEquals("18:00", DueText.time(evening, gmt, Locale.UK))
            assertEquals("6:00 PM", nbsp(DueText.time(evening, gmt, Locale.US)))
            assertEquals("6:00 pm", nbsp(DueText.time(evening, gmt, Locale.GERMANY, use24Hour = false)).lowercase())
        }
    }

    @Test
    fun `a due reminder fires at the start of its minute, and not once that minute has begun`() {
        val party = ClearList(name = "Party", emoji = "🎉")
        val now = utc("2026-10-20T12:00:10Z")
        val cake = ListItem(name = "Cake", emoji = "🎂", dueDate = utc("2026-10-20T18:00:45Z"))
        val reminder = ListNotifications.dueReminders(listOf(cake to party), null, 5, now = now, zone = london).single()
        assertEquals(utc("2026-10-20T18:00:00Z"), reminder.at)
        assertEquals(ListNotifications.dueId(cake.id), reminder.id)
        assertEquals("clearlist.due.${cake.id.toString().uppercase()}", reminder.id)
        assertEquals(party.id, reminder.notice.listId)
        // Due later in the minute that has begun: iOS's calendar trigger has no date left to fire on.
        val soon = cake.copy(dueDate = utc("2026-10-20T12:00:50Z"))
        assertEquals(emptyList(), ListNotifications.dueReminders(listOf(soon to party), null, 5, now = now, zone = london))
        assertEquals(
            1,
            ListNotifications.dueReminders(listOf(soon to party), null, 5, now = utc("2026-10-20T11:59:59Z"), zone = london).size,
        )
        // A half-hour zone keeps the same minutes.
        val kolkata = ListNotifications.dueReminders(listOf(cake to party), null, 5, now = now, zone = ZoneId.of("Asia/Kolkata")).single()
        assertEquals(utc("2026-10-20T18:00:00Z"), kolkata.at)
    }

    @Test
    fun `event countdown and replies read simply`() {
        val now = utc("2026-10-20T12:00:00Z")
        assertEquals("07:00:05", EventText.liveCountdown(utc("2026-10-20T19:00:05Z"), now))
        assertEquals("3d 2h 30m", EventText.liveCountdown(utc("2026-10-23T14:30:59Z"), now))
        assertEquals("1d 0h 05m", EventText.liveCountdown(utc("2026-10-21T12:05:00Z"), now))
        assertNull(EventText.liveCountdown(now, now))
        assertNull(EventText.liveCountdown(utc("2026-10-20T09:00:00Z"), now))
        assertEquals("7h 00m", EventText.liveCountdown(utc("2026-10-20T19:00:05Z"), now, showsSeconds = false))
        // Partial seconds round down, as iOS does.
        assertEquals("00:00:01", EventText.liveCountdown(now.plusMillis(1_999), now))
        assertNull(EventText.liveCountdown(now.plusMillis(999), now))

        // Minute ticks on the boundaries until the final day, then seconds, then the event and the end of its celebration.
        val event = utc("2026-10-22T12:00:02Z")
        val schedule = EventText.countdownTicks(event, utc("2026-10-21T11:58:30Z")).toList()
        assertEquals(
            listOf(utc("2026-10-21T11:58:30Z"), utc("2026-10-21T11:59:02Z"), utc("2026-10-21T12:00:02Z"), utc("2026-10-21T12:00:03Z")),
            schedule.take(4),
        )
        assertEquals(listOf(event, utc("2026-10-22T13:00:02Z")), schedule.takeLast(2))
        assertEquals(3 + 86_400 + 1, schedule.size)
        // Low-frequency updates (always-on) tick each minute right to the end.
        val quiet = EventText.countdownTicks(event, utc("2026-10-22T11:58:30Z"), lowFrequency = true).toList()
        assertEquals(listOf(utc("2026-10-22T11:58:30Z"), utc("2026-10-22T11:59:02Z"), event, utc("2026-10-22T13:00:02Z")), quiet)
        // Started inside the celebration: one update now, one when it ends.
        assertEquals(
            listOf(utc("2026-10-22T12:30:00Z"), utc("2026-10-22T13:00:02Z")),
            EventText.countdownTicks(event, utc("2026-10-22T12:30:00Z")).toList(),
        )
        assertTrue(EventText.countdownTicks(event, utc("2026-10-22T14:00:00Z")).toList().isEmpty())

        assertEquals(EventPhase.UPCOMING, EventPhase.of(event, utc("2026-10-22T12:00:01Z")))
        assertEquals(EventPhase.CELEBRATING, EventPhase.of(event, event))
        assertEquals(EventPhase.CELEBRATING, EventPhase.of(event, utc("2026-10-22T13:00:01Z")))
        assertEquals(EventPhase.OVER, EventPhase.of(event, utc("2026-10-22T13:00:02Z")))
        assertTrue("25 Oct" in EventText.whenText(utc("2026-10-25T19:00:00Z"), gb, gmt))
        // iOS 26 joins the day and the time with "at" (docs/ios-reference/components/event-card-*.png: "Sun 1 Nov at 19:00").
        assertEquals("Sun 25 Oct at 19:00", EventText.whenText(utc("2026-10-25T19:00:00Z"), gb, gmt))
        // CLDR puts a narrow no-break space before the day period.
        assertEquals(
            "Sun 25 Oct at 7:00 pm",
            EventText.whenText(utc("2026-10-25T19:00:00Z"), gb, gmt, use24Hour = false).replace('\u202F', ' '),
        )
        assertEquals(
            "Sun, Oct 25 at 7:00 PM",
            EventText.whenText(utc("2026-10-25T19:00:00Z"), Locale.US, gmt, datePattern = "EEE, MMM d").replace('\u202F', ' '),
        )
        assertNull(EventText.rsvpSummary(emptyMap()))
        assertEquals("2 going · 1 maybe", EventText.rsvpSummary(mapOf("a" to "going", "b" to "going", "c" to "maybe", "d" to "not_going")))
        assertNull(EventText.rsvpSummary(mapOf("d" to "not_going")))
        assertEquals(utc("2026-10-21T19:00:00Z"), EventText.defaultStart(utc("2026-10-20T20:00:00Z"), gmt))
        assertEquals(utc("2026-10-20T19:00:00Z"), EventText.defaultStart(utc("2026-10-20T18:59:00Z"), gmt))
        assertEquals(utc("2026-10-20T18:00:00Z"), EventText.defaultDue(utc("2026-10-20T08:00:00Z"), gmt))
        assertEquals(utc("2026-10-21T18:00:00Z"), EventText.defaultDue(utc("2026-10-20T18:00:00Z"), gmt))
    }

    @Test
    fun `weekdays count from Sunday as on iOS`() {
        assertEquals(1, RepeatingTime.iosWeekday(java.time.DayOfWeek.SUNDAY))
        assertEquals(2, RepeatingTime.iosWeekday(java.time.DayOfWeek.MONDAY))
        assertEquals(7, RepeatingTime.iosWeekday(java.time.DayOfWeek.SATURDAY))
    }
}
