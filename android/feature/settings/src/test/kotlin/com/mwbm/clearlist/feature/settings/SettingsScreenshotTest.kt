package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
 * (settings-ai), Shared List Alerts (settings-alerts, tools/ios_gallery_alerts.patch), learned routes and the Data
 * section with something in them (settings-routes and settings-data), Receipt AI with the month's scans and a saved key
 * (settings-receiptai; both from tools/ios_gallery_settings_data.patch), and the
 * Currency picker (currency). Written to src/test/screenshots/settings/; `check` compares them pixel for pixel. iOS
 * shows rows Android draws only once their tasks land (Features ▸ Store Locations…), and
 * Data's iCloud Sync, which Android has no counterpart for, so some pages don't line up row for row.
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
     * notifications not asked for yet ("Turn On Notifications"), "Items Given to Me" on, "Items Others Collect" off.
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

    /**
     * Lists with its new Cross Out With row and the footer under it (M2; no iOS capture of it: iOS's pages don't scroll to
     * it, so the header sits where Travel's does).
     */
    @Test
    fun lists() {
        scrolledTo("Lists", TRAVEL_HEADER_TOP, SettingsSamples.opened(style, dark))
        capture("settings-lists")
    }

    /**
     * Travel with Leave Reminders on and notifications refused for Clearlist, so the footnote shows under the toggle (M9a §2.6; iOS
     * ViewsSettingsView.swift:764-770, no iOS capture of it): the header where `settings-travel` has it.
     */
    @Test
    fun leaveRemindersOff() {
        scrolledTo("Travel", TRAVEL_HEADER_TOP, SettingsSamples.opened(style, dark), leaveRemindersRefused = true)
        capture("settings-leave-reminders-off")
    }

    /** iOS `settings-routes-*`: the Learned Shopping Routes header where the iOS capture has it. */
    @Test
    fun routes() {
        scrolledTo("Learned Shopping Routes", ROUTES_HEADER_TOP, SettingsSamples.withData(style, dark))
        capture("settings-routes")
    }

    /** iOS `settings-1-*` (one swipe up): no learned route yet, so the hint, where iOS's page has the header. */
    @Test
    fun routesEmpty() {
        scrolledTo("Learned Shopping Routes", EMPTY_ROUTES_HEADER_TOP, SettingsSamples.opened(style, dark))
        capture("settings-routes-empty")
    }

    /** iOS `settings-receiptai-*`: the month's AI scans, the saved key masked, and "Active". */
    @Test
    fun receiptAi() {
        scrolledTo("Receipt AI", RECEIPT_AI_HEADER_TOP, SettingsSamples.receiptAi(style, dark))
        capture("settings-receiptai")
    }

    /** Receipt AI with "Forget AI Scan Choice" (new, OWNER REVIEW; no iOS capture of it): the notice was continued. */
    @Test
    fun receiptAiForget() {
        val state = SettingsSamples.receiptAi(style, dark)
        scrolledTo("Receipt AI", RECEIPT_AI_HEADER_TOP, state.copy(receiptAi = state.receiptAi.copy(aiChoiceRemembered = true)))
        capture("settings-receiptai-forget")
    }

    /** iOS `settings-data-*`: "12 records" and "5 lists" (and iOS's iCloud Sync, which Android doesn't show). */
    @Test
    fun data() {
        scrolledTo("Data", DATA_HEADER_TOP, SettingsSamples.withData(style, dark))
        capture("settings-data")
    }

    /** iOS `settings-travel-*`: Travel with the calendar readable, so Scan Calendar Now is on. */
    @Test
    fun travel() {
        scrolledTo("Travel", TRAVEL_HEADER_TOP, SettingsSamples.opened(style, dark), calendarAccess = true)
        capture("settings-travel")
    }

    /** iOS `settings-travel-scan-*`: "Calendar Scan Complete" over it, one trip found (Material's alert, a window of its own). */
    @Test
    fun travelScan() {
        val opened = SettingsSamples.opened(style, dark)
        var state by mutableStateOf(opened)
        val scroll = ScrollState(0)
        compose.showSettings(style, dark) { SettingsFrame(state, scroll = scroll, calendarAccess = true) }
        val header =
            compose
                .onNode(hasText("Travel") and isHeading())
                .fetchSemanticsNode()
                .positionInRoot.y
        val density = density()
        compose.runOnIdle { runBlocking { scroll.scrollBy(header - TRAVEL_HEADER_TOP * density) } }
        // The alert comes up once the page is where iOS's is: it's a window of its own.
        state = opened.copy(travelScanFound = 1)
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/settings/settings-travel-scan-${style.raw}-$mode.png")
    }

    /** Settings showing [state], scrolled so the header [title]'s text starts [top] points below the screen's top. */
    private fun scrolledTo(
        title: String,
        top: Float,
        state: SettingsState,
        calendarAccess: Boolean = false,
        leaveRemindersRefused: Boolean = false,
    ) {
        val scroll = ScrollState(0)
        compose.showSettings(style, dark) {
            SettingsFrame(state, scroll = scroll, calendarAccess = calendarAccess, leaveRemindersRefused = leaveRemindersRefused)
        }
        val header =
            compose
                .onNode(hasText(title) and isHeading())
                .fetchSemanticsNode()
                .positionInRoot.y
        compose.runOnIdle { runBlocking { scroll.scrollBy(header - top * density()) } }
        compose.waitForIdle()
    }

    @Test
    fun currency() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.opened(style, dark), page = SettingsPage.CURRENCY) }
        capture("currency")
    }

    /** iOS `settings-credits-*`: About ▸ Credits pushed (Android's Licenses section below iOS's two). */
    @Test
    fun credits() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.opened(style, dark), page = SettingsPage.CREDITS) }
        capture("settings-credits")
    }

    private fun density(): Float =
        compose
            .onRoot()
            .fetchSemanticsNode()
            .layoutInfo.density.density

    companion object {
        /** Where iOS's capture has the AI & Automation header's top, in points from the top of the screen. */
        private const val AI_HEADER_TOP = 160f

        /** Where settings-routes has Learned Shopping Routes' header, and settings-data the Data header. */
        private const val ROUTES_HEADER_TOP = 422.5f
        private const val EMPTY_ROUTES_HEADER_TOP = 314f
        private const val DATA_HEADER_TOP = 428.5f

        /** settings-travel-*: the Travel header 6 px lower than the routes' in iOS's 1000 px captures. */
        private const val TRAVEL_HEADER_TOP = 428f
        private const val RECEIPT_AI_HEADER_TOP = 313f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * Settings' other states in each style (light): signed in (no iOS reference: the gallery has no account), the
 * Currency picker scrolled to All Currencies (currency-all), a search for "yen" (currency-search, where iOS also shows
 * its keyboard), the Default List Type menu open (settings-type), and Credits' own pages, Open-Source Libraries and a
 * library's licence (credits-libraries, credits-license; iOS ships no libraries, so it has neither).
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

    /** Credits ▸ Open-Source Libraries (Android's own, so no iOS reference), over a few of the report's libraries. */
    @Test
    fun libraries() {
        compose.showSettings(style, dark = false) {
            CompositionLocalProvider(LocalCreditsAssets provides CreditsSamples.ASSETS) {
                SettingsFrame(SettingsSamples.opened(style, dark = false), page = SettingsPage.LIBRARIES)
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(libraryTag("org.slf4j:slf4j-api")).fetchSemanticsNodes().isNotEmpty() }
        capture("credits-libraries")
    }

    /** A library's licence page: Camera Core's coordinates, its two licences, libyuv's notice and the Apache text. */
    @Test
    fun libraryLicense() {
        compose.showSettings(style, dark = false) {
            CompositionLocalProvider(LocalCreditsAssets provides CreditsSamples.ASSETS) {
                SettingsFrame(
                    SettingsSamples.opened(style, dark = false),
                    page = SettingsPage.LICENSE,
                    license = CreditsLicense.Library("androidx.camera:camera-core"),
                )
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(CreditsSamples.LIBYUV).fetchSemanticsNodes().isNotEmpty() }
        capture("credits-license")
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
