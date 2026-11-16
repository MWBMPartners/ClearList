package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `ReminderScheduleTests` and `ReminderCalendarTests` (ReminderScheduleTests.swift, TB6 IOS-T37), the pure half: the
 * frequency labels, what a list resets and reminds at per frequency (iOS `recurrenceComponents`, `reminderComponents`; here
 * [ListSchedule.resetTime] and [ListSchedule.repeatingReminderTime]), and the next resets across clock changes and month ends
 * (iOS `nextResetDate`, `Calendar.nextDate` with `.nextTime`; here [ListSchedule.nextResetDate] and [RepeatingTime]). What is
 * armed with these is ListRemindersPortTest's (core:data).
 */
class ReminderSchedulePortTest {
    private val london = "Europe/London"
    private val newYork = "America/New_York"

    /** Local wall-clock text of [instant] in [zone]: "2026-03-29 09:00 +01:00", as the iOS tests write it. */
    private fun wall(
        instant: Instant?,
        zone: String,
    ): String =
        instant?.let { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx", Locale.UK).withZone(ZoneId.of(zone)).format(it) } ?: "nil"

    /** A list resetting (and reminding) at [hour]:[minute] (iOS `ReminderCalendarTests.list`). */
    private fun list(
        frequency: RecurrenceFrequency,
        hour: Int,
        minute: Int = 0,
        weekday: Int? = null,
        day: Int? = null,
    ) = ClearList(
        name = "Chores",
        listType = ListType.TODO,
        recurrence = frequency,
        recurrenceHour = hour,
        recurrenceMinute = minute,
        recurrenceWeekday = weekday,
        recurrenceDay = day,
        reminderHour = hour,
        reminderMinute = minute,
    )

    /** Noon on that day in [zone] (iOS `start`). */
    private fun start(
        zone: String,
        year: Int,
        month: Int,
        day: Int,
    ): Instant = LocalDateTime.of(year, month, day, 12, 0).atZone(ZoneId.of(zone)).toInstant()

    private fun at(
        zone: String,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0,
    ): Instant = LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.of(zone)).toInstant()

    /** The next [count] reset instants as wall-clock text, cut to [length] characters (iOS `resets`). */
    private fun resets(
        list: ClearList,
        zone: String,
        from: Instant,
        count: Int,
        length: Int = 22,
    ): List<String> {
        var cursor = from
        val out = mutableListOf<String>()
        repeat(count) {
            val next = ListSchedule.nextResetDate(list, cursor, ZoneId.of(zone))
            if (next == null) {
                out += "nil"
                return out
            }
            out += wall(next, zone).take(length)
            cursor = next
        }
        return out
    }

    // Labels

    @Test
    fun theFrequencyLabelsAndRawValues() {
        assertEquals(listOf("Off", "Daily", "Weekly", "Monthly"), RecurrenceFrequency.entries.map(ListSchedule::label))
        assertEquals(listOf(0, 1, 2, 3), RecurrenceFrequency.entries.map { it.value })
        val plain = ClearList(name = "Packing", emoji = "🧳", listType = ListType.TODO)
        assertTrue(plain.recurrence == RecurrenceFrequency.OFF && !ListSchedule.isRecurring(plain) && !ListSchedule.hasSchedule(plain))
        // A stored value no frequency has reads as off.
        assertEquals(RecurrenceFrequency.OFF, RecurrenceFrequency.fromValue(99))
        val weekly = plain.copy(recurrence = RecurrenceFrequency.fromValue(2))
        assertTrue(weekly.recurrence.value == 2 && ListSchedule.isRecurring(weekly) && ListSchedule.hasSchedule(weekly))
        val reminding = plain.copy(recurrence = RecurrenceFrequency.OFF, reminderEnabled = true)
        assertTrue(ListSchedule.hasSchedule(reminding) && !ListSchedule.isRecurring(reminding))
    }

    // Components

