package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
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
        // A new end defaults to three hours (a week on a trip, EventRangeTest).
        assertEquals(
            EventForm(false, Instant.parse("2026-10-29T19:00:00Z"), "", end = Instant.parse("2026-10-29T22:00:00Z")),
            EventForm.of(ClearList(name = "Plain"), now, london),
        )
        val evening = Instant.parse("2026-10-29T20:00:00Z")
        assertEquals(Instant.parse("2026-10-30T19:00:00Z"), EventForm.of(ClearList(), evening, london).date)
        val planned = ClearList(eventDate = party, eventPlace = "Southbank Centre")
        assertEquals(
            EventForm(true, party, "Southbank Centre", end = party.plusSeconds(3 * 3_600)),
            EventForm.of(planned, now, london),
        )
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

    // Date ranges (holiday plan M4; ports of iOS PlaceTests, ClearlistTests/PlaceTests.swift:477-520)

    private fun utc(text: String) = Instant.parse(text)

    /**
     * Port of iOS `PlaceTests.eventRangeTextReadsOneDayOrSeveral` (PlaceTests.swift:479-502), en_GB in London; pins
     * the range's date and time formats for ART too (`:compat:device`).
     */
    @Test
    fun `event range text reads one day or several`() {
        val gb = Locale.UK
        val start = utc("2026-11-20T09:00:00Z")
        val whenText = EventText.whenText(start, gb, london, use24Hour = true)
        assertEquals("Fri 20 Nov at 09:00", whenText)
        assertEquals(whenText, EventText.range(start, null, gb, london, use24Hour = true))
        assertEquals("$whenText–23:00", EventText.range(start, utc("2026-11-20T23:00:00Z"), gb, london, use24Hour = true))
        assertEquals("$whenText – Mon 23 Nov", EventText.range(start, utc("2026-11-23T18:00:00Z"), gb, london, use24Hour = true))
        // The same local day is the reader's zone's: 23:30 in London is the next day in Tokyo.
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(
            EventText.whenText(start, gb, tokyo, use24Hour = true) + " – Sat 21 Nov",
            EventText.range(start, utc("2026-11-20T15:30:00Z"), gb, tokyo, use24Hour = true),
        )

        // The local days a range covers, in the place's zone.
        assertEquals(listOf("2026-11-20"), EventRange.days(utc("2026-11-20T23:30:00Z"), null, london))
        assertEquals(listOf("2026-11-21"), EventRange.days(utc("2026-11-20T23:30:00Z"), null, tokyo))
        assertEquals(
            listOf("2026-11-20", "2026-11-21", "2026-11-22", "2026-11-23"),
            EventRange.days(start, utc("2026-11-23T18:00:00Z"), london),
        )
        assertEquals(listOf("2026-11-20"), EventRange.days(start, start.minusSeconds(86_400), london))
        assertEquals(31, EventRange.days(start, start.plusSeconds(90L * 86_400), london).size)
        // Across the clocks going forward.
        assertEquals(
            listOf("2026-03-28", "2026-03-29", "2026-03-30"),
            EventRange.days(utc("2026-03-28T12:00:00Z"), utc("2026-03-30T12:00:00Z"), london),
        )
    }

    /** Port of iOS `PlaceTests.defaultEndIsAWeekForTripsAndThreeHoursOtherwise` (PlaceTests.swift:504-511). */
    @Test
    fun `default end is a week for trips and three hours otherwise`() {
        val start = utc("2026-10-20T09:00:00Z") // 10:00 BST
        assertEquals(utc("2026-10-20T12:00:00Z"), EventRange.defaultEnd(start, tripLike = false, zone = london))
        // A week later at the same local time, across the clocks going back.
        assertEquals(utc("2026-10-27T10:00:00Z"), EventRange.defaultEnd(start, tripLike = true, zone = london))
    }

    /** Port of iOS `PlaceTests.tripLikeListsArePackingHolidayTravelAndCamping` (PlaceTests.swift:513-520). */
    @Test
    fun `trip-like lists are packing holiday travel and camping`() {
        assertTrue(EventRange.isTripLike(ClearList(name = "Bag", listType = ListType.PACKING)))
        assertTrue(EventRange.isTripLike(ClearList(name = "Beach", emoji = "🏖️", listType = ListType.GENERAL)))
        assertTrue(EventRange.isTripLike(ClearList(name = "Flight", emoji = "✈️", listType = ListType.TODO)))
        assertTrue(EventRange.isTripLike(ClearList(name = "Tent", emoji = "🏕️", listType = ListType.GENERAL)))
        assertFalse(EventRange.isTripLike(ClearList(name = "Shop", emoji = "🛒", listType = ListType.GROCERY)))
        assertFalse(EventRange.isTripLike(ClearList(name = "Party", emoji = "🎉", listType = ListType.GENERAL)))
    }
}
