package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reminders for items' dates (V2 A12, UNI-06): off until chosen, replaced with the date, never set twice. */
class ItemDateRemindersTest {
    private val prefs = InMemoryPreferenceStore()
    private val dated = ItemDateReminders(prefs) { role, day -> "$role $day" }
    private val store = DateReminderStore(prefs)
    private val list = ClearList(id = UUID.randomUUID(), name = "Home")
    private val now = Instant.parse("2027-03-01T10:00:00Z")

    private fun item(day: String) =
        ListItem(
            id = ITEM,
            name = "Voucher",
            factsJson = """{"v":1,"dates":[{"id":"d1","role":"expires","start":"$day","exact":"day","basis":"printed"}]}""",
        )

    private fun plan(
        item: ListItem,
        at: Instant = now,
    ) = dated.plan(listOf(item to list), null, at, ZoneOffset.UTC)

    @Test
    fun `nothing until the list's reminders are on, then one that follows the date`() {
        assertTrue(plan(item("2027-03-10")).isEmpty())
        store.set(ReminderSettings(on = true), list.id)
        val first = plan(item("2027-03-10")).single()
        assertEquals(Instant.parse("2027-03-09T09:00:00Z"), first.at)
        assertEquals("expires 2027-03-10 · Home", first.notice.body)
        val moved = plan(item("2027-03-20")).single()
        assertEquals(Instant.parse("2027-03-19T09:00:00Z"), moved.at)
    }

    @Test
    fun `a delivered reminder is never set again`() {
        store.set(ReminderSettings(on = true), list.id)
        val wanted = plan(item("2027-03-10"))
        dated.scheduled(wanted, now)
        // Set to an earlier hour after it fired: the same reminder would come round again.
        store.set(ReminderSettings(on = true, time = "23:00"), list.id)
        assertTrue(plan(item("2027-03-10"), Instant.parse("2027-03-09T12:00:00Z")).isEmpty())
    }

    private companion object {
        val ITEM: UUID = UUID.randomUUID()
    }
}
