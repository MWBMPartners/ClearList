package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherHour
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The logic behind M4's event sheet and day sheet, as iOS's `WeatherViewTests` and `save()` have it
 * (ViewsListEventSheet.swift:95-128, :469-483; ViewsWeatherStrip.swift:304-317): the end picker's range, the Maps links,
 * what Done saves, and the day sheet's sentences.
 */
class EventRangeTest {
    private val london = ZoneId.of("Europe/London")
    private val gb = Locale.UK
    private val start = Instant.ofEpochSecond(1_800_000_000)
    private val sagrada = Place("Sagrada Família", "Carrer de Mallorca, 401", 41.403629, 2.174356, "I63802885C0D1C4CF", "Europe/Madrid")

    /** iOS `WeatherViewTests.theEndPickerStaysBetweenTheStartAnd366DaysLater`. */
    @Test
    fun theEndPickerStaysBetweenTheStartAnd366DaysLater() {
        val range = EventRangeInput.endRange(start)
        assertEquals(start, range.start)
        assertEquals(start.plusSeconds(366 * 86_400L), range.endInclusive)
        assertEquals(start, EventRangeInput.clampedEnd(start.minusSeconds(60), start))
        assertEquals(range.endInclusive, EventRangeInput.clampedEnd(start.plusSeconds(400 * 86_400L), start))
        val inside = start.plusSeconds(7 * 86_400L)
        assertEquals(inside, EventRangeInput.clampedEnd(inside, start))
    }

    /** iOS `WeatherViewTests.openInMapsUsesTheCoordinateAndAnEncodedName`, with Android's `geo:` for Apple Maps' link. */
    @Test
    fun openInMapsUsesTheCoordinateAndAnEncodedName() {
        val place = Place("Fish & Chips + More", null, 51.5074, -0.1278, null, null)
        assertEquals("geo:51.5074,-0.1278?q=51.5074,-0.1278(Fish%20%26%20Chips%20%2B%20More)", EventPlaceLink.geoUri(place))
        assertNull(EventPlaceLink.geoUri("  "))
        assertNull(EventPlaceLink.geoUri(" \t "))
        assertEquals("geo:0,0?q=Victoria%20Park", EventPlaceLink.geoUri("Victoria Park"))
        // UTF-8, byte by byte; the unreserved characters stay.
        assertEquals("geo:0,0?q=Sagrada%20Fam%C3%ADlia-a.b_c~", EventPlaceLink.geoUri("Sagrada Família-a.b_c~"))
        assertEquals("https://www.google.com/maps/search/?api=1&query=41.403629,2.174356", EventPlaceLink.webUri(sagrada))
    }

    /** iOS `WeatherViewTests.theDaySheetReadsHighLowAndHours`. */
    @Test
    fun theDaySheetReadsHighLowAndHours() {
        val day = WeatherDay("2026-11-21", condition = "Rain", highC = 18.4, lowC = 11.0, precipChance = 40, hours = true)
        assertEquals("High 18° · Low 11°", WeatherSheetText.highLow(day, false, gb))
        assertEquals("High 65° · Low 52°", WeatherSheetText.highLow(day, true, gb))
        val time = Instant.parse("2026-11-21T14:00:00Z")
        val hour = WeatherHour(time, "PartlyCloudy", 15.0, 40, false)
        assertEquals("14:00, Partly Cloudy, 15°, 40% chance of rain", WeatherSheetText.hourLabel(hour, london, false, gb, true))
        val dry = WeatherHour(time, "Clear", 9.0, 5, false)
        assertEquals("14:00, Clear, 9°", WeatherSheetText.hourLabel(dry, london, false, gb, true))
    }

