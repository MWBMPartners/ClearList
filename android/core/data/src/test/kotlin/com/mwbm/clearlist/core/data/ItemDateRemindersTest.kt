package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ReminderOverride
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.featureslogic.SnoozeChoice
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
    fun `planning reads each stored log once, however many items have dates`() {
        store.set(ReminderSettings(on = true), list.id)
        val read = mutableListOf<String>()
        val counting =
            object : PreferenceStore by prefs {
                override fun getString(key: String) = prefs.getString(key).also { read += key }
            }
        val items = listOf(item("2027-03-10"), item("2027-03-12").copy(id = UUID.randomUUID()))

        val wanted = ItemDateReminders(counting) { _, _ -> "" }.plan(items.map { it to list }, null, now, ZoneOffset.UTC)

        assertEquals(2, wanted.size)
        assertEquals(1, read.count { it == "clearlist.dateReminders.since" })
        assertEquals(1, read.count { it == "clearlist.dateReminders.ledger" })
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

    @Test
    fun `rows left after their item has gone remind once between them, under its id`() {
        store.set(ReminderSettings(on = true), list.id)
        val gone = UUID.randomUUID()
        val older = item("2027-03-10").copy(id = UUID.randomUUID(), sameItemId = gone, createdAt = now.minusSeconds(100))
        val newer = item("2027-03-10").copy(id = UUID.randomUUID(), sameItemId = gone, createdAt = now)
        val out = dated.plan(listOf(newer to list, older to list), null, now, ZoneOffset.UTC)
        assertTrue(out.single().id.contains(gone.toString()))
    }

    @Test
    fun `a hand-over takes the choice, what was delivered and what was asked`() {
        store.set(ReminderOverride(on = true), ITEM)
        val wanted = plan(item("2027-03-10"))
        dated.scheduled(wanted, now)
        val heir = UUID.randomUUID()
        store.move(ITEM, heir)
        assertNull(store.override(ITEM))
        assertEquals(true, store.override(heir)?.on)
        val row = item("2027-03-10").copy(id = heir)
        // Delivered under the old id, so never again under the new one.
        assertTrue(plan(row, Instant.parse("2027-03-09T12:00:00Z")).isEmpty())
    }

    @Test
    fun `a snoozed reminder survives, comes once and ends with the item`() {
        store.set(ReminderSettings(on = true), list.id)
        val item = item("2027-03-10")
        val first = assertNotNull(plan(item).single().act).reminder
        dated.scheduled(plan(item), now)
        val came = Instant.ofEpochSecond(first.at + 60)
        dated.answer(ITEM, first, SnoozeChoice.HOUR, listOf(item to list), null, came, ZoneOffset.UTC)
        val snoozed = ItemDateReminders(prefs) { _, _ -> "" }.plan(listOf(item to list), null, came, ZoneOffset.UTC).single()
        assertEquals(came.plusSeconds(3600), snoozed.at)
        dated.scheduled(listOf(snoozed), came)
        assertTrue(plan(item, snoozed.at.plusSeconds(60)).isEmpty())
        assertTrue(plan(item.copy(isChecked = true), came).isEmpty())
    }

    @Test
    fun `dismissing stops a reminder and its follow-ups and leaves the item`() {
        store.set(ReminderSettings(on = true, daysBefore = listOf(8), followUps = 2), list.id)
        val item = item("2027-03-20")
        val all = plan(item)
        assertEquals(3, all.size)
        dated.answer(ITEM, assertNotNull(all.first().act).reminder, null, listOf(item to list), null, now, ZoneOffset.UTC)
        assertTrue(plan(item).isEmpty())
    }

    private companion object {
        val ITEM: UUID = UUID.randomUUID()
    }
}
