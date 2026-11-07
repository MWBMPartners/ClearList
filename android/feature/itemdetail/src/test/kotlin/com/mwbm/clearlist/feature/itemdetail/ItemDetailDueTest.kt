package com.mwbm.clearlist.feature.itemdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import java.util.UUID

/**
 * Item Details' Due row on its view model (iOS `dueRow`, ViewsItemDetailSheet.swift:298-327, and `onDisappear`), over
 * Room and the real engine, in London: switched on it's 6 pm today (or tomorrow), the date and time pickers each keep
 * the other, off clears it; on a shared list each change goes as a `due_at` field patch in whole UTC seconds, `null`
 * once cleared (SYNC_SPEC §5, CollaborationExtrasTests `dueDatesSyncAsAWholeSecondAndOnlyOnceSet`); a view-only copy
 * takes none. Closing the sheet re-arms the device's due reminders once its changes are stored.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ItemDetailDueTest : ItemDetailTestBase() {
    private val zone = TimeZone.getDefault()

    @Before
    fun inLondon() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
    }

    @After
    fun backHome() {
        TimeZone.setDefault(zone)
    }

    private suspend fun Sheet.stored(id: UUID = milk.id): ListItem? = store.items(checkNotNull(state.list).key).firstOrNull { it.id == id }

    /** Lets the engine's 400 ms pause pass and its requests finish. */
    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    @Test
    fun `switched on, an item is due at 6 pm today, sent as a whole-second due_at`() =
        runTest {
            val sheet = sheet(shared)

            sheet.vm.setDue(true)
            runCurrent()
            // The sheet opened at 10:00 in London.
            val sixPm = Instant.parse("2026-10-28T18:00:00Z")
            assertEquals(sixPm, sheet.stored()?.dueDate)
            assertEquals(sixPm, sheet.item.dueDate)

            afterThePause()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("due_at"), fields.keys)
            assertEquals(JsonPrimitive("2026-10-28T18:00:00Z"), fields["due_at"])
        }

    @Test
    fun `picking a day keeps the time and picking a time keeps the day, each sent`() =
        runTest {
            val sheet = sheet(shared, milk.copy(dueDate = Instant.parse("2026-10-28T18:00:00Z")))

            sheet.vm.setDueDate(LocalDate.of(2026, 10, 30))
            runCurrent()
            assertEquals(Instant.parse("2026-10-30T18:00:00Z"), sheet.stored()?.dueDate)
            afterThePause()
            assertEquals(JsonPrimitive("2026-10-30T18:00:00Z"), backend.patches.last().second["due_at"])

            sheet.vm.setDueTime(9, 5)
            runCurrent()
            assertEquals(Instant.parse("2026-10-30T09:05:00Z"), sheet.stored()?.dueDate)
            afterThePause()
            assertEquals(
                setOf("due_at"),
                backend.patches
                    .last()
                    .second.keys,
            )
            assertEquals(JsonPrimitive("2026-10-30T09:05:00Z"), backend.patches.last().second["due_at"])
            assertEquals(2, backend.patches.size)
        }

    @Test
    fun `switched off, the date goes and an explicit null is sent, and switched on again it starts afresh`() =
        runTest {
            val sheet = sheet(shared, milk.copy(dueDate = Instant.parse("2026-11-02T09:30:00Z")))

            // Already on: nothing changes.
            sheet.vm.setDue(true)
            afterThePause()
            assertTrue(backend.patches.isEmpty())

            sheet.vm.setDue(false)
            runCurrent()
            assertNull(sheet.stored()?.dueDate)
            afterThePause()
            assertEquals(JsonNull, backend.patches.single().second["due_at"])

            sheet.vm.setDue(true)
            runCurrent()
            assertEquals(Instant.parse("2026-10-28T18:00:00Z"), sheet.stored()?.dueDate)
        }

    @Test
    fun `without a due date the pickers change nothing, and a view-only copy takes no change`() =
        runTest {
            val sheet = sheet(shared)
            sheet.vm.setDueDate(LocalDate.of(2026, 10, 30))
            sheet.vm.setDueTime(9, 0)
            runCurrent()
            assertNull(sheet.stored()?.dueDate)

            val viewOnly = sheet(viewer, milk.copy(dueDate = Instant.parse("2026-10-28T18:00:00Z")))
            viewOnly.vm.setDue(false)
            viewOnly.vm.setDueTime(9, 0)
            afterThePause()
            assertEquals(Instant.parse("2026-10-28T18:00:00Z"), viewOnly.stored()?.dueDate)
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `closing the sheet re-arms the device's due reminders once its change is stored`() =
        runTest {
            val sheet = sheet(groceries, milk, others = listOf(flour.copy(dueDate = Instant.parse("2026-10-29T12:00:00Z"))))

            sheet.vm.setDue(true)
            runCurrent()
            assertTrue(armed.isEmpty())
            sheet.vm.dismissed()
            runCurrent()

            assertEquals(listOf(ListNotifications.dueId(milk.id), ListNotifications.dueId(flour.id)), armed.keys.toList())
            val reminder = armed.getValue(ListNotifications.dueId(milk.id))
            assertEquals(Instant.parse("2026-10-28T18:00:00Z"), reminder.at)
            assertEquals("⏰  Milk", reminder.notice.title)
            assertEquals("Due now · ${groceries.emoji} Groceries", reminder.notice.body)
            assertEquals(groceries.id, reminder.notice.listId)

            // Opened again and switched off: closing cancels it.
            val again = sheet.open(milk.id)
            runCurrent()
            again.vm.setDue(false)
            again.vm.dismissed()
            runCurrent()
            assertEquals(listOf(ListNotifications.dueId(flour.id)), armed.keys.toList())
        }

    @Test
    fun `closing a view-only copy's sheet re-arms them too, and on a shared list someone else's item isn't armed`() =
        runTest {
            val due = Instant.parse("2026-10-29T12:00:00Z")
            val sheet =
                sheet(
                    viewer,
                    milk.copy(dueDate = due),
                    others =
                        listOf(
                            flour.copy(dueDate = due, assignedTo = "Jo", assignedToUserId = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"),
                        ),
                )
            sheet.vm.dismissed()
            runCurrent()
            assertEquals(listOf(ListNotifications.dueId(milk.id)), armed.keys.toList())
            assertEquals(listOf("⏰  Milk"), arming)
        }
}
