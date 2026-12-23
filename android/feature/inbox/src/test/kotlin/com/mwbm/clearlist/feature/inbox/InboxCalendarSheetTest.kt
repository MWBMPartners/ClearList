package com.mwbm.clearlist.feature.inbox

import android.Manifest
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Adding to the calendar on the sheet (ARCHITECTURE A9): when access is asked, the line and the question, which event was
 * added, and Undo. The system's prompt and the calendar app are answered by a registry of the test's.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxCalendarSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val id = DestinationSamples.ACTION

    private class Registry : ActivityResultRegistry() {
        val launched = ArrayList<Pair<Int, Any?>>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launched += requestCode to input
        }
    }

    private val registry = Registry()
    private val restoration = StateRestorationTester(compose)

    private val waiting = DestinationSamples.booking("applied", DestinationSamples.chosen(true, null, null))

    private fun show(
        host: CalendarHost,
        state: InboxStoreState = DestinationSamples.state(waiting),
    ) {
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ClearlistTheme {
                    InboxSheetContent(
                        host.now(state),
                        host,
                        InboxOpeners(),
                        onDone = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(
        tag: String,
        /** A dialog's button has nothing to scroll. */
        scroll: Boolean = true,
    ) {
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.performClick()
        compose.waitForIdle()
    }

    private fun add() = tap(inboxAddCalendarTag(id))

    /** Comes back from whatever was opened last. */
    private fun answer() {
        compose.runOnIdle { registry.dispatchResult(registry.launched.last().first, Activity.RESULT_OK, Intent()) }
        compose.waitForIdle()
    }

    private val prompts get() = registry.launched.map { it.second }.filterIsInstance<Array<*>>()
    private val editors get() = registry.launched.map { it.second }.filterIsInstance<Intent>()

    private fun status(words: String) = compose.onNodeWithTag(inboxCalendarStatusTag(id)).assertTextEquals(words)

    private fun gone(tag: String) = compose.onNodeWithTag(tag).assertDoesNotExist()

    private fun noAccess() = FakePhoneCalendar(read = false, write = false)

    @Test
    fun `nothing is asked or read until the tap, which asks for both`() {
        val host = CalendarHost(noAccess())
        show(host)
        assertTrue(registry.launched.isEmpty())
        assertEquals(0, host.calendar.reads)
        add()
        assertEquals(
            listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
            prompts.single().toList(),
        )
        assertTrue(editors.isEmpty())
    }

    @Test
    fun `access given to add an event doesn't start Calendar Scanning`() {
        val host = CalendarHost(noAccess())
        show(host)
        add()
        assertEquals(false, host.scanning)
        host.calendar.read = true
        host.calendar.write = true
        answer()
        assertEquals(false, host.scanning)
        assertEquals(Intent.ACTION_INSERT, editors.single().action)
    }

    @Test
    fun `refused, it is as before and not asked again`() {
        val host = CalendarHost(noAccess())
        show(host)
        add()
        answer()
        assertEquals(true, host.scanning)
        assertEquals(listOf(true), host.finished)
        answer()
        status("Not in your calendar yet.")
        gone(inboxCalendarNoteTag(id))
        gone(inboxCalendarClashTag(id))
        add()
        assertEquals(1, prompts.size)
        assertEquals(2, editors.size)
    }

    @Test
    fun `someone already reading for Calendar Scanning is asked to write, and keeps scanning`() {
        val host = CalendarHost(FakePhoneCalendar(read = true, write = false))
        show(host)
        add()
        assertEquals(1, prompts.size)
        host.calendar.write = true
        answer()
        assertEquals(true, host.scanning)
        assertEquals(1, editors.size)
    }

    private fun addOne(host: CalendarHost) {
        show(host)
        add()
        host.calendar.events += CalendarHost.event(5)
        answer()
    }

    /** The capture's own Undo, on a card that added one event. */
    private fun undo() = tap(inboxUndoTag(id))

    private fun said(words: String) = compose.onNodeWithTag(inboxCalendarNoteTag(id)).assertTextEquals(words)

    @Test
    fun `one new event is the one added, and the capture's Undo removes it`() {
        val host = CalendarHost()
        addOne(host)
        status("Added to your calendar.")
        gone(inboxAddCalendarTag(id))
        gone(inboxCalendarStaysTag(id))
        undo()
        assertEquals(listOf(5L), host.calendar.removed)
        said("Removed from your calendar.")
        assertTrue(host.additions.added("alice", id).isEmpty())
    }

    @Test
    fun `nothing new is only the calendar opened`() {
        val host = CalendarHost()
        show(host)
        add()
        answer()
        status("Not in your calendar yet.")
        assertTrue(host.additions.added("alice", id).isEmpty())
    }

    @Test
    fun `several new events keep nothing`() {
        val host = CalendarHost()
        show(host)
        add()
        host.calendar.events += CalendarHost.event(5)
        host.calendar.events += CalendarHost.event(6)
        answer()
        gone(inboxCalendarNoteTag(id))
        assertTrue(host.additions.added("alice", id).isEmpty())
    }

    @Test
    fun `which event it was survives the screen being recreated while the editor is open`() {
        val host = CalendarHost()
        show(host)
        add()
        restoration.emulateSavedInstanceStateRestore()
        host.calendar.events += CalendarHost.event(5)
        answer()
        status("Added to your calendar.")
        assertEquals(
            5L,
            host.additions
                .added("alice", id)
                .single()
                .eventId,
        )
    }

    @Test
    fun `the answer to the prompt survives it too`() {
        val host = CalendarHost(noAccess())
        show(host)
        add()
        restoration.emulateSavedInstanceStateRestore()
        answer()
        assertEquals(true, host.scanning)
        assertEquals(1, editors.size)
    }

    @Test
    fun `two entries open one after the other`() {
        val drafts = listOf(CalendarHost.draft(), CalendarHost.draft("Support act"))
        val host = CalendarHost(drafts = drafts)
        show(host)
        add()
        host.calendar.events += CalendarHost.event(5)
        answer()
        assertEquals(2, editors.size)
        answer()
        assertEquals(listOf(0), host.additions.added("alice", id).map { it.index })
        assertEquals(listOf(true), host.finished)
    }

    @Test
    fun `a changed event is asked about, and Keep leaves it`() {
        val host = CalendarHost()
        addOne(host)
        host.calendar.events[0] = CalendarHost.event(5, minutes = 60)
        undo()
        tap(INBOX_CALENDAR_KEEP_TAG, scroll = false)
        assertTrue(host.calendar.removed.isEmpty())
        said("Left in your calendar.")
    }

    @Test
    fun `a changed event goes when the person says so`() {
        val host = CalendarHost()
        addOne(host)
        host.calendar.events[0] = CalendarHost.event(5, minutes = 60)
        undo()
        tap(INBOX_CALENDAR_REMOVE_TAG, scroll = false)
        assertEquals(listOf(5L), host.calendar.removed)
        said("Removed from your calendar.")
    }

    private fun undoneWith(
        change: (FakePhoneCalendar) -> Unit,
        words: String,
    ) {
        val host = CalendarHost()
        addOne(host)
        change(host.calendar)
        undo()
        said(words)
        assertTrue(host.calendar.removed.isEmpty())
    }

    @Test
    fun `an event with guests is left and says so`() =
        undoneWith({ it.events[0] = it.events[0].copy(hasGuests = true) }, "Other people are invited, so delete it in Calendar.")

    @Test
    fun `a repeating event is left and says so`() =
        undoneWith({ it.events[0] = it.events[0].copy(repeats = true) }, "This entry repeats, so delete it in Calendar.")

    @Test
    fun `an event gone already says so`() = undoneWith({ it.events.clear() }, "It was already gone from your calendar.")

    @Test
    fun `access taken away since says so`() =
        undoneWith({ it.revoked = true }, "ClearList can’t see your calendar now. Delete the entry in Calendar.")

    @Test
    fun `a line that was on screen at the tap asks nothing`() {
        val host = CalendarHost()
        host.calendar.events += CalendarHost.event(1, "Swimming", minutes = 15)
        show(host, DestinationSamples.state(DestinationSamples.booking()))
        compose.onNodeWithTag(inboxCalendarClashTag(id)).assertTextContains("At the same time: Swimming, ", substring = true)
        tap(inboxSaveToTag(id))
        gone(INBOX_CALENDAR_ADD_ANYWAY_TAG)
        assertEquals(1, editors.size)
    }

    @Test
    fun `already in the calendar is said on the suggestion`() {
        val host = CalendarHost()
        host.calendar.events += CalendarHost.event(1)
        show(host, DestinationSamples.state(DestinationSamples.booking()))
        compose.onNodeWithTag(inboxCalendarClashTag(id)).assertTextContains("Already in your calendar")
    }

    @Test
    fun `unseen, it is one question, and Don't Add opens nothing`() {
        val host = CalendarHost(noAccess())
        host.calendar.events += CalendarHost.event(1)
        show(host)
        gone(inboxCalendarClashTag(id))
        add()
        host.calendar.read = true
        host.calendar.write = true
        answer()
        assertTrue(editors.isEmpty())
        tap(INBOX_CALENDAR_DONT_ADD_TAG, scroll = false)
        assertTrue(editors.isEmpty())
        assertTrue(host.finished.isEmpty())
        gone(INBOX_CALENDAR_DONT_ADD_TAG)
    }

    @Test
    fun `Add Anyway opens the editor`() {
        val host = CalendarHost(noAccess())
        host.calendar.events += CalendarHost.event(1)
        show(host)
        add()
        host.calendar.read = true
        answer()
        tap(INBOX_CALENDAR_ADD_ANYWAY_TAG, scroll = false)
        assertEquals(1, editors.size)
        assertEquals(listOf(true), host.finished)
    }
}
