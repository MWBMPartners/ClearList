package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.CalendarDraftInput
import com.mwbm.clearlist.core.featureslogic.ShapeCalendar
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adding to the phone's calendar (ARCHITECTURE A9): what is there, which event was added, and each rule of Undo. */
class InboxCalendarAdditionsTest {
    private val prefs = InMemoryPreferenceStore()
    private val calendar = FakePhoneCalendar()
    private var waits = 0
    private var onWait: () -> Unit = {}
    private val additions =
        InboxCalendarAdditions(calendar, prefs) {
            waits++
            onWait()
        }
    private val draft =
        CalendarDraft.make(
            CalendarDraftInput(
                ShapeCalendar("Eye test", "2027-01-10", "14:00", "UTC", null, null, null, allDay = false, place = null, endKnown = false),
                deviceZone = "UTC",
            ),
        )!!
    private val start = draft.androidBegin

    private fun event(
        id: Long,
        title: String = "Eye test",
        at: Long = start,
    ) = PhoneEvent(id, title, at, at + 3600, allDay = false)

    private suspend fun addedEvent(event: PhoneEvent = event(5)): InboxAddedEvent {
        calendar.events += event
        return additions.identify("alice", "ACTION", 0, draft, latestBefore = event.id - 1)!!
    }

    @Test
    fun `what is there at that time is found, and nothing without access`() =
        runTest {
            assertNull(additions.check(listOf(draft)))
            calendar.events += event(1, "Swimming", start + 1800)
            assertEquals(listOf("1"), additions.check(listOf(draft))?.clashes?.map { it.id })
            calendar.events += event(2)
            assertEquals("2", additions.check(listOf(draft))?.already?.id)
            calendar.revoked = true
            assertNull(additions.check(listOf(draft)))
        }

    @Test
    fun `one new event with the name or the start is the one added`() =
        runTest {
            calendar.events += event(1)
            // Renamed in the editor, same start.
            calendar.events += event(2, "Optician")
            val added = assertNotNull(additions.identify("alice", "ACTION", 0, draft, latestBefore = 1))
            assertEquals(2, added.eventId)
            assertEquals("Optician", added.title)
            assertEquals(listOf(added), additions.added("alice", "action"))
            assertTrue(additions.added("bob", "action").isEmpty())
            assertEquals(0, waits)
        }

    @Test
    fun `an event with only the name or only the start is asked about before it is removed`() =
        runTest {
            // Edited while it was added, or somebody else's that arrived while the calendar app was open.
            for (other in listOf(event(2, "Optician"), event(3, at = start + 7200))) {
                calendar.events.clear()
                val added = addedEvent(other)
                assertEquals(false, added.sure)
                assertEquals(listOf(added to InboxCalendarUndo.Changed(other.title)), additions.takeBack("alice", "action"))
                assertTrue(calendar.removed.isEmpty())
                assertEquals(listOf(added), additions.added("alice", "action"))
            }
        }

    @Test
    fun `none or several new events keep nothing`() =
        runTest {
            calendar.events += event(1)
            assertNull(additions.identify("alice", "action", 0, draft, latestBefore = 1))
            assertEquals(1, waits)
            calendar.events += event(2)
            calendar.events += event(3)
            assertNull(additions.identify("alice", "action", 0, draft, latestBefore = 1))
            // Something else added meanwhile is neither.
            calendar.events.clear()
            calendar.events += event(4, "Lunch", start + 7200)
            assertNull(additions.identify("alice", "action", 0, draft, latestBefore = 1))
            assertTrue(additions.added("alice", "action").isEmpty())
        }

    @Test
    fun `a calendar app still saving is looked at once more`() =
        runTest {
            onWait = { calendar.events += event(9) }
            assertEquals(9, additions.identify("alice", "action", 0, draft, latestBefore = 0)?.eventId)
        }

    @Test
    fun `undo removes that one event and nothing else`() =
        runTest {
            calendar.events += event(1)
            val added = addedEvent()
            assertEquals(listOf(added to InboxCalendarUndo.Removed), additions.takeBack("alice", "action"))
            assertEquals(listOf(5L), calendar.removed)
            assertEquals(listOf(1L), calendar.events.map { it.id })
            assertTrue(additions.added("alice", "action").isEmpty())
            assertTrue(additions.takeBack("alice", "action").isEmpty())
        }

    @Test
    fun `an event changed since is kept to be asked about`() =
        runTest {
            val added = addedEvent()
            calendar.events[0] = calendar.events[0].copy(start = start + 3600, end = start + 7200)
            assertEquals(listOf(added to InboxCalendarUndo.Changed("Eye test")), additions.takeBack("alice", "action"))
            assertTrue(calendar.removed.isEmpty())
            assertEquals(listOf(added), additions.added("alice", "action"))
            assertEquals(InboxCalendarUndo.Removed, additions.remove(added, evenIfChanged = true))
        }

    @Test
    fun `a repeating event or one with guests is left, even when confirmed`() =
        runTest {
            val added = addedEvent()
            calendar.events[0] = event(5).copy(repeats = true)
            assertEquals(InboxCalendarUndo.Repeats, additions.remove(added, evenIfChanged = true))
            calendar.events[0] = event(5).copy(hasGuests = true)
            assertEquals(InboxCalendarUndo.HasGuests, additions.remove(added, evenIfChanged = true))
            assertTrue(calendar.removed.isEmpty())
        }

    @Test
    fun `an event gone already says so`() =
        runTest {
            val added = addedEvent()
            calendar.events.clear()
            assertEquals(InboxCalendarUndo.Gone, additions.remove(added))
        }

    @Test
    fun `access taken away since removes nothing`() =
        runTest {
            val added = addedEvent()
            calendar.write = false
            assertEquals(InboxCalendarUndo.NoAccess, additions.remove(added))
            calendar.write = true
            calendar.revoked = true
            assertEquals(InboxCalendarUndo.NoAccess, additions.remove(added))
            assertTrue(calendar.removed.isEmpty())
        }

    @Test
    fun `what is kept goes with the account's other device data`() =
        runTest {
            addedEvent()
            additions.setPending("alice", InboxCalendarPending("action", listOf(draft)))
            additions.setPending("bob", InboxCalendarPending("other", listOf(draft)))
            assertEquals(draft, additions.pending("alice")?.drafts?.single())
            removeAccountNotes("alice", prefs)
            assertTrue(additions.added("alice", "action").isEmpty())
            assertNull(additions.pending("alice"))
            assertTrue(prefs.keys("clearlist.inbox.calendar").all { it.endsWith(".bob") })
            assertNotNull(additions.pending("bob"))
        }
}
