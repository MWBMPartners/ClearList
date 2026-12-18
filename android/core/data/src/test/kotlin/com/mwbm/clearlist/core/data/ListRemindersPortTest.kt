package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ListScheduleForm
import com.mwbm.clearlist.core.featureslogic.RepeatingTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `ReminderScheduleTests` (ReminderScheduleTests.swift, TB6 IOS-T37), the scheduling half: what a list arms (ids, words,
 * triggers) through a fake alarm manager, as iOS checks it through a fake notification centre. iOS `NotificationService.refresh`,
 * `scheduleReminder` and `cancelReminderIfComplete` are Android's [ListReminders] ([ListReminders.refresh], and [ListReminders.follow]
 * for a tick or an untick), over [ListNotifications.reset] and [ListNotifications.reminder]; `refreshDueReminders` is [DueReminders].
 *
 * Platform notes: iOS's repeating calendar requests fire on their own, so its tests read the trigger's components; Android's alarms
 * fire once, so each is armed at its next time ([RepeatingTime.nextTriggerAfter]) and these read that time, and the repeating
 * trigger [ListNotifications] hands over. iOS removes both ids before every arming (its centre can't be asked cheaply);
 * Android's ledger cancels only what is no longer wanted, so there is no removal order to check.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListRemindersPortTest {
    /** A fake AlarmManager: the alarms armed now, by id, and every call in order. */
    private class FakeAlarms : DueReminderAlarms {
        val armed = linkedMapOf<String, ListNotifications.DueReminder>()
        val calls = mutableListOf<String>()

        override fun arm(reminder: ListNotifications.DueReminder) {
            armed[reminder.id] = reminder
            calls += "arm ${reminder.id.substringBeforeLast('.')}"
        }

        override fun cancel(id: String) {
            armed.remove(id)
            calls += "cancel ${id.substringBeforeLast('.')}"
        }
    }

    private val london = ZoneId.of("Europe/London")

    /** Wednesday 28 October 2026, 09:41 in London (GMT). */
    private val t0 = Instant.parse("2026-10-28T09:41:00Z")
    private val prefs = InMemoryPreferenceStore()
    private val alarms = FakeAlarms()
    private val account = MutableStateFlow("guest")
    private val stored = MutableStateFlow<List<Pair<ClearList, List<ListItem>>>>(emptyList())

    private fun store(vararg lists: Pair<ClearList, List<ListItem>>) {
        stored.value = lists.toList()
    }

    private fun TestScope.reminders() =
        ListReminders(
            scheduledLists = { stored.map { it } },
            accountScope = account,
            alarms = alarms,
            prefs = prefs,
            clock = { t0.plusMillis(testScheduler.currentTime) },
            zone = { london },
        )

    private fun TestScope.settle() {
        advanceTimeBy(DueReminders.SETTLE)
        runCurrent()
    }

    /** A list with [open] items still to tick (iOS `list(_:open:)`). */
    private fun list(
        name: String = "Packing",
        open: Int = 2,
    ): Pair<ClearList, List<ListItem>> =
        ClearList(name = name, emoji = "🧳", listType = ListType.TODO) to (0 until open).map { ListItem(name = "Item $it", sortOrder = it) }

    private fun resetId(list: ClearList) = ListNotifications.resetId(list.id)

    private fun reminderId(list: ClearList) = ListNotifications.reminderId(list.id)

    // Scheduling the reset

    @Test
    fun aRecurringListSchedulesARepeatingResetWithItsWords() =
        runTest {
            val (plain, items) = list("Packing")
            val packing =
                plain.copy(
                    recurrence = RecurrenceFrequency.WEEKLY,
                    recurrenceWeekday = 2,
                    recurrenceHour = 8,
                    recurrenceMinute = 30,
                    lastResetAt = t0,
                )
            store(packing to items)
            reminders().refresh()
            val reset = assertNotNull(alarms.armed[resetId(packing)])
            assertEquals("clearlist.reset.${packing.id.toString().uppercase()}", reset.id)
            assertEquals("🧳 Packing", reset.notice.title)
            assertEquals("Your list has reset — time to get everything ready.", reset.notice.body)
            assertEquals(packing.id, reset.notice.listId)
            // Repeating, on Mondays at 08:30: armed for the next one, Monday 2 November (GMT).
            val (_, trigger) = assertNotNull(ListNotifications.reset(packing))
            assertEquals(RepeatingTime(8, 30, weekday = 2), assertIs<ListNotifications.Trigger.Repeating>(trigger).time)
            assertEquals(Instant.parse("2026-11-02T08:30:00Z"), reset.at)
            assertEquals(listOf(resetId(packing)), alarms.armed.keys.toList())

            // Arming starts the reset clock: on Android the Schedule sheet does, as it sets the frequency (iOS's `refresh` does when
            // the clock hasn't started). A refresh never moves it: the notices are read from the lists, never written back.
            assertEquals(t0, ListScheduleForm.repeating(plain, RecurrenceFrequency.WEEKLY, t0).lastResetAt)
            val started = packing.copy(lastResetAt = Instant.ofEpochSecond(1_000))
            store(started to items)
            reminders().refresh()
            assertEquals(
                Instant.ofEpochSecond(1_000),
                stored.value
                    .single()
                    .first.lastResetAt,
            )
            assertEquals(Instant.parse("2026-11-02T08:30:00Z"), alarms.armed.getValue(resetId(packing)).at)
        }

    @Test
    fun aListWithNoRecurrenceOrAnArchivedOneSchedulesNoReset() =
        runTest {
            val plain = list()
            val (daily, dailyItems) = list("Chores")
            val reminding = daily.copy(recurrence = RecurrenceFrequency.DAILY, reminderEnabled = true)
            val archived = reminding.copy(isArchived = true)
            store(plain, archived to dailyItems)
            reminders().refresh()
            assertTrue(alarms.armed.isEmpty())

            // Armed, then archived: cancelled all the same.
            store(reminding to dailyItems)
            reminders().refresh()
            assertEquals(setOf(resetId(reminding), reminderId(reminding)), alarms.armed.keys)
            alarms.calls.clear()
            store(archived to dailyItems)
            reminders().refresh()
            assertTrue(alarms.armed.isEmpty())
            assertEquals(setOf("cancel clearlist.reset", "cancel clearlist.reminder"), alarms.calls.toSet())
        }

    @Test
    fun refreshReplacesWhatWasScheduled() =
        runTest {
            val (plain, items) = list()
            val six = plain.copy(recurrence = RecurrenceFrequency.DAILY, recurrenceHour = 6, recurrenceMinute = 0)
            val reminders = reminders()
            store(six to items)
            reminders.refresh()
            assertEquals(Instant.parse("2026-10-29T06:00:00Z"), alarms.armed.getValue(resetId(six)).at)
            val nine = six.copy(recurrenceHour = 21)
            store(nine to items)
            reminders.refresh()
            assertEquals(listOf(resetId(nine)), alarms.armed.keys.toList())
            assertEquals(Instant.parse("2026-10-28T21:00:00Z"), alarms.armed.getValue(resetId(nine)).at)
            assertEquals(RepeatingTime(21, 0), (ListNotifications.reset(nine)!!.second as ListNotifications.Trigger.Repeating).time)
            store(nine.copy(recurrence = RecurrenceFrequency.OFF) to items)
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            // A list deleted (iOS `cancel`) is no longer among the scheduled lists: what it had armed goes.
            store(nine to items)
            reminders.refresh()
            alarms.calls.clear()
            store()
            reminders.refresh()
            assertEquals(listOf("cancel clearlist.reset"), alarms.calls)
            assertTrue(alarms.armed.isEmpty())
        }

    // Scheduling the reminder

    @Test
    fun aRecurringListsReminderRepeatsWithoutACount() =
        runTest {
            val (plain, items) = list(open = 3)
            val monthly =
                plain.copy(
                    recurrence = RecurrenceFrequency.MONTHLY,
                    recurrenceDay = 15,
                    reminderEnabled = true,
                    reminderHour = 17,
                    reminderMinute = 5,
                )
            store(monthly to items)
            reminders().refresh()
            assertEquals(setOf(resetId(monthly), reminderId(monthly)), alarms.armed.keys)
            val reminder = alarms.armed.getValue(reminderId(monthly))
            assertEquals("🧳 Packing", reminder.notice.title)
            assertEquals("Check you have everything on your list.", reminder.notice.body)
            assertEquals(monthly.id, reminder.notice.listId)
            val (_, trigger) = assertNotNull(ListNotifications.reminder(monthly, items, t0))
            assertEquals(RepeatingTime(17, 5, dayOfMonth = 15), assertIs<ListNotifications.Trigger.Repeating>(trigger).time)
            assertEquals(Instant.parse("2026-11-15T17:05:00Z"), reminder.at)
        }

    @Test
    fun aOneTimeReminderNamesTheRemainingCountAndFiresOnce() =
        runTest {
            val (plain, items) = list(open = 3)
            val due = t0.plusSeconds(3 * 86_400L + 25)
            val once = plain.copy(reminderEnabled = true, reminderDate = due)
            store(once to items)
            val reminders = reminders()
            reminders.refresh()
            val reminder = alarms.armed.getValue(reminderId(once))
            assertEquals("3 items still to collect. Check you have everything.", reminder.notice.body)
            assertIs<ListNotifications.Trigger.Once>(ListNotifications.reminder(once, items, t0)!!.second)
            // It fires once, as the due date's minute starts (iOS's trigger matches its year to minute).
            assertEquals(Instant.parse("2026-10-31T09:41:00Z"), reminder.at)
            // One left: the singular.
            val one =
                listOf(items[0].copy(isChecked = true), items[1].copy(crossedOutAt = t0), items[2])
            store(once to one)
            reminders.refresh()
            assertEquals(
                "1 item still to collect. Check you have everything.",
                alarms.armed
                    .getValue(reminderId(once))
                    .notice.body,
            )
            assertEquals(listOf(reminderId(once)), alarms.armed.keys.toList())
        }

    @Test
    fun noReminderWhenOffNothingRemainsOrTheTimeHasPassed() =
        runTest {
            val (plain, items) = list(open = 2)
            val reminders = reminders()
            // Not switched on.
            store(plain.copy(reminderDate = t0.plusSeconds(86_400)) to items)
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            // A one-time reminder in the past.
            store(plain.copy(reminderEnabled = true, reminderDate = t0.minusSeconds(60)) to items)
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            // No date at all.
            store(plain.copy(reminderEnabled = true, reminderDate = null) to items)
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            // Everything ticked: never nags.
            store(plain.copy(reminderEnabled = true, reminderDate = t0.plusSeconds(86_400)) to items.map { it.copy(isChecked = true) })
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            // Archived.
            val (archived, archivedItems) = list()
            store(archived.copy(reminderEnabled = true, reminderDate = t0.plusSeconds(86_400), isArchived = true) to archivedItems)
            reminders.refresh()
            assertTrue(alarms.armed.isEmpty())
            assertTrue(alarms.calls.isEmpty())
        }

    /** iOS `cancelReminderIfComplete` after a tick: Android's [ListReminders.follow] sees the tick in the store. */
    @Test
    fun tickingTheLastItemCancelsAndUntickingRearms() =
        runTest {
            val (plain, items) = list(open = 2)
            val once = plain.copy(reminderEnabled = true, reminderDate = t0.plusSeconds(86_400))
            store(once to items)
            reminders().follow(backgroundScope)
            settle()
            assertEquals(listOf(reminderId(once)), alarms.armed.keys.toList())
            store(once to listOf(items[0].copy(isChecked = true), items[1]))
            settle()
            assertEquals(
                "1 item still to collect. Check you have everything.",
                alarms.armed
                    .getValue(reminderId(once))
                    .notice.body,
            )
            store(once to items.map { it.copy(isChecked = true) })
            settle()
            assertTrue(alarms.armed.isEmpty())
            store(once to listOf(items[0].copy(isChecked = true), items[1]))
            settle()
            assertEquals(listOf(reminderId(once)), alarms.armed.keys.toList())
            // An empty list has nothing to tick: no reminder.
            val (empty, none) = list(open = 0)
            store(empty.copy(reminderEnabled = true, reminderDate = t0.plusSeconds(86_400)) to none)
            settle()
            assertTrue(reminderId(empty) !in alarms.armed && alarms.armed.isEmpty())
        }

    // Due reminders

    /**
     * iOS `refreshDueReminders` drops its own stale due requests from the shared pending set and leaves the lists' and the leave
     * reminders'; Android's [DueReminders] keeps its own ledger, so it cancels only the due reminders it armed itself.
     */
    @Test
    fun dueRemindersAreArmedForTheNearestOpenItemsAndStaleOnesDropped() =
        runTest {
            val chores = ClearList(name = "Chores", emoji = "🧳", listType = ListType.TODO)
            val soon = ListItem(name = "Bins", emoji = "🗑️", dueDate = t0.plusSeconds(3_600), sortOrder = 0)
            val later = ListItem(name = "Rent", dueDate = t0.plusSeconds(7_200), sortOrder = 1)
            val past = ListItem(name = "Old", dueDate = t0.minusSeconds(60), sortOrder = 2)
            val done = ListItem(name = "Done", dueDate = t0.plusSeconds(1_800), isChecked = true, sortOrder = 3)
            val stale = ListItem(name = "Stale", dueDate = t0.plusSeconds(600), sortOrder = 4)
            val due = MutableStateFlow(listOf(stale to chores))
            val reminders =
                DueReminders(
                    dueItems = { due.map { it } },
                    accountScope = account,
                    myUserId = { null },
                    alarms = alarms,
                    prefs = prefs,
                    clock = { t0.plusMillis(testScheduler.currentTime) },
                    zone = { london },
                )
            reminders.refresh()
            // Others' notices in the same alarm manager: a list's reset and a leave reminder.
            alarms.arm(
                ListNotifications.DueReminder("clearlist.reset.x", ListNotifications.Notice("x", "x", chores.id), t0.plusSeconds(99)),
            )
            alarms.arm(
                ListNotifications.DueReminder("clearlist.leave.y", ListNotifications.Notice("y", "y", chores.id), t0.plusSeconds(99)),
            )
            due.value = listOf(soon, later, past, done).map { it to chores }
            reminders.refresh()
            assertEquals(
                setOf("clearlist.reset.x", "clearlist.leave.y", ListNotifications.dueId(soon.id), ListNotifications.dueId(later.id)),
                alarms.armed.keys,
            )
            assertEquals("clearlist.due.${soon.id.toString().uppercase()}", ListNotifications.dueId(soon.id))
            val reminder = alarms.armed.getValue(ListNotifications.dueId(soon.id))
            assertEquals("⏰ 🗑️ Bins", reminder.notice.title)
            assertEquals("Due now · 🧳 Chores", reminder.notice.body)
            assertEquals(chores.id, reminder.notice.listId)
            // Once, at the start of the due date's minute.
            assertEquals(Instant.parse("2026-10-28T10:41:00Z"), reminder.at)
        }
}
