package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AnalyticsInputs
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
const val ANALYTICS_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

/** Runs [block] in London, where the iOS references were captured. */
abstract class LondonTest {
    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)
}

/**
 * Each Analytics section, the Receipts screen and a receipt, over iOS's UI-test receipts, in each style light and
 * dark: src/test/screenshots/analytics/<section>-<style>-<mode>.png beside
 * docs/ios-reference/analytics/analytics-<section>-<style>-<mode>.png, receipts-… beside receipts-…, receipt-… beside
 * receipt-….
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
internal class AnalyticsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun section(section: AnalyticsSection) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame { tabBar, modifier ->
                    AnalyticsFrame(AnalyticsSamples.state(section), AnalyticsActions(onExport = {}), tabBar, modifier)
                }
            }
        }
        compose.captureRoot("src/test/screenshots/analytics/${section.raw}-${style.raw}-$mode.png")
    }

    @Test fun overview() = section(AnalyticsSection.OVERVIEW)

    /**
     * iOS `hint-analytics-<style>-<mode>.png` (tools/ios_gallery_ai.patch): the overview with no receipts and AI &
     * Automation on, its AI hint above the section picker (Android's words name Google Assistant).
     */
    @Test
    fun aiHint() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame { tabBar, modifier ->
                    AnalyticsFrame(
                        AnalyticsSamples.state(AnalyticsSection.OVERVIEW, inputs = AnalyticsInputs()),
                        AnalyticsActions(onExport = {}),
                        tabBar,
                        modifier,
                        aiHint = true,
                    )
                }
            }
        }
        compose.captureRoot("src/test/screenshots/analytics/hint-analytics-${style.raw}-$mode.png")
    }

    @Test fun spending() = section(AnalyticsSection.SPENDING)

    @Test fun categories() = section(AnalyticsSection.CATEGORIES)

    @Test fun stores() = section(AnalyticsSection.STORES)

    @Test fun items() = section(AnalyticsSection.ITEMS)

    @Test fun nutrition() = section(AnalyticsSection.NUTRITION)

    @Test fun loyaltyPoints() = section(AnalyticsSection.LOYALTY_POINTS)

    @Test fun household() = section(AnalyticsSection.HOUSEHOLD)

    @Test
    fun receipts() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame { _, modifier -> ReceiptsFrame(AnalyticsSamples.receiptsState(), ReceiptsActions(), modifier) }
            }
        }
        compose.captureRoot("src/test/screenshots/analytics/receipts-${style.raw}-$mode.png")
    }

    @Test
    fun receipt() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame {
                    _,
                    modifier,
                    ->
                    ReceiptDetailFrame(ReceiptSamples.detail(), ReceiptDetailActions(onBuyAgain = {}), modifier)
                }
            }
        }
        compose.captureRoot("src/test/screenshots/analytics/receipt-${style.raw}-$mode.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * The tab's other states in each style (light): the long sections scrolled down (beside iOS's …-scrolled-…), Item
 * Lookup, every section with no receipts at all (beside analytics-empty-…), the Receipts screen without receipts,
 * the foot of a receipt, and Points, Household and Shopping Frequency with figures (iOS's seed has none, so these
 * have no reference).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
internal class AnalyticsStatesScreenshotTest(
    private val style: ClearlistStyle,
) : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) = compose.captureRoot("src/test/screenshots/analytics/$name-${style.raw}-light.png")

    /**
     * Shows [state], at its foot when [toEnd]: the page starts there (a scroll position past the end is held at the
     * end as the page is first measured), since Robolectric can keep showing the frame drawn before a later scroll.
     */
    private fun show(
        state: AnalyticsState,
        toEnd: Boolean = false,
    ) {
        val scroll = ScrollState(if (toEnd) Int.MAX_VALUE else 0)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                AnalyticsTabFrame { tabBar, modifier -> AnalyticsFrame(state, AnalyticsActions(onExport = {}), tabBar, modifier, scroll) }
            }
        }
    }

    private fun scrolledToEnd(section: AnalyticsSection) {
        show(AnalyticsSamples.state(section), toEnd = true)
        capture("${section.raw}-scrolled")
    }

    @Test fun spendingScrolled() = scrolledToEnd(AnalyticsSection.SPENDING)

    @Test fun categoriesScrolled() = scrolledToEnd(AnalyticsSection.CATEGORIES)

    @Test fun itemsScrolled() = scrolledToEnd(AnalyticsSection.ITEMS)

    @Test fun nutritionScrolled() = scrolledToEnd(AnalyticsSection.NUTRITION)

    @Test
    fun lookup() {
        show(AnalyticsSamples.state(AnalyticsSection.ITEMS, lookupText = "milk"), toEnd = true)
        capture("lookup")
    }

    private fun empty(section: AnalyticsSection) {
        show(AnalyticsSamples.state(section, inputs = AnalyticsInputs()))
        capture("empty-${section.raw}")
    }

    @Test fun emptyOverview() = empty(AnalyticsSection.OVERVIEW)

    @Test fun emptySpending() = empty(AnalyticsSection.SPENDING)

    @Test fun emptyCategories() = empty(AnalyticsSection.CATEGORIES)

    @Test fun emptyStores() = empty(AnalyticsSection.STORES)

    @Test fun emptyItems() = empty(AnalyticsSection.ITEMS)

    @Test fun emptyNutrition() = empty(AnalyticsSection.NUTRITION)

    @Test fun emptyLoyaltyPoints() = empty(AnalyticsSection.LOYALTY_POINTS)

    @Test fun emptyHousehold() = empty(AnalyticsSection.HOUSEHOLD)

    private fun rich(
        section: AnalyticsSection,
        name: String = section.raw,
        lookupText: String = "",
        toEnd: Boolean = false,
    ) {
        show(AnalyticsSamples.state(section, inputs = AnalyticsSamples.richInputs, lookupText = lookupText), toEnd)
        capture("rich-$name")
    }

    @Test fun richOverview() = rich(AnalyticsSection.OVERVIEW)

    @Test fun richPoints() = rich(AnalyticsSection.LOYALTY_POINTS)

    @Test fun richHousehold() = rich(AnalyticsSection.HOUSEHOLD)

    @Test fun richHouseholdScrolled() = rich(AnalyticsSection.HOUSEHOLD, "household-scrolled", toEnd = true)

    @Test fun richItems() = rich(AnalyticsSection.ITEMS, "items", lookupText = "milk", toEnd = true)

    @Test
    fun receiptsEmpty() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                AnalyticsTabFrame {
                    _,
                    modifier,
                    ->
                    ReceiptsFrame(AnalyticsSamples.receiptsState(emptyList<Receipt>()), ReceiptsActions(), modifier)
                }
            }
        }
        capture("receipts-empty")
    }

    @Test
    fun receiptBottom() {
        // At its foot from the first frame, as show(toEnd) does.
        val scroll = ScrollState(Int.MAX_VALUE)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                AnalyticsTabFrame {
                    _,
                    modifier,
                    ->
                    ReceiptDetailFrame(ReceiptSamples.detail(), ReceiptDetailActions(onBuyAgain = {}), modifier, scroll)
                }
            }
        }
        capture("receipt-bottom")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