    @Test
    fun resetAndReminderComponentsPerFrequency() {
        val off = ClearList(name = "Packing", recurrenceHour = 7, recurrenceMinute = 45, reminderHour = 18, reminderMinute = 15)
        assertNull(ListSchedule.resetTime(off))
        assertNull(ListSchedule.repeatingReminderTime(off))
        val daily = off.copy(recurrence = RecurrenceFrequency.DAILY)
        assertEquals(RepeatingTime(7, 45), ListSchedule.resetTime(daily))
        assertEquals(RepeatingTime(18, 15), ListSchedule.repeatingReminderTime(daily))
        // Weekly: Sunday unless set; the reminder's own weekday, else the reset's, else Sunday.
        val weekly = off.copy(recurrence = RecurrenceFrequency.WEEKLY)
        assertEquals(RepeatingTime(7, 45, weekday = 1), ListSchedule.resetTime(weekly))
        assertEquals(RepeatingTime(18, 15, weekday = 1), ListSchedule.repeatingReminderTime(weekly))
        val friday = weekly.copy(recurrenceWeekday = 6)
        assertEquals(RepeatingTime(7, 45, weekday = 6), ListSchedule.resetTime(friday))
        assertEquals(RepeatingTime(18, 15, weekday = 6), ListSchedule.repeatingReminderTime(friday))
        val wednesday = friday.copy(reminderWeekday = 4)
        assertEquals(RepeatingTime(18, 15, weekday = 4), ListSchedule.repeatingReminderTime(wednesday))
        assertEquals(RepeatingTime(7, 45, weekday = 6), ListSchedule.resetTime(wednesday))
        // Monthly: the 1st unless set; the reminder follows the reset's day, never a day of its own.
        val monthly = wednesday.copy(recurrence = RecurrenceFrequency.MONTHLY)
        assertEquals(RepeatingTime(7, 45, dayOfMonth = 1), ListSchedule.resetTime(monthly))
        assertEquals(RepeatingTime(18, 15, dayOfMonth = 1), ListSchedule.repeatingReminderTime(monthly))
        val thirtyFirst = monthly.copy(recurrenceDay = 31)
        assertEquals(RepeatingTime(7, 45, dayOfMonth = 31), ListSchedule.resetTime(thirtyFirst))
        assertEquals(RepeatingTime(18, 15, dayOfMonth = 31), ListSchedule.repeatingReminderTime(thirtyFirst))
    }

    // Weekly across DST

