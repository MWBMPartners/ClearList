package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Each list's own notices (iOS `NotificationService.refresh`/`scheduleReminder`, ServicesNotificationService.swift), on the
 * test scheduler's clock over a fake AlarmManager: the reset notice at each next reset of a recurring list, the completion reminder while something's unticked (repeating with the cycle, or once), each in iOS's words
 * and request ids; armed again for the time after once one has fired; followed between refreshes (a schedule set, the
 * last item ticked, one unticked, a list archived, another account); remembered across a restart.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListRemindersTest {
    private class FakeAlarms : DueReminderAlarms {
        val armed = linkedMapOf<String, ListNotifications.DueReminder>()
        val calls = mutableListOf<String>()

        override fun arm(reminder: ListNotifications.DueReminder) {
            armed[reminder.id] = reminder
            calls += "arm ${reminder.id.substringBeforeLast('.')} ${reminder.at}"
        }

        override fun cancel(id: String) {
            armed.remove(id)
            calls += "cancel ${id.substringBeforeLast('.')}"
        }
    }

    private val london = ZoneId.of("Europe/London")

    /** Wednesday 28 October 2026, 09:41 in London (GMT since Sunday). */
    private val t0 = Instant.parse("2026-10-28T09:41:00Z")
    private val prefs = InMemoryPreferenceStore()
    private val alarms = FakeAlarms()
    private val account = MutableStateFlow("guest")
    private val stored = MutableStateFlow<Map<String, List<Pair<ClearList, List<ListItem>>>>>(emptyMap())

    /** Packing, resetting every Monday at 08:00 and reminding at 07:30. */
    private val packing =
        ClearList(
            name = "Packing",
            emoji = "🧳",
            recurrence = RecurrenceFrequency.WEEKLY,
            recurrenceWeekday = 2,
            recurrenceHour = 8,
            recurrenceMinute = 0,
            reminderEnabled = true,
            reminderHour = 7,
            reminderMinute = 30,
            lastResetAt = t0,
        )
    private val party =
        ClearList(name = "Party", emoji = "🎉", reminderEnabled = true, reminderDate = Instant.parse("2026-11-02T18:00:30Z"))
    private val passport = ListItem(name = "Passport")
    private val charger = ListItem(name = "Charger", isChecked = true)
    private val cake = ListItem(name = "Cake")
    private val balloons = ListItem(name = "Balloons")

    private fun store(
        scope: String,
        vararg lists: Pair<ClearList, List<ListItem>>,
    ) {
        stored.value = stored.value + (scope to lists.toList())
    }

    private fun TestScope.reminders(
        from: Instant = t0,
        zone: () -> ZoneId = { london },
    ) = ListReminders(
        scheduledLists = { scope -> stored.map { it[scope].orEmpty() } },
        accountScope = account,
        alarms = alarms,
        prefs = prefs,
        clock = { from.plusMillis(testScheduler.currentTime) },
        zone = zone,
    )

    private fun armed(list: ClearList) =
        listOf(ListNotifications.resetId(list.id), ListNotifications.reminderId(list.id)).mapNotNull { alarms.armed[it] }

    @Test
    fun `a recurring list's reset and reminder are armed at their next times with iOS's words`() =
        runTest {
            store("guest", packing to listOf(passport, charger))
            reminders().refresh()

            val (reset, reminder) = armed(packing)
            assertEquals(ListNotifications.resetId(packing.id), reset.id)
            assertEquals("clearlist.reset.${packing.id.toString().uppercase()}", reset.id)
            // Next Monday, 2 November, 08:00 and 07:30 in London (GMT).
            assertEquals(Instant.parse("2026-11-02T08:00:00Z"), reset.at)
            assertEquals("🧳 Packing", reset.notice.title)
            assertEquals("Your list has reset — time to get everything ready.", reset.notice.body)
            assertEquals(Instant.parse("2026-11-02T07:30:00Z"), reminder.at)
            assertEquals("Check you have everything on your list.", reminder.notice.body)
            assertEquals(packing.id, reminder.notice.listId)
        }

    @Test
    fun `a one-time reminder fires at its minute and names what's left, and one already passed isn't armed`() =
        runTest {
            store("guest", party to listOf(cake, balloons))
            reminders().refresh()
            val reminder = alarms.armed.getValue(ListNotifications.reminderId(party.id))
            assertEquals(Instant.parse("2026-11-02T18:00:00Z"), reminder.at)
            assertEquals("🎉 Party", reminder.notice.title)
            assertEquals("2 items still to collect. Check you have everything.", reminder.notice.body)
            assertTrue(ListNotifications.resetId(party.id) !in alarms.armed)

            store("guest", party.copy(reminderDate = t0.minusSeconds(60)) to listOf(cake))
            reminders().refresh()
            assertEquals(emptyMap(), alarms.armed)
        }

    @Test
    fun `once a notice has fired, a refresh arms the next one`() =
        runTest {
            store("guest", packing to listOf(passport))
            val reminders = reminders()
            reminders.refresh()
            // Monday 2 November, 08:00 passes: the alarm fired, and its receiver refreshes.
            advanceTimeBy(Instant.parse("2026-11-02T08:00:00Z").toEpochMilli() - t0.toEpochMilli())
            reminders.refresh()
            assertEquals(Instant.parse("2026-11-09T08:00:00Z"), alarms.armed.getValue(ListNotifications.resetId(packing.id)).at)
            assertEquals(Instant.parse("2026-11-09T07:30:00Z"), alarms.armed.getValue(ListNotifications.reminderId(packing.id)).at)
        }

    /**
     * The night the clocks go back (25 October 2026 in London: 01:30 BST, then 01:30 GMT an hour later): a daily 01:30 list's
     * notices are armed for the first 01:30, and when they fire there (the alarm's receiver refreshes with the clock at
     * 00:30Z) the next ones are the next night's 01:30, never the second 01:30 an hour on: one notice a night, as iOS's
     * trigger matches a repeated time at its first only.
     */
    @Test
    fun `on the night the clocks go back a half past one notice is armed once, then for the next night`() =
        runTest {
            val evening = Instant.parse("2026-10-24T20:00:00Z")
            val first = Instant.parse("2026-10-25T00:30:00Z")
            val nightly =
                packing.copy(
                    recurrence = RecurrenceFrequency.DAILY,
                    recurrenceWeekday = null,
                    recurrenceHour = 1,
                    recurrenceMinute = 30,
                    reminderHour = 1,
                    reminderMinute = 30,
                    lastResetAt = evening,
                )
            store("guest", nightly to listOf(passport))
            val reminders = reminders(from = evening)
            reminders.refresh()
            assertEquals(listOf(first, first), armed(nightly).map { it.at })

            // 00:30Z, the first 01:30: the notices fire and the receiver refreshes.
            advanceTimeBy(first.toEpochMilli() - evening.toEpochMilli())
            reminders.refresh()
            val nextNight = Instant.parse("2026-10-26T01:30:00Z")
            assertEquals(listOf(nextNight, nextNight), armed(nightly).map { it.at })
            val secondHalfThirty = Instant.parse("2026-10-25T01:30:00Z").toString()
            assertTrue(alarms.calls.none { it.endsWith(secondHalfThirty) }, "${alarms.calls}")
        }

    /**
     * A monthly list on the 31st, after a month without one: its notices come on the 1st at their own times, as iOS's repeating
     * `UNCalendarNotificationTrigger` fires them (it keeps the time of day), not a month later. The reset itself is at
     * midnight that day (SchedulesTest).
     */
    @Test
    fun `notices on the 31st come on the 1st at their times after a month without one`() =
        runTest {
            val rent = packing.copy(recurrence = RecurrenceFrequency.MONTHLY, recurrenceWeekday = null, recurrenceDay = 31)
            store("guest", rent to listOf(passport))
            val reminders = reminders()
            reminders.refresh()
            // Saturday 31 October, 08:00 and 07:30 in London (GMT).
            assertEquals(Instant.parse("2026-10-31T08:00:00Z"), alarms.armed.getValue(ListNotifications.resetId(rent.id)).at)
            assertEquals(Instant.parse("2026-10-31T07:30:00Z"), alarms.armed.getValue(ListNotifications.reminderId(rent.id)).at)
            advanceTimeBy(Instant.parse("2026-10-31T08:00:00Z").toEpochMilli() - t0.toEpochMilli())
            reminders.refresh()
            // November has no 31st: Tuesday 1 December, at 08:00 and 07:30.
            assertEquals(Instant.parse("2026-12-01T08:00:00Z"), alarms.armed.getValue(ListNotifications.resetId(rent.id)).at)
            assertEquals(Instant.parse("2026-12-01T07:30:00Z"), alarms.armed.getValue(ListNotifications.reminderId(rent.id)).at)
        }

    @Test
    fun `following the lists, the last item ticked cancels the reminder, unticking re-arms it, archiving cancels both`() =
        runTest {
            store("guest", packing to listOf(passport, charger))
            reminders().follow(backgroundScope)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(2, alarms.armed.size)
            alarms.calls.clear()

            // Everything ticked: a finished list never nags (iOS `cancelReminderIfComplete`); the reset stays.
            store("guest", packing to listOf(passport.copy(isChecked = true), charger))
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("cancel clearlist.reminder"), alarms.calls)
            alarms.calls.clear()

            store("guest", packing to listOf(passport, charger))
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("arm clearlist.reminder 2026-11-02T07:30:00Z"), alarms.calls)
            alarms.calls.clear()

            // Archived (the store no longer has it among the scheduled lists), or its schedule switched off.
            store("guest")
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(setOf("cancel clearlist.reset", "cancel clearlist.reminder"), alarms.calls.toSet())
            assertEquals(emptyMap(), alarms.armed)
        }

    @Test
    fun `a schedule changed in the sheet moves its notices, and another account's lists replace the last one's`() =
        runTest {
            store("guest", packing to listOf(passport))
            store("me", party to listOf(cake))
            reminders().follow(backgroundScope)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            alarms.calls.clear()

            store("guest", packing.copy(recurrence = RecurrenceFrequency.DAILY) to listOf(passport))
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            // Daily: tomorrow (Thursday 29 October) at 08:00 and 07:30.
            assertEquals(
                setOf("arm clearlist.reset 2026-10-29T08:00:00Z", "arm clearlist.reminder 2026-10-29T07:30:00Z"),
                alarms.calls.toSet(),
            )

            account.value = "me"
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf(ListNotifications.reminderId(party.id)), alarms.armed.keys.toList())
        }

    @Test
    fun `what was armed is remembered, so a later run cancels what's no longer wanted`() =
        runTest {
            store("guest", packing to listOf(passport))
            reminders().refresh()
            store("guest")
            alarms.calls.clear()
            // The app starts again: a new instance over the same record.
            reminders().refresh()
            assertEquals(setOf("cancel clearlist.reset", "cancel clearlist.reminder"), alarms.calls.toSet())
            assertEquals(null, prefs.getString(ListReminders.KEY))
        }

    @Test
    fun `a new time zone moves a repeating notice to its time there`() =
        runTest {
            store("guest", packing.copy(reminderEnabled = false) to listOf(passport))
            var zone = london
            val reminders = reminders { zone }
            reminders.refresh()
            zone = ZoneId.of("America/New_York")
            reminders.refresh()
            // Monday 2 November 08:00 in New York (EST, 5 h behind).
            assertEquals(Instant.parse("2026-11-02T13:00:00Z"), alarms.armed.getValue(ListNotifications.resetId(packing.id)).at)
        }
}