    @Test
    fun `the form opens on the effective end and place, a week for a trip and three hours otherwise`() {
        val trip = ClearList(listType = ListType.PACKING, eventDate = start, eventEndDate = start.plusSeconds(3 * 86_400L))
        val opened = EventForm.of(trip, start, london)
        assertTrue(opened.hasEnd)
        assertEquals(start.plusSeconds(3 * 86_400L), opened.end)
        // No end: a trip's picker waits at a week, anything else at three hours.
        assertEquals(start.plusSeconds(7 * 86_400L), EventForm.of(trip.copy(eventEndDate = null), start, london).end)
        val party = ClearList(eventDate = start)
        assertEquals(start.plusSeconds(3 * 3_600L), EventForm.of(party, start, london).end)
        // An end before the start, or over 366 days after, doesn't count.
        assertTrue(!EventForm.of(party.copy(eventEndDate = start.minusSeconds(1)), start, london).hasEnd)
        assertTrue(!EventForm.of(party.copy(eventEndDate = start.plusSeconds(367 * 86_400L)), start, london).hasEnd)
        // The place counts only while the text names it.
        val placed = party.copy(eventPlace = sagrada.name, place = sagrada)
        assertEquals(sagrada, EventForm.of(placed, start, london).picked)
        assertNull(EventForm.of(placed.copy(eventPlace = "Sagrada"), start, london).picked)
    }

    @Test
    fun `End Date switched on takes the default only when the end is before the start`() {
        val party = ClearList(eventDate = start)
        val form = EventForm.of(party, start, london).copy(end = start.minusSeconds(60))
        assertEquals(start.plusSeconds(3 * 3_600L), form.withEnd(true, tripLike = false, zone = london).end)
        assertEquals(start.plusSeconds(7 * 86_400L), form.withEnd(true, tripLike = true, zone = london).end)
        val later = form.copy(end = start.plusSeconds(60))
        assertEquals(later.end, later.withEnd(true, tripLike = true, zone = london).end)
        // Moving the start clamps the end to it; turning End Date on then applies the default, not an empty range.
        val clamped = later.copy(hasEnd = false, end = start.plusSeconds(86_400L)).on(java.time.LocalDate.of(2030, 1, 1), london)
        assertEquals(clamped.date, clamped.end)
        assertEquals(clamped.date.plusSeconds(3 * 3_600L), clamped.withEnd(true, tripLike = false, zone = london).end)
        // Moving the start keeps the end inside its range (iOS `.onChange(of: date)`).
        val moved = later.copy(hasEnd = true, end = start.plusSeconds(10 * 86_400L)).on(java.time.LocalDate.of(2030, 1, 1), london)
        assertEquals(moved.date, moved.end)
    }

    /** iOS `save()`: the end only with a date and End Date on, never before the start; the picked place's name is the text. */
    @Test
    fun doneSavesTheRangeAndThePlaceTogether() {
        val list = ClearList(name = "Trip")
        val form = EventForm.of(list, start, london).copy(hasDate = true, hasEnd = true, picked = sagrada, place = "typed")
        val end = form.end
        val saved = checkNotNull(form.changes(list))
        assertEquals(form.date, saved.date)
        assertEquals(end, saved.end)
        assertEquals(sagrada.name, saved.place)
        assertEquals(sagrada, saved.structured)
        // An end before the start is raised to the start.
        assertEquals(form.date, form.copy(end = form.date.minusSeconds(3_600)).changes(list)?.end)
        // End Date off, or no date: no end.
        assertNull(form.copy(hasEnd = false).changes(list)?.end)
        assertNull(form.copy(hasDate = false).changes(list)?.end)
        // Unchanged: nothing is saved.
        val stored = list.copy(eventDate = saved.date, eventEndDate = saved.end, eventPlace = saved.place, place = saved.structured)
        assertNull(EventForm.of(stored, start, london).changes(stored))
        // Typed text without a pick is the text alone.
        assertEquals(EventDetails(form.date, "Home", form.end, null), form.copy(picked = null, place = " Home ").changes(list))
        // Remove Event Details clears all of it, the place included.
        assertEquals(EventDetails(null, null), EventForm.of(stored, start, london).removed().changes(stored))
        assertTrue(EventForm.offersRemove(ClearList(place = sagrada)))
    }
}
