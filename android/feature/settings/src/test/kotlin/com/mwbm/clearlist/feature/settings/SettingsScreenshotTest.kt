package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.platform.NotificationAccess
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings in each style, light and dark, beside docs/ios-reference/settings/ (tools/capture_ios_settings.sh): the
 * sheet as it opens (settings-0), at the foot of the form (settings-4, the last iOS page), with AI & Automation on
 * (settings-ai), Shared List Alerts (settings-alerts, tools/ios_gallery_alerts.patch), and the Currency picker
 * (currency). Written to src/test/screenshots/settings/; `check` compares them
 * pixel for pixel. iOS shows sections Android draws only once their tasks land (Learned Shopping Routes, Receipt AI,
 * Data, Credits…), so the pages below the Appearance section don't line up row for row.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SettingsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun capture(name: String) = compose.captureRoot("src/test/screenshots/settings/$name-${style.raw}-$mode.png")

    @Test
    fun opened() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.opened(style, dark)) }
        capture("settings")
    }

    /**
     * iOS `settings-alerts-<style>-<mode>.png` (tools/ios_gallery_alerts.patch): Shared List Alerts under Account,
     * notifications not asked for yet ("Turn On Notifications"), "Items given to me" on, "Items others collect" off.
     */
    @Test
    fun alerts() {
        compose.showSettings(style, dark) {
            SettingsFrame(SettingsSamples.alerts(style, dark), notificationAccess = NotificationAccess.NOT_ASKED)
        }
        capture("settings-alerts")
    }

    @Test
    fun foot() {
        val scroll = ScrollState(0)
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.opened(style, dark), scroll = scroll) }
        compose.runOnIdle { runBlocking { scroll.scrollTo(scroll.maxValue) } }
        compose.waitForIdle()
        capture("settings-foot")
    }

    @Test
    fun aiOn() {
        val scroll = ScrollState(0)
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.aiOn(style, dark), scroll = scroll) }
        // The AI & Automation header near the top, as the iOS capture has it.
        val header =
            compose
                .onNodeWithText("AI & Automation", useUnmergedTree = true)
                .fetchSemanticsNode()
                .positionInRoot.y
        compose.runOnIdle { runBlocking { scroll.scrollBy(header - AI_HEADER_TOP * density()) } }
        compose.waitForIdle()
        capture("settings-ai")
    }

    @Test
    fun currency() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.opened(style, dark), page = SettingsPage.CURRENCY) }
        capture("currency")
    }

    private fun density(): Float =
        compose
            .onRoot()
            .fetchSemanticsNode()
            .layoutInfo.density.density

    companion object {
        /** Where iOS's capture has the AI & Automation header's top, in points from the top of the screen. */
        private const val AI_HEADER_TOP = 160f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * Settings' other states in each style (light): signed in (no iOS reference: the gallery has no account), the
 * Currency picker scrolled to All Currencies (currency-all), a search for "yen" (currency-search, where iOS also shows
 * its keyboard), and the Default List Type menu open (settings-type).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SettingsStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) = compose.captureRoot("src/test/screenshots/settings/$name-${style.raw}-light.png")

    @Test
    fun signedIn() {
        compose.showSettings(style, dark = false) { SettingsFrame(SettingsSamples.signedIn(style, dark = false)) }
        capture("settings-signed-in")
    }

    @Test
    fun allCurrencies() {
        val list = LazyListState()
        compose.showSettings(style, dark = false) {
            SettingsFrame(SettingsSamples.opened(style, dark = false), page = SettingsPage.CURRENCY, currencyList = list)
        }
        // South African Rand, the last common currency, at the top, as iOS's one swipe leaves it.
        compose.runOnIdle { runBlocking { list.scrollToItem(13) } }
        compose.waitForIdle()
        capture("currency-all")
    }

    @Test
    fun search() {
        compose.showSettings(style, dark = false) {
            SettingsFrame(SettingsSamples.opened(style, dark = false), page = SettingsPage.CURRENCY, query = "yen")
        }
        capture("currency-search")
    }

    /** The Default List Type menu open over the form, as iOS's settings-type capture has it (a window of its own). */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    fun listTypeMenu() {
        val scroll = ScrollState(0)
        compose.showSettings(style, dark = false) { SettingsFrame(SettingsSamples.opened(style, dark = false), scroll = scroll) }
        val picker =
            compose
                .onNodeWithContentDescription("Default List Type")
                .fetchSemanticsNode()
                .positionInRoot.y
        compose.runOnIdle { runBlocking { scroll.scrollBy(picker - LIST_TYPE_TOP * density()) } }
        compose.waitForIdle()
        // Opened as TalkBack opens it, without a touch: a tap's ripple would still be fading, differently each run.
        compose.onNodeWithContentDescription("Default List Type").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/settings/settings-type-${style.raw}-light.png")
    }

    private fun density(): Float =
        compose
            .onRoot()
            .fetchSemanticsNode()
            .layoutInfo.density.density

    companion object {
        /** Where iOS's settings-type capture has the Default List Type row's top, in points from the top of the screen. */
        private const val LIST_TYPE_TOP = 430f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}
