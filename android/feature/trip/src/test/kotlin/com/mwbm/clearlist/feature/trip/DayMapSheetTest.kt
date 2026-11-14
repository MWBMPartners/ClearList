package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.DayMap
import com.mwbm.clearlist.core.featureslogic.DayMapStyle
import com.mwbm.clearlist.core.featureslogic.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * Ports of iOS `DayMapUITests` (ClearlistUITests/DayMapUITests.swift, same names) on the seeded "Spring tour", then the sheet's own rules.
 * No network and no map tiles: the sheet draws [RouteSchematic] (as TripFrame provides it), so the tests read the sheet's own stops,
 * card and list, and never load MapLibre, a style or a tile. "Open in Maps" is checked against the opener, which only records.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class DayMapSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<String>()
    private val links = mutableListOf<String>()
    private val opener = DayMapOpener({ opened += it }, { links += it })

    private fun show(
        harness: TripHarness,
        stop: String,
        offset: Int,
        now: Instant? = null,
    ) {
        val list = harness.lists.first { it.name == stop }
        val routes = listOf(TripRoute.Day(list.id, TripGallery.day(offset)))
        compose.setContent {
            TripFrame {
                CompositionLocalProvider(
                    LocalDayMapOpener provides opener,
                    LocalTripNow provides (now?.let { at -> { at } } ?: { TripGallery.NOW }),
                ) {
                    TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes)
                }
            }
        }
        compose.onNodeWithTag("trip-day").assertExists()
    }

    private fun tag(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.TestTag)

    private fun description(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun nodes(prefix: String): List<SemanticsNode> =
        compose
            .onAllNodes(SemanticsMatcher("tagged $prefix…") { tag(it)?.startsWith(prefix) == true })
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }

    private fun isSelected(node: SemanticsNode): Boolean = node.config.getOrNull(SemanticsProperties.Selected) == true

    private fun has(tag: String) = compose.onAllNodes(SemanticsMatcher("tagged $tag") { tag(it) == tag }).fetchSemanticsNodes().isNotEmpty()

    private fun openMap() {
        compose.onNodeWithTag("day-map").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-map-view").assertExists()
    }

    private fun card(text: String) =
        compose.onNode(
            hasText(text, substring = true) and SemanticsMatcher("the card") { tag(it) == "day-map-card" },
        )

    /** The Map button opens the sheet on the day's stops in order, the first stop selected; a tap on a row moves the selection and the card. */
    @Test
    fun testDayMapOpensFromTheDayAndSelectsAStop() {
        show(TripHarness(TripGallery.travelSeed, withTravel = true), TripSeed.LONDON_NAME, 0)
        compose.onNodeWithTag("day-map").assertIsDisplayed()
        assertEquals("Map", description(compose.onNodeWithTag("day-map").fetchSemanticsNode()))
        openMap()
        // The title is the Day screen's, in the sheet's bar too.
        assertEquals(2, compose.onAllNodes(hasText("Day 1 · ", substring = true)).fetchSemanticsNodes().size)

        // The stops in order; the crossed-out Hyde Park picnic is not one of them.
        val rows = nodes("day-map-row-")
        assertEquals("Three placed plans: ${rows.map(::description)}", 3, rows.size)
        assertTrue(description(rows[0])!!.startsWith("Stop 1, ") && description(rows[0])!!.contains("British Museum"))
        assertTrue(description(rows[1])!!.startsWith("Stop 2, ") && description(rows[1])!!.contains("Lunch at Dishoom"))
        assertTrue(description(rows[2])!!.startsWith("Stop 3, ") && description(rows[2])!!.contains("Tower of London"))
        assertFalse("Every plan has a place", has("day-map-unplaced"))

        // The pins carry the same labels (the schematic keeps the badges).
        val pins = nodes("day-map-pin-")
        assertEquals(
            listOf(
                "Stop 1, British Museum",
                "Stop 2, Lunch at Dishoom",
                "Stop 3, Tower of London",
            ),
            pins.map(::description).sortedBy {
                it
            },
        )

        // The first stop is selected, its card says so, and "Open in Maps" is there (not tapped).
        assertTrue(isSelected(rows[0]))
        assertFalse(isSelected(rows[1]))
        card("Stop 1 of 3").assertExists()
        card("British Museum").assertExists()
        compose.onNodeWithTag("day-map-card").assertExists()
        assertEquals("Open in Maps", description(compose.onNodeWithTag("day-map-open").fetchSemanticsNode()))
        assertTrue("Nothing opens until it is tapped", opened.isEmpty())

        compose.onNodeWithTag(tag(rows[1])!!).performClick()
        compose.waitForIdle()
        card("Stop 2 of 3").assertExists()
        card("Lunch at Dishoom").assertExists()
        assertTrue(isSelected(nodes("day-map-row-")[1]))
        assertFalse(isSelected(nodes("day-map-row-")[0]))

        // A pin selects too.
        compose.onNodeWithTag(tag(pins.first { description(it)!!.startsWith("Stop 3, ") })!!).performClick()
        compose.waitForIdle()
        card("Stop 3 of 3").assertExists()
        card("Tower of London").assertExists()

        compose.onNodeWithTag("day-map-done").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("trip-day").assertExists()
        assertFalse(has("day-map-view"))
    }

    /** Plans without a place stay off the map and in a footnote, with the count. */
    @Test
    fun testPlansWithoutAPlaceAreCountedNotListed() {
        show(TripHarness(), TripSeed.LONDON_NAME, 0)
        compose.onNodeWithTag("day-map").assertExists()
        openMap()
        val rows = nodes("day-map-row-")
        assertEquals(rows.map(::description).toString(), 1, rows.size)
        assertTrue(description(rows[0])!!.contains("British Museum"))
        compose.onNodeWithTag("day-map-unplaced").assertExists()
        compose.onNode(hasText("2 plans without a place aren't on the map.")).assertExists()
        assertEquals("An unplaced plan isn't a pin", 1, nodes("day-map-pin-").size)
    }

    /** A day with no places has no Map button. */
    @Test
    fun testMapButtonHiddenWithoutPlaces() {
        show(TripHarness(), TripSeed.PARIS_NAME, 3)
        compose.onNodeWithTag("day-previous").assertExists()
        assertFalse("Nothing on the day has a place", has("day-map"))
    }

    @Test
    fun `one plan without a place is counted in the singular`() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        // Day 1 of the travel seed: its plans with a place are on the map, the rest are counted.
        val unplaced = DayMap.unplacedCount(dayMapPlans(harness.state, london, TripGallery.day(0)))
        assertEquals(0, unplaced)
        // Take one plan's place away so exactly one is unplaced.
        val first = harness.items.getValue(london.id).first { it.dayDate == TripGallery.day(0) && it.place != null && !it.isCrossedOut }
        harness.items =
            harness.items + (london.id to harness.items.getValue(london.id).map { if (it.id == first.id) it.copy(place = null) else it })
        show(harness, TripSeed.LONDON_NAME, 0)
        openMap()
        compose.onNode(hasText("1 plan without a place isn't on the map.")).assertExists()
    }

    @Test
    fun `the sheet shows the attribution over the map`() {
        show(TripHarness(TripGallery.travelSeed, withTravel = true), TripSeed.LONDON_NAME, 0)
        openMap()
        compose.onNodeWithTag("day-map-attribution").assertIsDisplayed()
        compose.onNode(hasText("OpenFreeMap © OpenMapTiles © OpenStreetMap contributors")).assertIsDisplayed()
    }

    @Test
    fun `the attribution opens the OpenStreetMap copyright page`() {
        show(TripHarness(TripGallery.travelSeed, withTravel = true), TripSeed.LONDON_NAME, 0)
        openMap()
        compose.onNodeWithTag("day-map-attribution").performClick()
        assertEquals(listOf("https://www.openstreetmap.org/copyright"), links)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `Open in Maps opens the Google Maps link for the selected stop with the mode into it`() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        show(harness, TripSeed.LONDON_NAME, 0)
        openMap()
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val pins = DayMap.pins(dayMapPlans(harness.state, london, TripGallery.day(0)), TravelMode.WALK)
        // The first stop: the default mode.
        compose.onNodeWithTag("day-map-open").performClick()
        assertEquals(listOf(DayMap.googleMaps(pins[0].point, TravelMode.WALK)), opened)
        assertTrue(opened.single().startsWith("https://www.google.com/maps/dir/?api=1&destination=51."))
        assertTrue(opened.single().endsWith("&travelmode=walking"))
        // The third stop: the mode the second plan names for the leg to it.
        val rows = nodes("day-map-row-")
        compose.onNodeWithTag(tag(rows[2])!!).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-map-open").performClick()
        assertEquals(DayMap.googleMaps(pins[2].point, pins[2].modeIn), opened.last())
        assertEquals(2, opened.size)
    }

    @Test
    fun `the mode of a leg follows the earlier stop and the link says so`() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val lunch = harness.items.getValue(london.id).first { it.name == "Lunch at Dishoom" }
        harness.items =
            harness.items +
            (
                london.id to
                    harness.items.getValue(london.id).map {
                        if (it.id ==
                            lunch.id
                        ) {
                            it.copy(travelModeToNext = "transit")
                        } else {
                            it
                        }
                    }
            )
        show(harness, TripSeed.LONDON_NAME, 0)
        openMap()
        compose.onNodeWithTag(tag(nodes("day-map-row-")[2])!!).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-map-open").performClick()
        assertTrue(opened.single(), opened.single().endsWith("&travelmode=transit"))
    }

    @Test
    fun `today the card says next stop on the first unchecked stop after the last one started`() {
        // 12:00 on the day: the museum (10:30) has started, lunch (13:00) is next.
        val noon = Instant.parse("${TripGallery.day(0)}T12:00:00Z")
        show(TripHarness(TripGallery.travelSeed, withTravel = true), TripSeed.LONDON_NAME, 0, now = noon)
        openMap()
        card("Next stop").assertExists()
        card("Lunch at Dishoom").assertExists()
        assertTrue(isSelected(nodes("day-map-row-")[1]))
    }

    @Test
    fun `the selection goes back to the next stop when its pin goes`() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        show(harness, TripSeed.LONDON_NAME, 0)
        openMap()
        compose.onNodeWithTag(tag(nodes("day-map-row-")[1])!!).performClick()
        compose.waitForIdle()
        card("Stop 2 of 3").assertExists()
        // Crossing out the selected plan takes its pin away: the first stop is the next again.
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        harness.items =
            harness.items +
            (
                london.id to
                    harness.items.getValue(london.id).map {
                        if (it.name ==
                            "Lunch at Dishoom"
                        ) {
                            it.copy(crossedOutAt = TripGallery.NOW)
                        } else {
                            it
                        }
                    }
            )
        compose.waitForIdle()
        assertEquals(2, nodes("day-map-row-").size)
        card("Stop 1 of 2").assertExists()
        card("British Museum").assertExists()
    }

    @Test
    fun `when the plans change to no pins the map gives way to the empty state`() {
        val harness = TripHarness()
        show(harness, TripSeed.LONDON_NAME, 0)
        openMap()
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        harness.items =
            harness.items +
            (london.id to harness.items.getValue(london.id).map { if (it.place != null) it.copy(crossedOutAt = TripGallery.NOW) else it })
        compose.waitForIdle()
        compose.onNodeWithTag("day-map-empty").assertExists()
        compose.onNode(hasText("No places on this day")).assertExists()
        compose.onNode(hasText("Add a place to a plan to see it on the map.")).assertExists()
        assertFalse(has("day-map-view"))
        assertTrue(nodes("day-map-row-").isEmpty())
        // Done is still there.
        compose.onNodeWithTag("day-map-done").performClick()
        compose.waitForIdle()
        assertFalse(has("day-map-sheet"))
    }

    @Test
    fun `the map is described to TalkBack as a count of stops and its stops are the list`() {
        show(TripHarness(TripGallery.travelSeed, withTravel = true), TripSeed.LONDON_NAME, 0)
        openMap()
        assertEquals("Map of 3 stops", description(compose.onNodeWithTag("day-map-view").fetchSemanticsNode()))
        // Each row is one element: its words, a button, selected for the card's stop.
        val first = nodes("day-map-row-")[0]
        assertEquals(androidx.compose.ui.semantics.Role.Button, first.config.getOrNull(SemanticsProperties.Role))
        assertNull("The schematic isn't the fallback here", nodes("day-map-fallback").firstOrNull())
    }

    @Test
    fun `the fallback carries its footnote and keeps the pins`() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val routes = listOf(TripRoute.Day(london.id, TripGallery.day(0)))
        compose.setContent {
            TripFrame {
                CompositionLocalProvider(LocalDayMapRenderer provides RouteSchematic(fallback = true), LocalDayMapOpener provides opener) {
                    TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes)
                }
            }
        }
        openMap()
        compose.onNodeWithTag("day-map-fallback").assertIsDisplayed()
        compose.onNode(hasText("The map couldn't load. Your stops are listed below.")).assertIsDisplayed()
        assertEquals(3, nodes("day-map-pin-").size)
        assertEquals(3, nodes("day-map-row-").size)
    }

    @Test
    fun `the sheet uses the style the design names`() {
        // The one constant to change if the owner prefers another source.
        assertEquals("https://tiles.openfreemap.org/styles/liberty", DayMapStyle.URL)
    }
}

/** At accessibility text sizes the card stacks its button under the text and every stop stays reachable. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
class DayMapAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private fun open() {
        val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        compose.setContent {
            TripFrame {
                TripScreen(
                    harness.state,
                    harness.actions,
                    onBack = {},
                    initialRoutes = listOf(TripRoute.Day(london.id, TripGallery.day(0))),
                )
            }
        }
        compose.onNodeWithTag("day-map").performClick()
        compose.waitForIdle()
    }

    @Test
    fun testDayMapAtAccessibilityTextSize() {
        open()
        compose.onNodeWithTag("day-map-view").assertExists()
        compose.onNodeWithTag("day-map-open").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val rows =
            compose.onAllNodes(
                SemanticsMatcher("a stop row") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("day-map-row-") ==
                        true
                },
            )
        assertTrue(rows.fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `the card stacks its button under its text at large text`() {
        open()
        val text = compose.onNodeWithTag("day-map-card").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithTag("day-map-open").fetchSemanticsNode().boundsInRoot
        assertTrue("the button sits below the text: $button under $text", button.top >= text.bottom - 1f)
    }
}