/**
 * The Receipts page, one receipt (top and foot) and the empty page at twice the text size, and the empty page dark, in
 * each style: …/receipts-<style>-large.png, receipt-<style>-large.png, receipt-bottom-<style>-large.png,
 * receipts-empty-<style>-large.png and -dark.png. No words may be cut off.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
internal class ReceiptsLargeTextScreenshotTest(
    private val style: ClearlistStyle,
) : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        large: Boolean = true,
        content: @Composable (Modifier) -> Unit,
    ) {
        if (large) RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = !large) {
                AnalyticsTabFrame { _, modifier -> content(modifier) }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/analytics/$name-${style.raw}-${if (large) "large" else "dark"}.png")
    }

    @Test fun receipts() = shoot("receipts") { ReceiptsFrame(AnalyticsSamples.receiptsState(), ReceiptsActions(), it) }

    @Test
    fun receipt() = shoot("receipt") { ReceiptDetailFrame(ReceiptSamples.detail(), ReceiptDetailActions(onBuyAgain = {}), it) }

    @Test
    fun receiptBottom() {
        val scroll = ScrollState(Int.MAX_VALUE)
        shoot("receipt-bottom") { ReceiptDetailFrame(ReceiptSamples.detail(), ReceiptDetailActions(onBuyAgain = {}), it, scroll) }
    }

    private val none: @Composable (Modifier) -> Unit =
        { ReceiptsFrame(AnalyticsSamples.receiptsState(emptyList<Receipt>()), ReceiptsActions(), it) }

    @Test fun emptyLarge() = shoot("receipts-empty", content = none)

    @Test fun emptyDark() = shoot("receipts-empty", large = false, content = none)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}
