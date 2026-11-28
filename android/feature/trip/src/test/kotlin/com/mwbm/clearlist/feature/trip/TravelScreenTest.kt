package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS TravelUITests (ClearlistUITests/TravelUITests.swift, same names) on the seeded "Spring tour" with places on more
 * plans, a stub ETA source (walk 1.34 m/s, drive 6.7 m/s + 2 min) and the trip's clock at 08:00 on its first day ([TravelStub]).
 * The screens are drawn over [TripHarness]; no network.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TravelScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
    private val london get() = harness.lists.first { it.name == TripSeed.LONDON_NAME }

    private fun show(routes: List<TripRoute> = emptyList()) {
        compose.setContent { TripFrame { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) } }
    }

    private fun description(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun tag(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.TestTag)

    /** A gap row's button whose spoken label contains [text] (iOS `gap(app, text)`), or null. */
    private fun gapNode(text: String): SemanticsNode? =
        compose
            .onAllNodes(
                SemanticsMatcher("a gap row saying $text") {
                    tag(it)?.startsWith("gap-") == true &&
                        description(it)?.contains(text) == true
                },
            ).fetchSemanticsNodes()
            .firstOrNull()

    private fun gap(text: String): SemanticsNode {
        compose.waitUntil(WAIT_MILLIS) { gapNode(text) != null }
        return checkNotNull(gapNode(text))
    }

    private fun openDay(offset: Int) {
        show(listOf(TripRoute.Day(london.id, TripGallery.day(offset))))
        compose.onNodeWithTag("trip-day").assertExists()
    }

    /** Between two plans with places: the time and "leave by"; the menu changes the mode and the time follows. */
    @Test
    fun testGapRowShowsTravelTimeAndLeaveByAndChangesMode() {
        openDay(0)
        val toLunch = gap("walking to Lunch at Dishoom")
        assertEquals("10 minutes walking to Lunch at Dishoom; leave by 12:50", description(toLunch))
        val toTower = gap("walking to Tower of London")
        assertEquals("45 minutes walking to Tower of London; leave by 14:15", description(toTower))

        val id = tag(toTower)!!.removePrefix("gap-")
        compose.onNodeWithTag("gap-$id").performClick()
        compose.onNodeWithTag("gap-apple-$id").assertExists()
        compose.onNodeWithTag("gap-google-$id").assertExists()
        compose.onNodeWithTag("gap-mode-$id-drive").performClick()
        compose.waitForIdle()
        assertEquals("11 minutes driving to Tower of London; leave by 14:49", description(gap("driving to Tower of London")))
        assertTrue("The other gap keeps its mode", gapNode("walking to Lunch at Dishoom") != null)
    }

    /** Too little time: an amber "late"; a faster mode makes it fit. */
    @Test
    fun testLateWarningAndAFasterMode() {
        openDay(1)
        val late = gap("walking to West End show")
        assertEquals("37 minutes walking to West End show; 7 minutes late", description(late))
        val id = tag(late)!!.removePrefix("gap-")
        compose.onNodeWithTag("gap-$id").performClick()
        compose.onNodeWithTag("gap-mode-$id-drive").performClick()
        compose.waitForIdle()
        assertEquals("10 minutes driving to West End show; leave by 19:20", description(gap("driving to West End show")))
    }

    /** The stop agenda has the same rows, across the crossed-out picnic too. */
    @Test
    fun testStopAgendaShowsGapRows() {
        show()
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        gap("walking to Lunch at Dishoom")
        // The agenda is a long list: scroll to the row under the picnic.
        compose
            .onNode(hasScrollToNodeAction())
            .performScrollToNode(SemanticsMatcher("the Tower gap") { description(it)?.contains("walking to Tower of London") == true })
        assertTrue("Across the crossed-out picnic, as on the Day screen", gapNode("walking to Tower of London") != null)
    }

    /** The Day screen skips a crossed-out plan: lunch to the Tower is still one gap, and nothing is drawn to or from the picnic. */
    @Test
    fun testGapJoinsTheTwoPlansAroundACrossedOutOne() {
        openDay(0)
        gap("walking to Tower of London")
        assertTrue(gapNode("Hyde Park picnic") == null)
        assertTrue(gapNode("walking to Lunch at Dishoom") != null)
    }

    /** One `eta` call per origin and mode: the rows of the page on screen ask, nothing else does (no fetching ahead). */
    @Test
    fun theDayPageAsksOnlyForItsOwnGaps() {
        openDay(0)
        gap("walking to Tower of London")
        // Day 1's dinner-to-show gap is on the next page, which isn't composed or asked for.
        assertEquals("museum to lunch, lunch to the Tower: two origins, one call each", 2, harness.travelCalls)
        assertTrue(gapNode("West End show") == null)
    }

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
