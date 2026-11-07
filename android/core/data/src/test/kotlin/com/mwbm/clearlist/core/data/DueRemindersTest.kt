package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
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
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * This device's due reminders (iOS `NotificationService.refreshDueReminders`), on the test scheduler's clock over a
 * fake AlarmManager: the nearest 60 armed at the start of their minute, stale ones cancelled, re-armed in full by a
 * refresh, followed between refreshes (ticked, deleted, given away, archived, another account), and remembered across
 * a restart so what's no longer wanted is cancelled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DueRemindersTest {
    /** The alarms armed now, by id, and every call in order. */
    private class FakeAlarms : DueReminderAlarms {
        val armed = linkedMapOf<String, ListNotifications.DueReminder>()
        val calls = mutableListOf<String>()

        override fun arm(reminder: ListNotifications.DueReminder) {
            armed[reminder.id] = reminder
            calls += "arm ${reminder.notice.title}"
        }

        override fun cancel(id: String) {
            armed.remove(id)
            calls += "cancel $id"
        }
    }

    private val london = ZoneId.of("Europe/London")
    private val t0 = Instant.parse("2026-10-28T09:41:00Z")
    private val me = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val prefs = InMemoryPreferenceStore()
    private val alarms = FakeAlarms()
    private val account = MutableStateFlow("guest")

    /** The store's open due items by scope. */
    private val stored = MutableStateFlow<Map<String, List<Pair<ListItem, ClearList>>>>(emptyMap())

    private val party = ClearList(name = "Party", emoji = "🎉")
    private val shared =
        ClearList(name = "Chores", emoji = "🧹", isSharedRemotely = true, sharedAccountScope = me, shareRole = ShareRole.EDITOR)
    private val cake = ListItem(name = "Cake", emoji = "🎂", dueDate = Instant.parse("2026-10-28T18:00:30Z"))
    private val dip = ListItem(name = "Dip", emoji = "🥣", dueDate = Instant.parse("2026-10-29T12:00:00Z"))

    private fun TestScope.reminders(user: String? = null) =
        DueReminders(
            dueItems = { scope -> stored.map { it[scope].orEmpty() } },
            accountScope = account,
            myUserId = { user },
            alarms = alarms,
            prefs = prefs,
            clock = { t0.plusMillis(testScheduler.currentTime) },
            zone = { london },
        )

    private fun store(
        scope: String,
        vararg items: Pair<ListItem, ClearList>,
    ) {
        stored.value = stored.value + (scope to items.toList())
    }

    @Test
    fun `a refresh arms each due item at the start of its minute, nearest first, with iOS's words`() =
        runTest {
            store("guest", dip to party, cake to party)
            reminders().refresh()

            assertEquals(listOf("⏰ 🎂 Cake", "⏰ 🥣 Dip"), alarms.armed.values.map { it.notice.title })
            val armed = alarms.armed.getValue(ListNotifications.dueId(cake.id))
            assertEquals(Instant.parse("2026-10-28T18:00:00Z"), armed.at)
            assertEquals("Due now · 🎉 Party", armed.notice.body)
            assertEquals(party.id, armed.notice.listId)
        }

    @Test
    fun `only the nearest 60 are armed`() =
        runTest {
            val many = (1..70).map { n -> ListItem(name = "Item $n", dueDate = t0.plusSeconds(n * 3_600L)) to party }
            store("guest", *many.reversed().toTypedArray())
            reminders().refresh()

            assertEquals(DueReminders.ROOM, alarms.armed.size)
            assertEquals(
                (1..60).map { "⏰  Item $it" },
                alarms.armed.values
                    .sortedBy { it.at }
                    .map { it.notice.title },
            )
        }

    @Test
    fun `a refresh re-arms every reminder and cancels the ones no longer due here`() =
        runTest {
            store("guest", cake to party, dip to party)
            val reminders = reminders()
            reminders.refresh()
            alarms.calls.clear()

            // Cake ticked: its reminder goes; Dip is armed again (a reboot or a force-stop may have lost it).
            store("guest", dip to party)
            reminders.refresh()
            assertEquals(listOf("cancel ${ListNotifications.dueId(cake.id)}", "arm ⏰ 🥣 Dip"), alarms.calls)
            assertEquals(listOf(dip.id), reminders.armed.map { UUID.fromString(it.id.removePrefix(ListNotifications.DUE_PREFIX)) })
        }

    @Test
    fun `what was armed is remembered, so a later run cancels what's no longer wanted`() =
        runTest {
            store("guest", cake to party, dip to party)
            reminders().refresh()
            store("guest", dip to party)
            alarms.calls.clear()

            // The app starts again: a new instance over the same saved record.
            reminders().refresh()
            assertEquals(listOf("cancel ${ListNotifications.dueId(cake.id)}", "arm ⏰ 🥣 Dip"), alarms.calls)
            store("guest")
            reminders().refresh()
            assertEquals(emptyMap(), alarms.armed)
            assertEquals(null, prefs.getString(DueReminders.KEY))
        }

    @Test
    fun `a time-zone change moves a reminder to its minute there, and a passed one isn't armed`() =
        runTest {
            store("guest", cake to party)
            var zone = london
            val reminders =
                DueReminders({ scope -> stored.map { it[scope].orEmpty() } }, account, { null }, alarms, prefs, { t0 }, { zone })
            reminders.refresh()
            // Nepal is 5 h 45 min ahead: 18:00:30 UTC is 23:45:30 there, which still starts at 18:00:00 UTC.
            zone = ZoneId.of("Asia/Kathmandu")
            reminders.refresh()
            assertEquals(
                Instant.parse("2026-10-28T18:00:00Z"),
                alarms.armed.values
                    .single()
                    .at,
            )

            val later =
                DueReminders(
                    { scope -> stored.map { it[scope].orEmpty() } },
                    account,
                    { null },
                    alarms,
                    prefs,
                    { Instant.parse("2026-10-28T18:00:10Z") },
                    { london },
                )
            later.refresh()
            assertEquals(emptyMap(), alarms.armed)
        }

    @Test
    fun `following the store cancels a ticked, deleted or given-away item's reminder and arms a new one`() =
        runTest {
            val mine = cake.assigned(AssignablePerson("You", me, "#000000", isMe = true))
            val nobodys = dip
            store(me, mine to shared, nobodys to shared)
            account.value = me
            val reminders = reminders(user = me)
            val following = reminders.follow(backgroundScope)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("⏰ 🎂 Cake", "⏰ 🥣 Dip"), alarms.armed.values.map { it.notice.title })
            alarms.calls.clear()

            // Cake given to Sam: on a shared list only the user's own and nobody's items remind here.
            store(
                me,
                mine.assigned(AssignablePerson("Sam", "5a3e0c4b-1111-4222-8333-444455556666", "#000000")) to shared,
                nobodys to shared,
            )
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("cancel ${ListNotifications.dueId(cake.id)}"), alarms.calls)
            alarms.calls.clear()

            // A new due item is armed; the one already armed isn't touched.
            val napkins = ListItem(name = "Napkins", emoji = "🧻", dueDate = Instant.parse("2026-10-30T09:00:00Z"))
            store(me, nobodys to shared, napkins to shared)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("arm ⏰ 🧻 Napkins"), alarms.calls)
            alarms.calls.clear()

            // Dip ticked (it leaves the store's open items) and Napkins deleted.
            store(me)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(
                setOf("cancel ${ListNotifications.dueId(dip.id)}", "cancel ${ListNotifications.dueId(napkins.id)}"),
                alarms.calls.toSet(),
            )
            assertEquals(emptyMap(), alarms.armed)
            following.cancel()
        }

    @Test
    fun `following waits for the store to settle, and an unchanged plan arms nothing`() =
        runTest {
            store("guest", cake to party)
            reminders().follow(backgroundScope)
            runCurrent()
            assertEquals(emptyMap(), alarms.armed)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(1, alarms.armed.size)
            alarms.calls.clear()

            // Another field changes (the store emits again): the reminder is the same, so nothing is sent.
            store("guest", cake.copy(notes = "Chocolate") to party)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(emptyList(), alarms.calls)
            // Renamed: the notice's words change, so it's armed again.
            store("guest", cake.copy(name = "Birthday cake") to party)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("arm ⏰ 🎂 Birthday cake"), alarms.calls)
        }

    @Test
    fun `another account's lists replace the last one's reminders`() =
        runTest {
            store("guest", cake to party)
            store(me, dip to shared)
            reminders(user = me).follow(backgroundScope)
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("⏰ 🎂 Cake"), alarms.armed.values.map { it.notice.title })

            account.value = me
            advanceTimeBy(DueReminders.SETTLE)
            runCurrent()
            assertEquals(listOf("⏰ 🥣 Dip"), alarms.armed.values.map { it.notice.title })
            assertTrue(alarms.calls.contains("cancel ${ListNotifications.dueId(cake.id)}"))
        }
}
