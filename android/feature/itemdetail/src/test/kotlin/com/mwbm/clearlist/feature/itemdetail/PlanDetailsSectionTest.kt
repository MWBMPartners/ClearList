package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.UUID

/** Item Details for a plan (ViewsPlanDetailsSection.swift): the Plan section, with iOS's identifiers, in place of Details. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class PlanDetailsSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val london = ZoneId.of("Europe/London")
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val stop =
        ClearList(
            id = UUID.fromString("00000000-0000-4000-8000-000000000040"),
            name = "London",
            layout = TripLayout.ITINERARY,
            eventDate = TripTime.noon(days.first(), london),
            eventEndDate = TripTime.noon(days.last(), london),
            place = Place("London", "England", 51.5, -0.12, null, "Europe/London"),
        )
    private val museum =
        ListItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000051"),
            name = "Museum",
            dayDate = days.first(),
            startAt = TripTime.instant(days.first(), 630, london),
            durationMinutes = 90,
            bookingRef = "ABC123",
            costMinor = 2400,
            currency = "GBP",
        )

    private val calls = mutableListOf<String>()
    private var state: ItemDetailState by mutableStateOf(planState(museum))
    private var findQuery: String? = null

    private fun planState(item: ListItem) =
        ItemGallery.state(stop, item).copy(trip = PlanTrip(listOf(stop), mapOf(stop.id to listOf(item))))

    private val plan =
        PlanActions(
            setDay = { calls += "day $it" },
            setTimed = { calls += "timed $it" },
            setStart = { calls += "start $it" },
            setLength = { calls += "length $it" },
            setEnd = { calls += "end $it" },
            setDuration = { calls += "duration $it" },
            removePlace = { calls += "remove place" },
            setBookingRef = { calls += "booking $it" },
            setCost = { text, currency -> calls += "cost $text $currency" },
        )

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(), LocalItemDetailZone provides london) {
                    ItemDetailSheet(
                        state,
                        ItemDetailActions(plan = plan),
                        onDismiss = {},
                        initialDetent = SheetDetent.Large,
                        planPlacePicker = { query, _ -> findQuery = query },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tag(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    /** Port of the footer case of iOS `testZoneNoteShowsForAFarAwayStop` (M9b T7a): a Tokyo stop read from a London phone says whose time it is. */
    @Test
    fun `Item Details says a far-away stop's times are its own, and when the plan starts for the phone`() {
        val tokyo = stop.copy(place = Place("Tokyo", "Japan", 35.68, 139.65, null, "Asia/Tokyo"))
        state = ItemGallery.state(tokyo, museum).copy(trip = PlanTrip(listOf(tokyo), mapOf(tokyo.id to listOf(museum))))
        show()
        tag("plan-zone-footer").assertIsDisplayed()
        compose.onNodeWithText("Times are Tokyo time (GMT+9). Starts at 10:30 your time.").assertIsDisplayed()
    }

    @Test
    fun `an untimed plan's footer only names the zone`() {
        val tokyo = stop.copy(place = Place("Tokyo", "Japan", 35.68, 139.65, null, "Asia/Tokyo"))
        val untimed = museum.copy(startAt = null, durationMinutes = null)
        state = ItemGallery.state(tokyo, untimed).copy(trip = PlanTrip(listOf(tokyo), mapOf(tokyo.id to listOf(untimed))))
        show()
        compose.onNodeWithText("Times are Tokyo time (GMT+9).").assertIsDisplayed()
    }

    @Test
    fun `no footer when the stop is in the phone's zone`() {
        show()
        assertTrue(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag("plan-zone-footer"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `a plan shows the Plan section with iOS's identifiers and none of the quick details`() {
        show()
        compose.onNodeWithText("PLAN").assertIsDisplayed()
        for (tag in listOf(
            "plan-day",
            "plan-time-toggle",
            "plan-starts",
            "plan-length",
            "plan-duration",
            "plan-booking-ref",
            "plan-cost",
            "plan-currency",
        )) {
            tag(tag).assertIsDisplayed()
        }
        // No place yet: Find on Map. No end: the duration stepper rather than Ends.
        tag("plan-place-search").assertIsDisplayed()
        assertTrue(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag("plan-ends"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
        // Details' Unit and Aisle rows, and Purchase Intelligence, are not drawn.
        assertTrue(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText("Unit"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText("DETAILS"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `a list item still shows Details`() {
        state = ItemGallery.state(ItemGallery.groceries, ItemGallery.cheese)
        show()
        compose.onNodeWithText("DETAILS").assertIsDisplayed()
        assertTrue(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag("plan-day"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `the day menu offers Ideas and each day of the stop, and picking one moves the plan`() {
        show()
        compose.onNodeWithText("Mon 1 Jun").performClick()
        compose.onNodeWithText("Ideas").assertIsDisplayed()
        compose.onNodeWithText("Tue 2 Jun").performClick()
        assertEquals(listOf("day 2026-06-02"), calls)
    }

    @Test
    fun `Time, the length menu and a place's remove and find rows call their writes`() {
        show()
        tag("plan-time-toggle").performClick()
        compose.onNodeWithText("Duration").performScrollTo().performClick()
        compose.onNodeWithText("Ends At").performClick()
        tag("plan-place-search").performClick()
        compose.waitForIdle()
        assertEquals(listOf("timed false", "length 1"), calls)
        assertEquals("", findQuery)
    }

    @Test
    fun `a place shows its name and address, with Remove Place`() {
        state = planState(museum.copy(place = Place("British Museum", "Great Russell Street", 51.5, -0.12)))
        show()
        tag("plan-place").assertIsDisplayed()
        compose.onNodeWithText("Great Russell Street").assertIsDisplayed()
        tag("plan-place-remove").performClick()
        assertEquals(listOf("remove place"), calls)
    }

    @Test
    fun `a note's pin names what Find on Map looks for`() {
        state = planState(museum.copy(notes = "📍 Tower Hill"))
        show()
        compose.onNodeWithText("Find “Tower Hill” on Map").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Tower Hill", findQuery)
    }
}
