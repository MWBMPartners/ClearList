package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** The trip hub's Saved places on screen: five rows, Show All, what a tap opens, and nothing when there are none. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class SavedPlacesCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<Pair<UUID, UUID>>()
    private var ideas = 0

    private fun show(
        facts: TripHubFacts,
        addIdea: Boolean = true,
    ) = compose.setContent {
        TripFrame {
            CompositionLocalProvider(LocalHubAddIdea provides ({ ideas += 1 }).takeIf { addIdea }) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SavedPlacesCard(facts, rememberHubText(), TripHubTaps(openPlan = { list, item -> opened += list to item }))
                }
            }
        }
    }

    private fun tag(name: String) = compose.onNodeWithTag(name)

    @Test
    fun `five show, then all, and a row opens its item`() {
        show(SavedPlacesSample.facts)
        tag("trip-hub-place-Aqueduct walk").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(SavedPlacesSample.trip.id to UUID(2, 4)), opened)
        tag("trip-hub-place-Vineyard").assertDoesNotExist()
        tag("trip-hub-all-places").performScrollTo().performClick()
        compose.waitForIdle()
        tag("trip-hub-place-Vineyard").assertExists()
        tag("trip-hub-all-places").assertDoesNotExist()
        tag("trip-hub-add-idea").performScrollTo().performClick()
        assertEquals(1, ideas)
    }

    @Test
    fun `without an add bar there is no Add an Idea`() {
        show(SavedPlacesSample.facts, addIdea = false)
        tag("trip-hub-add-idea").assertDoesNotExist()
    }

    @Test
    fun `with no places the card isn't there`() {
        show(SavedPlacesSample.empty)
        tag("trip-hub-place-Gelato crawl").assertDoesNotExist()
        tag("trip-hub-add-idea").assertDoesNotExist()
    }
}
