package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS `WeatherUITests` (ClearlistUITests/WeatherUITests.swift): the weather strip, its attribution and the day
 * sheet on the gallery's London trip (the seeds' canned weather, no network), in British English and 24-hour time as the
 * iOS captures are. The Settings test is in `:feature:settings` (`TemperatureSettingsTest`).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class WeatherScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var state: ListDetailState by mutableStateOf(Gallery.state(SeededWeather.trip(), Gallery.lomlItems))
    private val store = SeededWeather.store()
    private val opened = mutableListOf<String>()

    private val actions
        get() =
            ListDetailActions(
                weatherHours = { request, date -> store.hours(request, date) },
                openLink = { opened += it },
            )

    private fun launch(
        store: com.mwbm.clearlist.core.data.WeatherStore = this.store,
        fahrenheit: Boolean = false,
    ) {
        val list = SeededWeather.trip()
        state = Gallery.state(list, Gallery.lomlItems).copy(weather = SeededWeather.ui(store, list, fahrenheit))
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) { ListDetailScreen(state, actions) }
            }
        }
    }

    private fun tagStartsWith(prefix: String) =
        SemanticsMatcher("tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

    private val dayChips get() = compose.onAllNodes(tagStartsWith("weather-day-") and !tagStartsWith("weather-day-sheet"))

    private fun label(node: androidx.compose.ui.semantics.SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.ContentDescription)
            .orEmpty()
            .joinToString()

    private fun chipLabels(): List<String> = dayChips.fetchSemanticsNodes().map(::label)

    /** The strip says when a forecast that is no longer fresh was fetched (M9b T7a): "Updated 14:05" beside the attribution, and in its label. */
    @Test
    fun testStripSaysWhenAStaleForecastWasFetched() {
        val list = SeededWeather.trip()
        val fresh = SeededWeather.ui(store, list)
        val fetched = Gallery.NOW.minusSeconds(3 * 3_600) // 06:41 in London on the gallery's morning (BST ended on 25 October).
        state =
            Gallery.state(list, Gallery.lomlItems).copy(
                weather =
                    WeatherUi(
                        fresh.request,
                        fresh.placeName,
                        fresh.forecast,
                        fresh.today,
                        fresh.lightMark,
                        fresh.darkMark,
                        fresh.fahrenheit,
                        updated = fetched,
                    ),
            )
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) { ListDetailScreen(state, actions) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(tagStartsWith("weather-strip")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("Weather for London, updated 06:41", label(compose.onNodeWithTag("weather-strip").fetchSemanticsNode()))
        compose.onNodeWithTag("weather-updated").assertIsDisplayed()
        compose.onNodeWithText("Updated 06:41").assertIsDisplayed()
        // Not stale: no label.
        state = state.copy(weather = fresh)
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(tagStartsWith("weather-updated")).fetchSemanticsNodes().size)
        assertEquals("Weather for London", label(compose.onNodeWithTag("weather-strip").fetchSemanticsNode()))
    }

    /** 8 forecast days, then 8 typical ones with a badge; Apple's mark and legal link sit under the strip. */
    @Test
    fun testWeatherStripShowsSeededDaysTypicalBadgeAndAttribution() {
        launch()
        compose.waitUntil(5_000) { compose.onAllNodes(tagStartsWith("weather-strip")).fetchSemanticsNodes().isNotEmpty() }
        val strip = compose.onNodeWithTag("weather-strip").fetchSemanticsNode()
        assertEquals("Weather for London", label(strip))
        val labels = chipLabels()
        assertEquals("One chip per day of the trip", 16, labels.size)
        assertEquals("Days beyond the 10-day forecast are typical", 8, labels.count { "typical for this time of year" in it })
        assertTrue(labels.first(), "typical" !in labels.first())
        assertTrue(labels.first(), Regex(""", high \d+°, low \d+°""").containsMatchIn(labels.first()))
        assertEquals("Apple Weather. Other data sources", label(compose.onNodeWithTag("weather-attribution").fetchSemanticsNode()))
        // The badge on a typical day is drawn too.
        assertEquals(8, compose.onAllNodesWithText("Typical", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("weather-strip").performTouchInput {
            swipeLeft()
            swipeLeft()
        }
        compose.onNodeWithTag("weather-attribution").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.onNodeWithTag("weather-attribution").performClick()
        assertEquals(listOf("https://weatherkit.apple.com/legal-attribution.html"), opened)
    }

    /** The temperature setting reaches the chips: Fahrenheit reads the same forecast as 57-64°. */
    @Test
    fun testWeatherChipsFollowTheTemperatureSetting() {
        launch(fahrenheit = true)
        compose.waitUntil(5_000) { chipLabels().isNotEmpty() }
        val first = chipLabels().first()
        assertTrue(first, Regex("""high (5[7-9]|6[0-4])°""").containsMatchIn(first))
    }

    /** A service that isn't set up (503) leaves no strip, no placeholder and no error. */
    @Test
    fun testUnconfiguredWeatherHidesTheStrip() {
        launch(SeededWeather.store(unconfigured = true))
        compose.onNodeWithTag("event-card").assertIsDisplayed()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(tagStartsWith("weather-strip")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(tagStartsWith("weather-attribution")).fetchSemanticsNodes().isEmpty())
    }

    /** A forecast day opens its hours; a typical day explains where its numbers come from. */
    @Test
    fun testWeatherDayOpensDetail() {
        launch()
        compose.waitUntil(5_000) { chipLabels().isNotEmpty() }
        val first = dayChips[0]
        first.performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(tagStartsWith("weather-day-sheet")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Hourly").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodes(tagStartsWith("weather-hour-09")).fetchSemanticsNodes().isNotEmpty() }
        val nine = label(compose.onNodeWithTag("weather-hour-09").fetchSemanticsNode())
        assertTrue(nine, nine.startsWith("09:00, "))
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(tagStartsWith("weather-day-sheet")).fetchSemanticsNodes().isEmpty() }

        val count = chipLabels().size
        val typical = dayChips[count - 1]
        assertTrue(label(typical.fetchSemanticsNode()).contains("typical for this time of year"))
        typical.performScrollTo().performClick()
        compose
            .onNodeWithText("Typical for this time of year, from the same dates in the last 3 years.")
            .assertIsDisplayed()
        assertTrue("Typical days have no hours", compose.onAllNodesWithText("Hourly").fetchSemanticsNodes().isEmpty())
        assertEquals(
            "show the day's weather",
            dayChips[0]
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label,
        )
    }

    @Test
    fun `the weather detail says last year for one sample`() {
        val resources =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
                .resources
        assertEquals("Typical for this time of year, from the same dates last year.", typicalDetail(resources, 1))
        assertEquals("Typical for this time of year, from the same dates in the last 3 years.", typicalDetail(resources, 3))
    }
}
