package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * Ports of the zone cases of iOS TripUITests (M9b T7a: `testZoneNoteShowsForAFarAwayStop`, `testNoZoneNoteWhenTheStopIsInThePhonesZone`,
 * `testZonelessTripSaysTheTimesFollowThisPhone`, `testTripOpensOfflineWithSavedWeatherAndTimes`) and of TravelUITests'
 * `testAPlanThatEndsElsewhereHasNoGapAfterIt`: the screens over [TripHarness] with a London phone, no network. The Item Details footer
 * is in `:feature:itemdetail` (`PlanDetailsZoneTest`).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripZoneScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val tokyo = Place("Tokyo", "Japan", 35.6762, 139.6503, null, "Asia/Tokyo")

    /** The seeded trip with its London stop moved to [place] (or to a place with no zone, or none at all). */
    private fun seeded(
        place: Place? = tokyo,
        shareRole: ShareRole? = null,
        timed: Boolean = true,
    ): TripSeed.Seeded {
        val base = TripGallery.seed
        val lists =
            base.lists.map {
                when {
                    it.name == TripSeed.LONDON_NAME -> it.copy(place = place)
                    shareRole != null && it.parentListId == null -> it.copy(isSharedRemotely = true, shareRole = shareRole)
                    else -> it
                }
            }
        val items =
            if (timed) base.items else base.items.mapValues { (_, plans) -> plans.map { it.copy(startAt = null, durationMinutes = null) } }
        return TripSeed.Seeded(lists, items)
    }

    private fun show(
        harness: TripHarness,
        routes: List<TripRoute> = emptyList(),
    ) {
        compose.setContent { TripFrame { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) } }
    }

    private fun agenda(harness: TripHarness) =
        show(harness, listOf(TripRoute.Node(harness.lists.first { it.name == TripSeed.LONDON_NAME }.id)))

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun label(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

    /** The Tokyo stop is viewed before its days, so the note reads at noon of the first day: 9 hours ahead of London in November. */
    private val tokyoSpoken = "Times are Tokyo time, 9 hours ahead of you"

    /** A London phone and a Tokyo stop: the stop's agenda and its Day screen say whose time it is. */
    @Test
    fun testZoneNoteShowsForAFarAwayStop() {
        val harness = TripHarness(seeded())
        agenda(harness)
        compose.onNodeWithTag("trip-zone-note", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(tokyoSpoken, label("trip-zone-note"))
        compose.onNode(hasText("Tokyo time (GMT+9) · 9 h ahead of you")).assertExists()
        assertFalse(shown("trip-zone-none"))
    }

    @Test
    fun testZoneNoteIsTheDayScreensFirstRow() {
        val london = TripHarness(seeded()).lists.first { it.name == TripSeed.LONDON_NAME }
        show(TripHarness(seeded()), listOf(TripRoute.Day(london.id, TripGallery.day(0))))
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNodeWithTag("trip-zone-note", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(tokyoSpoken, label("trip-zone-note"))
    }

    /** The same phone and stop in its own zone: no note at all. */
    @Test
    fun testNoZoneNoteWhenTheStopIsInThePhonesZone() {
        agenda(TripHarness())
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertFalse(shown("trip-zone-note"))
        assertFalse(shown("trip-zone-none"))
    }

    /** A flight lands: the phone's zone changes under the open screen, and the note follows without a restart. */
    @Test
    fun testTheNoteFollowsAChangeOfThePhonesZone() {
        val harness = TripHarness()
        agenda(harness)
        assertFalse(shown("trip-zone-note"))
        harness.deviceZone = ZoneId.of("Asia/Tokyo")
        compose.waitForIdle()
        assertEquals("Times are London time, 9 hours behind you", label("trip-zone-note"))
        harness.deviceZone = TripGallery.LONDON
        compose.waitForIdle()
        assertFalse(shown("trip-zone-note"))
    }

    /** A trip with no place has no zone: it says the times follow the phone, and an editor can add a place. */
    @Test
    fun testZonelessTripSaysTheTimesFollowThisPhone() {
        agenda(TripHarness(seeded(place = null)))
        compose.onNodeWithTag("trip-zone-none").assertIsDisplayed()
        compose.onNode(hasText("Times follow this phone's time zone.")).assertExists()
        assertFalse(shown("trip-zone-note"))
        compose.onNodeWithTag("trip-zone-add-place").assertIsDisplayed()
        compose.onNodeWithTag("trip-zone-add-place").performClick()
        compose.onNodeWithTag("stop-details-sheet").assertExists()
    }

    @Test
    fun testAddAPlaceOnTheDayScreenOpensTheStopsDetails() {
        val harness = TripHarness(seeded(place = null))
        show(harness, listOf(TripRoute.Day(harness.lists.first { it.name == TripSeed.LONDON_NAME }.id, TripGallery.day(0))))
        compose.onNodeWithTag("trip-zone-none").assertIsDisplayed()
        compose.onNodeWithTag("trip-zone-add-place").performClick()
        compose.onNodeWithTag("stop-details-sheet").assertExists()
    }

    /** A place with no zone id is no zone: the same words, and an Idea with a remembered time counts as a timed plan. */
    @Test
    fun testAPlaceWithoutAZoneIsNoZone() {
        agenda(TripHarness(seeded(place = Place("Somewhere", null, 1.0, 2.0, null, null))))
        compose.onNodeWithTag("trip-zone-none").assertIsDisplayed()
    }

    @Test
    fun testTheZonelessNoteWaitsForATimedPlan() {
        agenda(TripHarness(seeded(place = null, timed = false)))
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertFalse("no plan has a time yet", shown("trip-zone-none"))
    }

    @Test
    fun testAViewerReadsTheZonelessNoteWithoutTheButton() {
        agenda(TripHarness(seeded(place = null, shareRole = ShareRole.VIEWER)))
        compose.onNodeWithTag("trip-zone-none").assertIsDisplayed()
        assertFalse(shown("trip-zone-add-place"))
    }

    /** Offline with last night's forecast: the plans and the day chips show, and the agenda says when the forecast was fetched. */
    @Test
    fun testTripOpensOfflineWithSavedWeatherAndTimes() {
        val fetched = TripGallery.NOW.minusSeconds(30 * 3_600)
        val harness = TripHarness(weatherUpdated = fetched)
        agenda(harness)
        compose.onNodeWithTag("day-chip-${TripGallery.day(0)}").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("weather-updated"))
        compose.onNodeWithTag("weather-updated").assertIsDisplayed()
        compose.onNode(hasText("Updated Tue 10 Nov")).assertExists()
    }

    @Test
    fun testNoUpdatedLabelWhileTheForecastIsFresh() {
        agenda(TripHarness())
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertFalse(shown("weather-updated"))
    }

    @Test
    fun testTheUpdatedLabelReadsATimeOnTheDayItWasFetched() {
        val harness = TripHarness(weatherUpdated = Instant.parse("2026-11-12T02:21:00Z"))
        agenda(harness)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("weather-updated"))
        compose.onNode(hasText("Updated 02:21")).assertExists()
    }

    /**
     * Apple's mark and "Other data sources" wherever Apple's weather shows (WeatherKit's attribution rule; iOS StopAgendaView
     * `WeatherAttributionRow`, ViewsStopAgendaView.swift `agenda`): under the agenda's days, whose chips and headers show the
     * forecast (M9b T11: Android's agenda never drew it).
     */
    @Test
    fun testTheAgendaCreditsAppleWeatherUnderItsForecast() {
        agenda(TripHarness())
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("weather-attribution"))
        compose.onNodeWithTag("weather-attribution").assertIsDisplayed()
        assertEquals("Apple Weather. Other data sources", label("weather-attribution"))
    }

    @Test
    fun testNoAttributionOnAnAgendaWithoutAForecast() {
        agenda(TripHarness(withWeather = false))
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertFalse(shown("weather-attribution"))
    }

    /** A stop with no zone whose only timed plan is [only]: every other plan has no time. */
    private fun zonelessStopWithOneTimed(change: (com.mwbm.clearlist.core.model.ListItem) -> com.mwbm.clearlist.core.model.ListItem?) {
        val base = TripGallery.seed
        val london = base.londonStop
        val untimed = base.items.getValue(london.id).map { it.copy(startAt = null, durationMinutes = null) }
        val only = checkNotNull(untimed.firstNotNullOfOrNull(change))
        val items = untimed.map { if (it.id == only.id) only else it }
        val harness =
            TripHarness(
                TripSeed.Seeded(
                    base.lists.map {
                        if (it.id ==
                            london.id
                        ) {
                            it.copy(place = null)
                        } else {
                            it
                        }
                    },
                    base.items + (london.id to items),
                ),
            )
        agenda(harness)
        compose.onNodeWithTag("trip-zone-none").assertIsDisplayed()
    }

    /**
     * "Timed" is any plan with a start time, on any day: an Idea that remembers a time and a crossed-out plan count (iOS
     * `timedPlanCount`, M9b T8 verdict 5), so the zone-less note shows for a node whose only timed plans are those.
     */
    @Test
    fun testAnIdeaWithARememberedTimeIsATimedPlan() {
        zonelessStopWithOneTimed { if (it.dayDate == null && it.name == "Borough Market") it.copy(startAt = TripGallery.NOW) else null }
    }

    @Test
    fun testACrossedOutPlanWithATimeIsATimedPlan() {
        zonelessStopWithOneTimed {
            if (it.name ==
                "British Museum"
            ) {
                it.copy(startAt = TripGallery.NOW, crossedOutAt = TripGallery.NOW)
            } else {
                null
            }
        }
    }

    // The none gap

    private fun gapIds() =
        compose
            .onAllNodes(
                androidx.compose.ui.test.SemanticsMatcher("a gap row") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("gap-") ==
                        true
                },
            ).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            // The row itself, not its menu's items (`gap-mode-…`, `gap-apple-…`, `gap-google-…`).
            .filter { it.removePrefix("gap-").length == UUID_LENGTH }

    /**
     * A plan whose next-step word is "none" (the trip continues elsewhere) has no gap after it: lunch ends elsewhere, so the
     * museum-to-lunch gap stays and the lunch-to-Tower gap is gone, and nobody asked for its travel time.
     */
    @Test
    fun testAPlanThatEndsElsewhereHasNoGapAfterIt() {
        val base = TripGallery.travelSeed
        val london = base.londonStop
        val items =
            base.items +
                (
                    london.id to
                        base.items.getValue(london.id).map { if (it.name == "Lunch at Dishoom") it.copy(travelModeToNext = "none") else it }
                )
        val harness = TripHarness(TripSeed.Seeded(base.lists, items), withTravel = true)
        show(harness, listOf(TripRoute.Day(london.id, TripGallery.day(0))))
        compose.waitUntil(5_000) { gapIds().isNotEmpty() }
        val lunch = base.items.getValue(london.id).first { it.name == "Lunch at Dishoom" }
        val museum = base.items.getValue(london.id).first { it.name == "British Museum" }
        assertEquals("only the gap before lunch stays", listOf("gap-${museum.id.toString().lowercase()}"), gapIds())
        compose.waitForIdle()
        assertTrue(harness.wants.none { it.startsWith("want ${lunch.id.toString().lowercase()}") })
        assertEquals("one origin asked: museum to lunch", 1, harness.travelCalls)
    }

    private companion object {
        const val UUID_LENGTH = 36
    }
}
