package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * About ▸ Credits (iOS `creditsView`, ViewsSettingsView.swift:863-889) and the licences Android shows with it, over a
 * stand-in for the app's assets: the typefaces' and Material Symbols' texts, and a Licensee report (the app's own is
 * checked in `:app`'s OpenSourceNoticesTest).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class CreditsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val opened = mutableListOf<String>()
    private val temperatures = mutableListOf<String>()
    private val actions =
        SettingsActions(openLink = { opened += it }, setTemperatureUnit = { temperatures += it.raw })

    private fun show(page: SettingsPage = SettingsPage.MAIN) {
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            CompositionLocalProvider(LocalCreditsAssets provides CreditsSamples.ASSETS) {
                SettingsFrame(SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false), actions, page = page)
            }
        }
    }

    private fun heading(title: String) = compose.onNode(hasText(title) and isHeading())

    /** The pages read their assets off the main thread: waits for [matcher] to show. */
    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun back() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
    }

    /**
     * Port of iOS `WeatherUITests.testSettingsHasTemperatureAndTheTimeZoneCredit` (picker `temperature-unit`, credit
     * `credits-timezone`; ViewsSettingsView.swift:730-735, :894-896) and `WeatherViewTests.theTimeZoneCreditNamesOpenStreetMapAndItsLicence`.
     */
    @Test
    fun testSettingsHasTemperatureAndTheTimeZoneCredit() {
        show()
        val picker = compose.onNodeWithTag("temperature-unit").performScrollTo()
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Temperature")))
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Automatic"))
        picker.performClick()
        for (name in listOf("Automatic", "Celsius (°C)", "Fahrenheit (°F)")) compose.onNodeWithText(name).assertExists()
        compose.onNodeWithText("Fahrenheit (°F)").performClick()
        assertEquals(listOf("fahrenheit"), temperatures)

        compose.onNodeWithText("Credits").performScrollTo().performClick()
        compose.waitForIdle()
        val credit = "Time-zone data © OpenStreetMap contributors (ODbL)"
        compose.onNodeWithTag("credits-timezone").assertExists()
        compose.onNodeWithText(credit).assertIsDisplayed()
        compose.onNodeWithText("Weather by Apple Weather.").assertIsDisplayed()
    }

    /** The Day map (M9a): OpenStreetMap's data and OpenFreeMap's tiles are credited, below the licences. */
    @Test
    fun `Credits names the map data and tiles the Day map draws`() {
        show()
        compose.onNodeWithText("Credits").performScrollTo().performClick()
        compose.waitForIdle()
        val credit = "Map data © OpenStreetMap contributors (ODbL); map tiles by OpenFreeMap © OpenMapTiles."
        compose.onNodeWithTag("credits-map-data").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(credit).assertIsDisplayed()
        // Not one of the page's first screen, which the screenshots pin: it follows the Licenses section.
        compose.onNodeWithText("Open-Source Libraries").assertExists()
    }

    @Test
    fun `About's Credits pushes Credits, in Android's words where iOS names Apple's frameworks`() {
        show()
        compose.onNodeWithText("Credits").performScrollTo().performClick()
        compose.waitForIdle()
        heading("Credits").assertIsDisplayed()
        for (
        line in
        listOf(
            "Clearlist is built with Jetpack Compose and Room.",
            "Icons from Material Symbols by Google, under the Apache License 2.0.",
            "OCR powered by ML Kit text recognition.",
            // iOS's "Voice input powered by Apple Speech framework.": the add bar's mic (M12l).
            "Voice input powered by Android speech recognition.",
            // iOS's "Live Activities powered by ActivityKit.": the ongoing shopping notification (M10c).
            "Live Updates powered by Android's ongoing notifications.",
            // iOS's, word for word.
            "IBM Plex Sans and IBM Plex Mono by IBM (Ledger).",
            "Figtree by Erik Kennedy (Tint).",
            "DM Sans by Colophon Foundry (Soft).",
            "Manrope by Mikhail Sharanda and JetBrains Mono by JetBrains (Compact).",
            "All under the SIL Open Font License 1.1, included with the app.",
        )
        ) {
            compose.onNodeWithText(line).performScrollTo().assertIsDisplayed()
        }
        heading("Typefaces").assertExists()
        heading("Licenses").assertExists()
        compose.onNodeWithText("SF Symbols", substring = true).assertDoesNotExist()
        compose.onNodeWithText("ActivityKit", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Apple Speech", substring = true).assertDoesNotExist()
        back()
        heading("Settings").assertIsDisplayed()
    }

    @Test
    fun `each typeface's row opens its SIL Open Font License, and Material Symbols' its Apache License`() {
        show(SettingsPage.CREDITS)
        for (bundled in CreditsLicense.BUNDLED) {
            compose.onNodeWithText(bundled.title).performScrollTo().performClick()
            compose.waitForIdle()
            heading(bundled.title).assertIsDisplayed()
            await(hasText(CreditsSamples.ASSETS.read(bundled.path)!!.trimEnd()))
            back()
            heading("Credits").assertIsDisplayed()
        }
    }

    @Test
    fun `Open-Source Libraries lists the report's libraries with their versions and licences`() {
        show(SettingsPage.CREDITS)
        compose.onNodeWithText("Open-Source Libraries").performScrollTo().performClick()
        compose.waitForIdle()
        heading("Open-Source Libraries").assertIsDisplayed()
        await(hasTestTag(libraryTag("androidx.activity:activity")))
        compose.onNodeWithTag(libraryTag("androidx.activity:activity")).assert(
            hasText("Activity") and hasText("1.13.0 · Apache License 2.0"),
        )
        compose.onNodeWithTag(libraryTag("com.google.firebase:firebase-messaging")).assert(hasText("firebase-messaging"))
        compose.onNodeWithTag(libraryTag("com.google.mlkit:text-recognition")).assert(hasText("16.0.1 · ML Kit Terms of Service"))
    }

    @Test
    fun `a library's page shows its coordinates, its licences and their texts, and opens terms named by address`() {
        show(SettingsPage.LIBRARIES)
        await(hasTestTag(libraryTag("androidx.camera:camera-core")))
        compose.onNodeWithTag(libraryTag("androidx.camera:camera-core")).performScrollTo().performClick()
        compose.waitForIdle()
        heading("Camera Core").assertIsDisplayed()
        compose.onNodeWithText("androidx.camera:camera-core").assertIsDisplayed()
        compose.onNodeWithText("1.6.2").assertIsDisplayed()
        // libyuv's notice, then the Apache License's text.
        await(hasText(CreditsSamples.LIBYUV))
        compose.onNodeWithText(CreditsSamples.APACHE).assertExists()
        compose.onNodeWithText("Apache License 2.0").performClick()
        assertEquals(listOf("https://www.apache.org/licenses/LICENSE-2.0"), opened)
        // Back comes to the list it came from.
        back()
        heading("Open-Source Libraries").assertIsDisplayed()

        compose.onNodeWithTag(libraryTag("com.google.mlkit:text-recognition")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ML Kit Terms of Service").performClick()
        assertEquals("https://developers.google.com/ml-kit/terms", opened.last())
    }

    @Test
    fun `system Back leaves one page at a time`() {
        show(SettingsPage.LIBRARIES)
        await(hasTestTag(libraryTag("androidx.activity:activity")))
        compose.onNodeWithTag(libraryTag("androidx.activity:activity")).performClick()
        compose.waitForIdle()
        heading("Activity").assertIsDisplayed()
        for (expected in listOf("Open-Source Libraries", "Credits", "Settings")) {
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            heading(expected).assertIsDisplayed()
        }
    }
}
