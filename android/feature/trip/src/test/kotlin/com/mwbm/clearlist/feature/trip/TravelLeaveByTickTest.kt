package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * "Leave by" moves with the clock: the gap row reads "now" again each minute while the trip redraws around it (the screen
 * redraws whenever the trip's state changes; the ticker must go on and the answer follow the clock).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TravelLeaveByTickTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
    private val london get() = harness.lists.first { it.name == TripSeed.LONDON_NAME }

    private fun description(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun towerGap(): String? =
        compose
            .onAllNodes(
                SemanticsMatcher("the Tower gap") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("gap-") == true &&
                        description(it)?.contains("walking to Tower of London") == true
                },
            ).fetchSemanticsNodes()
            .firstOrNull()
            ?.let(::description)

    private fun waitForTower() {
        repeat(200) {
            if (towerGap()?.startsWith("45 minutes") == true) return
            compose.mainClock.advanceTimeBy(50)
        }
        assertNotNull("The Tower gap has its time", towerGap()?.takeIf { it.startsWith("45 minutes") })
    }

    /** The Tower leg's "leave by" is 14:15; one minute on from 14:14:30 it is past and the row says no more of it. */
    @Test
    fun `leave by ticks each minute while the trip redraws`() {
        harness.travelClock.ms = 6 * 3_600_000L + 14 * 60_000L + 30_000L // 08:00 + 6 h 14 min 30 s = 14:14:30
        compose.mainClock.autoAdvance = false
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
        compose.onNodeWithTag("trip-day").assertExists()
        waitForTower()
        assertEquals("45 minutes walking to Tower of London; leave by 14:15", towerGap())

        // The trip redraws (a setting changes) without the minute having moved.
        harness.shiftLater = !harness.shiftLater
        compose.mainClock.advanceTimeBy(10_000)
        harness.travelClock.ms += 10_000
        harness.shiftLater = !harness.shiftLater
        compose.mainClock.advanceTimeBy(10_000)
        harness.travelClock.ms += 10_000
        assertEquals("Still before 14:15", "45 minutes walking to Tower of London; leave by 14:15", towerGap())

        // The minute turns (14:15:10 on the clock, 30 s of waiting passed): the row has read the clock again.
        harness.shiftLater = !harness.shiftLater
        compose.mainClock.advanceTimeBy(40_000)
        harness.travelClock.ms += 40_000
        compose.mainClock.advanceTimeBy(60_000)
        harness.travelClock.ms += 60_000
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("45 minutes walking to Tower of London", towerGap())
    }
}
