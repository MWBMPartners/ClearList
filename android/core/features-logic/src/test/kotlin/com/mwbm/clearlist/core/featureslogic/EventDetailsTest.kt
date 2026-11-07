package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Event sheet's rules (iOS `ListEventSheet`, ViewsListEventSheet.swift:171-336). */
class EventDetailsTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-29T09:41:00Z")
    private val party = Instant.parse("2026-11-01T19:00:00Z")

    @Test
    fun `the sheet opens on the list's event, or 7 pm today for a new one`() {
        assertEquals(EventForm(false, Instant.parse("2026-10-29T19:00:00Z"), ""), EventForm.of(ClearList(name = "Plain"), now, london))
        val evening = Instant.parse("2026-10-29T20:00:00Z")
        assertEquals(Instant.parse("2026-10-30T19:00:00Z"), EventForm.of(ClearList(), evening, london).date)
        val planned = ClearList(eventDate = party, eventPlace = "Southbank Centre")
        assertEquals(EventForm(true, party, "Southbank Centre"), EventForm.of(planned, now, london))
        // A place with no date opens with the switch off.
        assertFalse(EventForm.of(ClearList(eventPlace = "Home"), now, london).hasDate)
    }

    @Test
    fun `Done saves the date while it's on and the place trimmed and cut, and nothing unchanged`() {
        val list = ClearList(eventDate = party, eventPlace = "Southbank Centre")
        val form = EventForm.of(list, now, london)
        assertNull(form.changes(list))
        // Spaces and line breaks round the place go, so it's the same place.
        assertNull(form.copy(place = "  Southbank Centre\n").changes(list))
        assertEquals(EventDetails(null, "Southbank Centre"), form.copy(hasDate = false).changes(list))
        assertEquals(EventDetails(party, null), form.copy(place = " \t ").changes(list))
        assertEquals(EventDetails(party, "x".repeat(200)), form.copy(place = "x".repeat(250)).changes(list))
        // Off, the picker's date isn't saved however it was changed.
        val off = EventForm.of(ClearList(), now, london)
        assertNull(off.at(12, 30, london).changes(ClearList()))
        assertEquals(EventDetails(off.date, null), off.copy(hasDate = true).changes(ClearList()))
    }

    @Test
    fun `Remove Event Details clears both and shows only on an editable list with an event`() {
        val list = ClearList(eventDate = party, eventPlace = "Southbank Centre")
        assertEquals(EventDetails(null, null), EventForm.of(list, now, london).removed().changes(list))
        assertTrue(EventForm.offersRemove(list))
        // An empty place counts, as iOS checks for nil.
        assertTrue(EventForm.offersRemove(ClearList(eventPlace = "")))
        assertFalse(EventForm.offersRemove(ClearList()))
        assertFalse(EventForm.offersRemove(list.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)))
        assertTrue(EventForm.offersRemove(list.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)))
    }

    @Test
    fun `the picker keeps the time when the day changes and the day when the time does`() {
        val form = EventForm(true, party, "")
        assertEquals(Instant.parse("2026-11-03T19:00:00Z"), form.on(LocalDate.of(2026, 11, 3), london).date)
        assertEquals(Instant.parse("2026-11-01T08:15:00Z"), form.at(8, 15, london).date)
        // Across the clocks going back (25 Oct in London), 19:00 stays 19:00 local.
        val summer = EventForm(true, Instant.parse("2026-10-24T18:00:00Z"), "")
        assertEquals(Instant.parse("2026-10-26T19:00:00Z"), summer.on(LocalDate.of(2026, 10, 26), london).date)
    }

    @Test
    fun `Open in Maps shows once the place has more than spaces`() {
        assertNull(EventForm(false, party, "").mapsQuery)
        assertNull(EventForm(false, party, " \t ").mapsQuery)
        assertEquals(" Southbank Centre ", EventForm(false, party, " Southbank Centre ").mapsQuery)
        // iOS trims only `.whitespaces` here, so a line break alone still shows it.
        assertEquals("\n", EventForm(false, party, "\n").mapsQuery)
    }

    @Test
    fun `who's coming lists the people with accounts and each one's reply`() {
        val me = AssignablePerson("Xavi", "me", "#FF2D55", isMe = true)
        val aleesha = AssignablePerson("Aleesha", "aleesha", "#5856D6")
        val sam = AssignablePerson("Sam", "sam", "#34C759")
        val child = AssignablePerson("Mia", null, "#FF9500")
        val people = listOf(me, aleesha, sam, child)
        val replies = mapOf("aleesha" to "going", "me" to "maybe", "sam" to "nonsense")
        assertEquals(RsvpStatus.MAYBE, EventReplies.mine(people, replies))
        assertNull(EventReplies.mine(people, emptyMap()))
        assertNull(EventReplies.mine(listOf(aleesha), replies))
        assertEquals(listOf(me to RsvpStatus.MAYBE, aleesha to RsvpStatus.GOING, sam to null), EventReplies.rows(people, replies))
    }

    @Test
    fun `a reply shows at once and taking it back removes it`() {
        val me = AssignablePerson("Xavi", "me", "#FF2D55", isMe = true)
        val aleesha = AssignablePerson("Aleesha", "aleesha", "#5856D6")
        val replies = mapOf("aleesha" to "going")
        assertEquals(
            mapOf("aleesha" to "going", "me" to "not_going"),
            EventReplies.replying(listOf(me, aleesha), replies, RsvpStatus.NOT_GOING),
        )
        assertEquals(replies, EventReplies.replying(listOf(me, aleesha), replies + ("me" to "going"), null))
        // Signed out, the user has no account on the list to reply as.
        assertNull(EventReplies.replying(listOf(AssignablePerson("You", null, "#FF2D55", isMe = true), aleesha), replies, RsvpStatus.GOING))
    }
}
