package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS `ItineraryFirstUITests` (ClearlistUITests/ItineraryFirstUITests.swift, same names; F4 §5) on the seeded "Spring tour":
 * Now and next with Directions on the stop a trip under way opens on, and an empty day's ideas one tap from it. The clock is 05:21 in
 * London (TripFrame), so the British Museum at 10:30 is next, as at iOS's 08:00. Directions is checked against the opener, which only
 * records, so nothing leaves the test.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ItineraryFirstScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<String>()
    private val opener = DayMapOpener({ opened += it }, {})

    private fun show(harness: TripHarness) {
        compose.setContent {
            TripFrame {
                CompositionLocalProvider(LocalDayMapOpener provides opener) {
                    TripScreen(harness.state, harness.actions, onBack = {})
                }
            }
        }
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun label(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

    private fun tagStartsWith(prefix: String) =
        SemanticsMatcher("testTag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

    /**
     * F4 §1-2: a trip under way opens on today's stop (F2 §2.2), whose today starts with Now and next. The British Museum is next and has
     * a place, so Directions opens Google Maps there from where you are, walking (the first leg takes the default).
     */
    @Test
    fun testATripUnderWayShowsNowNextAndDirectionsOnItsStop() {
        show(TripHarness(TripSeed.build(TripGallery.TODAY, TripGallery.NOW, firstDayOffset = TripSeed.TODAY_OFFSET)))
        compose.onNodeWithTag("stop-agenda").assertExists()
        compose.onNodeWithTag("day-now-next").assertIsDisplayed()
        compose.onNode(hasText("Next · British Museum", substring = true)).assertExists()
        compose.onNodeWithTag("now-next-directions").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNode(hasContentDescription("Directions to British Museum")).assertExists()

        compose.onNodeWithTag("now-next-directions").performClick()
        assertEquals(listOf("https://www.google.com/maps/dir/?api=1&destination=51.519400,-0.127000&travelmode=walking"), opened)

        // Another day has no card.
        compose.onNodeWithTag("day-chip-${TripSeed.day(TripGallery.TODAY, 1, TripSeed.TODAY_OFFSET)}").performClick()
        compose.waitForIdle()
        assertFalse("Only today shows Now and next", has("day-now-next"))
    }

    /** F4 §3: London's third day is empty (no travel seed), so it offers the stop's two ideas; one tap plans one there. */
    @Test
    fun testAnEmptyDayOffersItsIdeasInOneTap() {
        val harness = TripHarness()
        show(harness)
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        val empty = TripGallery.day(2)
        compose.onNodeWithTag("day-chip-$empty").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-empty-$empty").assertExists()
        compose.onNodeWithTag("day-ideas-$empty").assertExists()
        compose.onAllNodes(tagStartsWith("day-idea-$empty-")).assertCountEquals(2)
        val thames = harness.items.getValue(london.id).first { it.name == "Thames walk" }
        val chip = "day-idea-$empty-${thames.id.toString().lowercase()}"
        assertTrue(label(chip)!!.startsWith("Plan Thames walk on "))
        compose.onNodeWithTag(chip).assertHeightIsAtLeast(44.dp)

        compose.onNodeWithTag(chip).performClick()
        compose.waitForIdle()
        assertFalse("The day is no longer empty", has("day-empty-$empty"))
        assertFalse("A day with a plan offers no chips", has("day-ideas-$empty"))
        compose.onNodeWithTag("plan-${thames.id.toString().lowercase()}").assertExists()
        assertEquals("and no longer an idea", "Ideas, 1", label("day-chip-ideas"))
    }
}
