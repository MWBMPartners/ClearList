package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS `ClearlistUITests.testEventSheetSavesADateRange` and `testEventSheetPicksASeededPlaceAndRemovesIt`
 * (ClearlistUITests.swift, after 3029dfd2): a fresh grocery list's Event sheet takes an End Date and shows the card's
 * range; Find on Map searches the canned places (no network), the pick shows with its address, is kept by Done and is
 * removed again. Done applies the form to the list as the repository would (`EventForm.changes`).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class EventPlaceScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var list: ClearList by mutableStateOf(Gallery.groceries.copy(listType = ListType.GROCERY))
    private val places = SeededWeather.places(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private val saved = mutableListOf<EventForm>()
    private var canFind by mutableStateOf(true)

    private fun show() {
        compose.setContent {
            val place by places.state.collectAsState()
            val actions =
                ListDetailActions(
                    saveEvent = { form ->
                        saved += form
                        form.changes(list)?.let {
                            list =
                                list.copy(eventDate = it.date, eventEndDate = it.end, eventPlace = it.place, place = it.structured)
                        }
                    },
                    placeQuery = places::setQuery,
                    resolvePlace = places::resolve,
                )
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) { ListDetailScreen(Gallery.state(list, Gallery.groceryItems).copy(placeSearch = place, canFindPlace = canFind), actions) }
            }
        }
    }

    private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun openEventSheet() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Add Event Details…") and hasAnyAncestor(isPopup())).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("When").fetchSemanticsNodes().isNotEmpty() }
        compose
            .onNode(hasText("Date & Time") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
            .performClick()
    }

    /** An event can span several days: the End Date toggle shows an Ends picker, and the card reads the range. */
    @Test
    fun testEventSheetSavesADateRange() {
        show()
        openEventSheet()
        val endToggle = compose.onNodeWithTag("event-end-toggle")
        endToggle.performScrollTo().assertIsDisplayed()
        assertTrue("Ends shows only with End Date on", !shows("event-ends"))
        endToggle.performClick()
        endToggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithTag("event-ends").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(5_000) { shows("event-card") }
        // A grocery list's end waits three hours after the 7 pm start.
        val form = saved.single()
        assertEquals(true, form.hasEnd)
        assertEquals(form.date.plusSeconds(3 * 3_600), form.end)
        compose.onNodeWithTag("event-card").assertTextContains("–", substring = true)
    }

    /** Find on Map: a suggestion (canned, no network) becomes the structured place, shown with its address, kept by Done, and removable. */
    @Test
    fun testEventSheetPicksASeededPlaceAndRemovesIt() {
        show()
        openEventSheet()
        compose.onNodeWithTag("event-place-search").performScrollTo().performClick()
        compose.waitUntil(5_000) { shows("place-search-field") }
        compose.onNodeWithText("Find a Place").assertIsDisplayed()
        // The field has focus on open (design section 5), so typing can start at once.
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("place-search-field").assertIsFocused() }.isSuccess }
        compose.onNodeWithTag("place-search-field").performTextInput("Sagr")
        compose.waitUntil(10_000) { shows("place-result-0") }
        compose.onNodeWithTag("place-result-0").assertTextContains("Sagrada Família", substring = true)
        compose.onNodeWithTag("place-result-0").performClick()

        compose.waitUntil(10_000) { shows("event-place") }
        val row = compose.onNodeWithTag("event-place").fetchSemanticsNode()
        val read =
            row.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString()
        assertTrue(read, "Sagrada Família" in read && "Barcelona" in read)
        assertTrue("The text field gives way to the picked place", !shows("event-place-field"))
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(5_000) { shows("event-card") }
        compose.onNodeWithTag("event-card").assertTextContains("Sagrada Família", substring = true)
        // The `places` answer carries no Maps ID, which Apple's MapKit gives.
        assertEquals(SeededWeather.sagrada.copy(appleMapsId = null), list.place)

        // Reopen: the place is still structured; Remove Place brings back the text field.
        compose.onNodeWithTag("event-card").performClick()
        compose.waitUntil(5_000) { shows("event-place") }
        compose.onNodeWithTag("event-place-remove").performScrollTo().performClick()
        compose.waitUntil(5_000) { shows("event-place-field") }
        assertTrue(shows("event-place-search"))
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(5_000) { !shows("event-card") || list.place == null }
        assertNull(list.place)
        assertNull(list.eventPlace)
    }

    /** The picked place's row opens Find a Place, so it is disabled while place search isn't offered (signed out, gate closed). */
    @Test
    fun testPickedPlaceRowIsDisabledWhilePlaceSearchIsNotOffered() {
        list =
            list.copy(eventDate = Gallery.NOW.plusSeconds(86_400), eventPlace = SeededWeather.sagrada.name, place = SeededWeather.sagrada)
        canFind = false
        show()
        compose.onNodeWithTag("event-card").performClick()
        compose.waitUntil(5_000) { shows("event-place") }
        compose.onNodeWithTag("event-place").assertIsNotEnabled()
        canFind = true
        compose.waitForIdle()
        compose.onNodeWithTag("event-place").assertIsEnabled()
    }
}
