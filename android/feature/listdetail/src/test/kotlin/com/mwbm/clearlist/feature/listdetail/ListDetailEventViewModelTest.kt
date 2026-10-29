package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * A list's event (inventory §2.13, §5.16; iOS `ListEventCard`, `ListEventSheet` and ListDetailView's `eventReplies`)
 * through the screen's view model over Room, the real engine, its scripted server and a fake realtime socket: who's
 * coming read as a shared list with an event opens (and again when an event arrives from another member), the card's
 * count, Done and Remove Event Details as one field patch, replies shown at once and sent, a refused one going back
 * with the sheet saying so, and a view-only copy that can reply but not change the event.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailEventViewModelTest : ViewModelTestBase() {
    private val owner = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
    private val topic = CoopChannel.topic(shared.id)
    private val party = Instant.parse("2026-11-01T19:00:00Z")

    private fun me(role: String) = ListShareMember("row-me", shared.id.toString(), account, role, "Sam")

    private val jo = ListShareMember("row-jo", shared.id.toString(), owner, "owner", "Jo")

    private fun serverList(
        eventAt: String? = null,
        place: String? = null,
    ) = RemoteList(
        id = shared.id.toString(),
        userId = owner,
        name = shared.name,
        emoji = shared.emoji,
        listType = shared.listType.raw,
        accentColorHex = shared.accentColorHex,
        updatedAt = "2026-10-28T09:30:00+00:00",
        lastModifiedBy = owner,
        eventAt = eventAt,
        eventPlace = place,
    )

    /** The shared list's screen as [role], shown, its channel joined and its members read. */
    private suspend fun TestScope.open(
        role: ShareRole = ShareRole.EDITOR,
        list: ClearList = shared.copy(eventDate = party, eventPlace = "Southbank Centre"),
    ): Screen {
        val copy = list.copy(shareRole = role, shareOwnerId = owner)
        backend.members = listOf(me(role.raw), jo)
        backend.remoteLists[shared.id] =
            serverList(copy.eventDate?.let { "2026-11-01T19:00:00+00:00" }, copy.eventPlace)
        val screen = screen(copy) { it.insertList(copy, listOf(milk)) }
        screen.vm.shown()
        runCurrent()
        joinAccepted(topic)
        return screen
    }

    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    @Test
    fun `a shared list with an event reads who's coming as it opens, and the card counts them`() =
        runTest {
            backend.rsvps[shared.id] = mapOf(account to "going", owner to "maybe")
            val screen = open()
            assertTrue("rsvps" in backend.requests())
            assertEquals(mapOf(account to "going", owner to "maybe"), screen.vm.state.value.eventReplies)
            assertEquals("1 going · 1 maybe", screen.content.rsvpSummary(screen.vm.state.value.eventReplies))
        }

    @Test
    fun `a personal list's event reads no replies, and a shared one without an event waits for one to arrive`() =
        runTest {
            backend.rsvps[shared.id] = mapOf(owner to "going")
            val personal = screen(groceries.copy(eventDate = party)) { it.insertList(groceries.copy(eventDate = party), emptyList()) }
            personal.vm.shown()
            runCurrent()
            assertFalse("rsvps" in backend.requests())
            assertNull(personal.content.rsvpSummary(mapOf(owner to "going")))
            personal.vm.hidden()
            runCurrent()

            val screen = open(list = shared)
            assertFalse("rsvps" in backend.requests())
            assertTrue(
                screen.vm.state.value.eventReplies
                    .isEmpty(),
            )
            // Jo gives the list a date: it arrives over the channel, the card shows, and who's coming is read.
            receive(
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"UPDATE","table":"grocery_lists","record":${
                    Json.encodeToString(RemoteList.serializer(), serverList("2026-11-01T19:00:00+00:00", "Southbank Centre"))
                }}}}""",
            )
            assertEquals(party, screen.content.list.eventDate)
            assertEquals("Southbank Centre", screen.content.list.eventPlace)
            assertTrue(screen.content.showsEventCard)
            assertTrue("rsvps" in backend.requests())
            assertEquals("1 going", screen.content.rsvpSummary(screen.vm.state.value.eventReplies))
        }

    @Test
    fun `Done saves the event as one field patch, and Remove Event Details clears it with nulls`() =
        runTest {
            val screen = open(list = shared)
            backend.calls.clear()
            val form = EventForm.of(screen.content.list, now)
            // Nothing changed: nothing is written or sent.
            screen.vm.saveEvent(form)
            afterThePause()
            assertTrue(backend.metadataPatches.isEmpty())

            screen.vm.saveEvent(form.copy(hasDate = true, date = party, place = "  Southbank Centre "))
            afterThePause()
            assertEquals(party, screen.content.list.eventDate)
            assertEquals("Southbank Centre", screen.content.list.eventPlace)
            assertEquals(
                mapOf("event_at" to JsonPrimitive("2026-11-01T19:00:00Z"), "event_place" to JsonPrimitive("Southbank Centre")),
                backend.metadataPatches.single().second,
            )

            screen.vm.saveEvent(EventForm.of(screen.content.list, now).removed())
            afterThePause()
            assertNull(screen.content.list.eventDate)
            assertNull(screen.content.list.eventPlace)
            assertFalse(screen.content.showsEventCard)
            assertEquals(mapOf("event_at" to JsonNull, "event_place" to JsonNull), backend.metadataPatches.last().second)
        }

    @Test
    fun `a reply shows at once and is sent, a refused one goes back and says so, and the sheet opening clears that`() =
        runTest {
            backend.rsvps[shared.id] = mapOf(owner to "going")
            val screen = open()
            backend.calls.clear()

            val answer = CompletableDeferred<Unit>()
            backend.rsvpGate = answer
            screen.vm.replyToEvent(RsvpStatus.GOING)
            runCurrent()
            // Shown before the server has it, as iOS sets `replies[me]` first.
            assertEquals("going", screen.vm.state.value.eventReplies[account])
            assertTrue(backend.requests().isEmpty())
            answer.complete(Unit)
            runCurrent()
            assertEquals(listOf("rsvp:going"), backend.requests())
            assertEquals("2 going", screen.content.rsvpSummary(screen.vm.state.value.eventReplies))

            backend.failAt = "rsvp:maybe"
            screen.vm.replyToEvent(RsvpStatus.MAYBE)
            runCurrent()
            assertEquals("going", screen.vm.state.value.eventReplies[account])
            assertTrue(screen.vm.state.value.eventReplyFailed)
            backend.failAt = null

            // The sheet opening again starts without the failure and reads the replies again.
            backend.calls.clear()
            backend.rsvps[shared.id] = mapOf(owner to "going", account to "going")
            screen.vm.eventShown()
            runCurrent()
            assertFalse(screen.vm.state.value.eventReplyFailed)
            assertEquals(listOf("rsvps"), backend.requests())

            // Taking the reply back sends null and removes it.
            screen.vm.replyToEvent(null)
            runCurrent()
            assertEquals(listOf("rsvps", "rsvp:null"), backend.requests())
            assertNull(screen.vm.state.value.eventReplies[account])
            assertFalse(screen.vm.state.value.eventReplyFailed)
        }

    @Test
    fun `a view-only copy can reply but can't change its event`() =
        runTest {
            val screen = open(ShareRole.VIEWER)
            backend.calls.clear()
            screen.vm.saveEvent(EventForm.of(screen.content.list, now).removed())
            afterThePause()
            assertEquals(party, screen.content.list.eventDate)
            assertTrue(backend.metadataPatches.isEmpty())
            assertFalse(screen.content.offersEventDetails)

            screen.vm.replyToEvent(RsvpStatus.NOT_GOING)
            runCurrent()
            assertEquals(listOf("rsvp:not_going"), backend.requests())
            assertEquals("not_going", screen.vm.state.value.eventReplies[account])
        }
}