    @Test
    fun weeklyAcrossSpringForwardInLondon() {
        val from = start(london, 2026, 3, 20)
        // 29 March 2026: 01:00 GMT jumps to 02:00 BST. A 01:30 reset that Sunday does not exist and lands on 02:00.
        assertEquals(
            listOf("2026-03-22 01:30 +00:00", "2026-03-29 02:00 +01:00", "2026-04-05 01:30 +01:00", "2026-04-12 01:30 +01:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 1, 30, weekday = 1), london, from, 4, 28),
        )
        // 02:30 exists once the clock has jumped: same wall time, new offset.
        assertEquals(
            listOf("2026-03-22 02:30 +00:00", "2026-03-29 02:30 +01:00", "2026-04-05 02:30 +01:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 2, 30, weekday = 1), london, from, 3, 28),
        )
    }

    @Test
    fun weeklyAcrossFallBackInLondon() {
        val from = start(london, 2026, 10, 20)
        // 25 October 2026: 02:00 BST falls back to 01:00 GMT, so 01:30 happens twice; the first one is used.
        assertEquals(
            listOf("2026-10-25 01:30 +01:00", "2026-11-01 01:30 +00:00", "2026-11-08 01:30 +00:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 1, 30, weekday = 1), london, from, 3, 28),
        )
        assertEquals(
            listOf("2026-10-25 02:30 +00:00", "2026-11-01 02:30 +00:00", "2026-11-08 02:30 +00:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 2, 30, weekday = 1), london, from, 3, 28),
        )
        // Past the first 01:30 the second is not used: the next one is a week on.
        val first = Instant.parse("2026-10-25T01:30:00+01:00")
        val weekly = list(RecurrenceFrequency.WEEKLY, 1, 30, weekday = 1)
        assertEquals("2026-11-01 01:30 +00:00", wall(ListSchedule.nextResetDate(weekly, first, ZoneId.of(london)), london))
        val daily = list(RecurrenceFrequency.DAILY, 1, 30)
        assertEquals("2026-10-26 01:30 +00:00", wall(ListSchedule.nextResetDate(daily, first, ZoneId.of(london)), london))
    }

    /**
     * 8 March 2026: 02:00 EST jumps to 03:00 EDT; 1 November 2026: 02:00 EDT falls back to 01:00 EST. iOS leaves out the weekly 02:30
     * inside the spring gap (it skips that Sunday, docs/IOS_RECOMMENDED_CHANGES.md 1.44); Android moves it to the end of the gap,
     * 03:00, as iOS's monthly path and the London weekly do, which is right, so it is asserted here.
     */
    @Test
    fun weeklyAcrossBothClockChangesInNewYork() {
        val spring = start(newYork, 2026, 3, 1)
        assertEquals(
            listOf("2026-03-08 01:30 -05:00", "2026-03-15 01:30 -04:00", "2026-03-22 01:30 -04:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 1, 30, weekday = 1), newYork, spring, 3, 28),
        )
        assertEquals(
            listOf("2026-03-08 03:00 -04:00", "2026-03-15 02:30 -04:00", "2026-03-22 02:30 -04:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 2, 30, weekday = 1), newYork, spring, 3, 28),
        )
        assertEquals(
            listOf("2026-03-08 03:00 -04:00", "2026-03-15 03:00 -04:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 3, 0, weekday = 1), newYork, spring, 2, 28),
        )
        val autumn = start(newYork, 2026, 10, 20)
        assertEquals(
            listOf("2026-10-25 01:30 -04:00", "2026-11-01 01:30 -04:00", "2026-11-08 01:30 -05:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 1, 30, weekday = 1), newYork, autumn, 3, 28),
        )
        assertEquals(
            listOf("2026-10-25 02:30 -04:00", "2026-11-01 02:30 -05:00", "2026-11-08 02:30 -05:00"),
            resets(list(RecurrenceFrequency.WEEKLY, 2, 30, weekday = 1), newYork, autumn, 3, 28),
        )
    }

    // Monthly across DST

    @Test
    fun monthlyAcrossClockChanges() {
        // London, 28 March 2027 (spring) and 31 October 2027 (autumn); New York, 14 March and 7 November 2027.
        assertEquals(
            listOf("2027-02-28 01:30 +00:00", "2027-03-28 02:00 +01:00", "2027-04-28 01:30 +01:00"),
            resets(list(RecurrenceFrequency.MONTHLY, 1, 30, day = 28), london, start(london, 2027, 2, 15), 3, 28),
        )
        assertEquals(
            listOf("2027-02-28 02:30 +00:00", "2027-03-28 02:30 +01:00", "2027-04-28 02:30 +01:00"),
            resets(list(RecurrenceFrequency.MONTHLY, 2, 30, day = 28), london, start(london, 2027, 2, 15), 3, 28),
        )
        assertEquals(
            listOf("2027-03-14 03:00 -04:00", "2027-04-14 02:30 -04:00", "2027-05-14 02:30 -04:00"),
            resets(list(RecurrenceFrequency.MONTHLY, 2, 30, day = 14), newYork, start(newYork, 2027, 2, 15), 3, 28),
        )
        assertEquals(
            listOf("2027-11-07 01:30 -04:00", "2027-12-07 01:30 -05:00", "2028-01-07 01:30 -05:00"),
            resets(list(RecurrenceFrequency.MONTHLY, 1, 30, day = 7), newYork, start(newYork, 2027, 10, 15), 3, 28),
        )
        assertEquals(
            listOf("2027-11-07 02:30 -05:00", "2027-12-07 02:30 -05:00", "2028-01-07 02:30 -05:00"),
            resets(list(RecurrenceFrequency.MONTHLY, 2, 30, day = 7), newYork, start(newYork, 2027, 10, 15), 3, 28),
        )
    }

    /**
     * The reminder uses the same weekday / day as the reset, at its own time, resolved with the same calendar rule as the reset
     * ([RepeatingTime.nextAfter]); Android arms the notice by [RepeatingTime.nextTriggerAfter], which gives the same here.
     */
    @Test
    fun theRemindersComponentsResolveLikeTheResets() {
        val zone = ZoneId.of(london)
        val weekly = list(RecurrenceFrequency.WEEKLY, 20, weekday = 1).copy(reminderHour = 1, reminderMinute = 30)
        val time = assertNotNull(ListSchedule.repeatingReminderTime(weekly))
        for (resolve in listOf(time::nextAfter, time::nextTriggerAfter)) {
            assertEquals("2026-03-29 02:00 +01:00", wall(resolve(start(london, 2026, 3, 23), zone), london))
            assertEquals("2026-10-25 01:30 +01:00", wall(resolve(start(london, 2026, 10, 21), zone), london))
        }
        // A reminder on its own weekday, in New York.
        val ny = list(RecurrenceFrequency.WEEKLY, 20, weekday = 1).copy(reminderWeekday = 2, reminderHour = 9, reminderMinute = 0)
        val monday = assertNotNull(ListSchedule.repeatingReminderTime(ny)).nextAfter(start(newYork, 2026, 3, 5), ZoneId.of(newYork))
        assertEquals("2026-03-09 09:00 -04:00", wall(monday, newYork))
    }

    // Month ends

    /**
     * Reset dates (to the minute) of a monthly list on the 29th-31st, December 2027 to March 2029, through short months and the
     * leap day of February 2028. A month without the day resets at 00:00 on the 1st of the next month, and the cycle then
     * carries on from the real day.
     */
    private fun monthEnd(
        day: Int,
        zone: String,
    ): List<String> = resets(list(RecurrenceFrequency.MONTHLY, 9, day = day), zone, start(zone, 2027, 12, 15), 16, 16)

    @Test
    fun monthlyResetsOnTheTwentyNinthSkipOnlyAMonthWithoutTheDay() {
        val expected =
            listOf(
                "2027-12-29 09:00",
                "2028-01-29 09:00",
                "2028-02-29 09:00",
                "2028-03-29 09:00",
                "2028-04-29 09:00",
                "2028-05-29 09:00",
                "2028-06-29 09:00",
                "2028-07-29 09:00",
                "2028-08-29 09:00",
                "2028-09-29 09:00",
                "2028-10-29 09:00",
                "2028-11-29 09:00",
                "2028-12-29 09:00",
                "2029-01-29 09:00",
                // February 2029 has no 29th.
                "2029-03-01 00:00",
                "2029-03-29 09:00",
            )
        for (zone in listOf(london, newYork)) assertEquals(expected, monthEnd(29, zone), zone)
    }

    @Test
    fun monthlyResetsOnTheThirtiethFallToMidnightOnTheFirstAfterFebruary() {
        val expected =
            listOf(
                "2027-12-30 09:00",
                "2028-01-30 09:00",
                // February 2028 (a leap year) has no 30th.
                "2028-03-01 00:00",
                "2028-03-30 09:00",
                "2028-04-30 09:00",
                "2028-05-30 09:00",
                "2028-06-30 09:00",
                "2028-07-30 09:00",
                "2028-08-30 09:00",
                "2028-09-30 09:00",
                "2028-10-30 09:00",
                "2028-11-30 09:00",
                "2028-12-30 09:00",
                "2029-01-30 09:00",
                "2029-03-01 00:00",
                "2029-03-30 09:00",
            )
        for (zone in listOf(london, newYork)) assertEquals(expected, monthEnd(30, zone), zone)
    }

    @Test
    fun monthlyResetsOnTheThirtyFirstFallToMidnightOnTheFirstAfterEveryShortMonth() {
        val expected =
            listOf(
                "2027-12-31 09:00",
                "2028-01-31 09:00",
                "2028-03-01 00:00", // February
                "2028-03-31 09:00",
                "2028-05-01 00:00", // April
                "2028-05-31 09:00",
                "2028-07-01 00:00", // June
                "2028-07-31 09:00",
                "2028-08-31 09:00",
                "2028-10-01 00:00", // September
                "2028-10-31 09:00",
                "2028-12-01 00:00", // November
                "2028-12-31 09:00",
                "2029-01-31 09:00",
                "2029-03-01 00:00",
                "2029-03-31 09:00",
            )
        for (zone in listOf(london, newYork)) assertEquals(expected, monthEnd(31, zone), zone)
    }

    /**
     * Reset on the 31st, last done 31 March 09:00; by 2 May the due reset is the one at 00:00 on 1 May (April has no 31st), not
     * one at 09:00. Android's reconcile reads it through [ListSchedule.dueReset] (iOS `reconcile` calls `latestResetDate`).
     */
    @Test
    fun aMidnightFirstOfMonthResetIsWhatReconcileSeesAsDue() {
        val zone = ZoneId.of(london)
        val list = list(RecurrenceFrequency.MONTHLY, 9, day = 31)
        val last = at(london, 2028, 3, 31, 9)
        val now = at(london, 2028, 5, 2, 12)
        assertEquals("2028-05-01 00:00 +01:00", wall(ListSchedule.latestResetDate(list, last, now, zone), london))
        assertEquals("2028-05-01 00:00 +01:00", wall(ListSchedule.dueReset(list.copy(lastResetAt = last), now, zone), london))
        // Before the 1st has begun there is nothing due.
        val before = at(london, 2028, 4, 30, 23, 59)
        assertNull(ListSchedule.latestResetDate(list, last, before, zone))
        assertNull(ListSchedule.dueReset(list.copy(lastResetAt = last), before, zone))
        // One missed cycle is one reset (the latest), not two.
        val june = at(london, 2028, 5, 31, 10)
        assertEquals("2028-05-31 09:00 +01:00", wall(ListSchedule.latestResetDate(list, last, june, zone), london))
    }

    @Test
    fun aMonthlyListWithoutADayResetsOnTheFirstAt() {
        val monthly = list(RecurrenceFrequency.MONTHLY, 6, 15)
        assertEquals(
            listOf("2027-01-01 06:15", "2027-02-01 06:15", "2027-03-01 06:15"),
            resets(monthly, london, start(london, 2026, 12, 15), 3, 16),
        )
        assertNull(ListSchedule.nextResetDate(list(RecurrenceFrequency.OFF, 6), Instant.now(), ZoneId.of(london)))
        assertEquals(
            "2026-03-29 06:00 +01:00",
            wall(ListSchedule.nextResetDate(list(RecurrenceFrequency.DAILY, 6), start(london, 2026, 3, 28), ZoneId.of(london)), london),
        )
    }

    // The notification trigger at a month end

    /**
     * The reset's calendar maths puts a day-less month's reset at 00:00 on the 1st; the notice instead fires on the 1st at its own
     * time. iOS reads this from a one-time `UNCalendarNotificationTrigger` for a date that isn't there (31 April 2027 09:00);
     * Android's notices are armed as [RepeatingTime.nextTriggerAfter] (ListReminders), asked here from the start of that month.
     */
    @Test
    fun theSystemsTriggerFiresOnTheFirstAtTheOwnTimeWhereTheDayDoesNotExist() {
        val cases =
            listOf(
                listOf(2027, 4, 31) to "2027-05-01 09:00",
                listOf(2027, 2, 29) to "2027-03-01 09:00",
                listOf(2027, 2, 30) to "2027-03-01 09:00",
                listOf(2028, 2, 30) to "2028-03-01 09:00",
                listOf(2027, 6, 31) to "2027-07-01 09:00",
                listOf(2028, 2, 29) to "2028-02-29 09:00",
            )
        for (zone in listOf(london, newYork)) {
            for ((date, expected) in cases) {
                val (year, month, day) = date
                val monthStart = at(zone, year, month, 1, 0)
                val fires =
                    assertNotNull(RepeatingTime(9, 0, dayOfMonth = day).nextTriggerAfter(monthStart, ZoneId.of(zone)), "$zone $date")
                assertEquals(expected, wall(fires, zone).take(16), "$zone $date")
            }
        }
    }

    /**
     * Whatever today is, the next notice of the 31st is at 09:00 on a 31st, or at 09:00 on the 1st after a month without one; the
     * 29th and 30th likewise. iOS asks from now; here from now and from every day of 2027 and 2028 too.
     */
    @Test
    fun aRepeatingMonthEndTriggerNeverFiresOnADayThatIsNotThere() {
        for (zone in listOf(london, newYork)) {
            val id = ZoneId.of(zone)
            val froms = listOf(Instant.now()) + (0L until 731L).map { start(zone, 2027, 1, 1).plusSeconds(it * 86_400) }
            for (day in listOf(29, 30, 31)) {
                val time = assertNotNull(ListSchedule.resetTime(list(RecurrenceFrequency.MONTHLY, 9, day = day)))
                for (from in froms) {
                    val fires = assertNotNull(time.nextTriggerAfter(from, id), "$zone $day $from").atZone(id)
                    assertTrue(fires.hour == 9 && fires.minute == 0, "$zone $day $from: $fires")
                    if (fires.dayOfMonth != day) {
                        assertEquals(1, fires.dayOfMonth, "$zone $day $from")
                        assertTrue(fires.minusDays(1).dayOfMonth < day, "the day before the 1st is the end of a month with no $day")
                    }
                    assertTrue(fires.toInstant() > from)
                }
            }
        }
    }
}
