package com.mwbm.clearlist.feature.analytics

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AnalyticsInputs
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSectionData
import com.mwbm.clearlist.core.featureslogic.AnalyticsSeries
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Analytics tab's behaviour and what TalkBack reads: the pickers, the toolbar, the overview's cards, the empty
 * states, Item Lookup, and each chart read as one element naming every mark (iOS's Swift Charts read each mark).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class AnalyticsScreenTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val chosen = mutableListOf<Any>()

    private fun show(
        state: AnalyticsState,
        actions: AnalyticsActions = recording(),
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { AnalyticsFrame(state, actions, tabBar = {}) }
        }
    }

    private fun recording(
        onExport: (() -> Unit)? = null,
        onScanReceipt: (() -> Unit)? = null,
        onOpenBasketTracker: (() -> Unit)? = null,
    ) = AnalyticsActions(
        onSelectSection = { chosen += it },
        onSelectPeriod = { chosen += it },
        onSelectInterval = { chosen += it },
        onLookup = { chosen += "lookup:$it" },
        onOpenReceipts = { chosen += "receipts" },
        onExport = onExport,
        onScanReceipt = onScanReceipt,
        onOpenBasketTracker = onOpenBasketTracker,
    )

    private fun isTab() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Test
    fun `the pickers choose a section, a period and an interval, and say which is chosen`() {
        show(AnalyticsSamples.state(AnalyticsSection.SPENDING))
        compose.onNodeWithTag(AnalyticsTags.section(AnalyticsSection.SPENDING)).assertIsSelected().assert(isTab())
        compose.onNodeWithTag(AnalyticsTags.section(AnalyticsSection.OVERVIEW)).assertIsNotSelected()
        compose.onNodeWithTag(AnalyticsTags.section(AnalyticsSection.CATEGORIES)).performClick()
        compose.onNodeWithTag(AnalyticsTags.period(TimePeriod.THREE_MONTHS)).assertIsSelected()
        compose.onNodeWithTag(AnalyticsTags.period(TimePeriod.ONE_WEEK)).performClick()
        compose.onNodeWithTag(AnalyticsTags.interval(ChartInterval.WEEKLY)).assertIsSelected()
        compose.onNodeWithTag(AnalyticsTags.interval(ChartInterval.MONTHLY)).performClick()
        assertEquals(listOf<Any>(AnalyticsSection.CATEGORIES, TimePeriod.ONE_WEEK, ChartInterval.MONTHLY), chosen)
        // The section picker and the period labels read as iOS writes them.
        compose.onNodeWithText("Spending").assertIsDisplayed()
        compose.onNodeWithText("3M").assertIsDisplayed()
    }

    /** The chosen section's chip is scrolled wholly into view, from either edge (right to left, from the right: M14b). */
    @Test
    fun `the chosen section is scrolled into view in either layout direction`() {
        var shown by mutableStateOf(LayoutDirection.Ltr to AnalyticsSection.HOUSEHOLD)
        compose.setContent {
            // Each a fresh screen, its picker opening on the chosen section.
            key(shown) {
                CompositionLocalProvider(LocalLayoutDirection provides shown.first) {
                    ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                        AnalyticsFrame(AnalyticsSamples.state(shown.second), recording(), tabBar = {})
                    }
                }
            }
        }
        for (direction in LayoutDirection.entries) {
            for (section in listOf(AnalyticsSection.HOUSEHOLD, AnalyticsSection.CATEGORIES)) {
                shown = direction to section
                compose.waitForIdle()
                val picker = compose.onNodeWithTag(AnalyticsTags.SECTION_PICKER).fetchSemanticsNode().boundsInRoot
                val chip = compose.onNodeWithTag(AnalyticsTags.section(section)).fetchSemanticsNode().boundsInRoot
                assertTrue("$direction $section: $chip in $picker", chip.left >= picker.left - 1f && chip.right <= picker.right + 1f)
                assertTrue("$direction $section: $chip", chip.width > 40f)
            }
        }
    }

    @Test
    fun `the toolbar opens Receipts, and Export Spending shows once there is an export`() {
        show(AnalyticsSamples.state(AnalyticsSection.OVERVIEW))
        compose.onNodeWithContentDescription("Receipts").performClick()
        assertEquals(listOf<Any>("receipts"), chosen)
        compose.onNodeWithContentDescription("Export Spending").assertDoesNotExist()
    }

    @Test
    fun `export spending shows with its sheet`() {
        var exported = 0
        show(AnalyticsSamples.state(AnalyticsSection.OVERVIEW), recording(onExport = { exported++ }))
        compose.onNodeWithContentDescription("Export Spending").performClick()
        assertEquals(1, exported)
    }

    @Test
    fun `the overview's loyalty card opens Points, and the basket card shows once the tracker exists`() {
        var baskets = 0
        show(
            AnalyticsSamples.state(AnalyticsSection.OVERVIEW, inputs = AnalyticsSamples.richInputs),
            recording(onOpenBasketTracker = {
                baskets++
            }),
        )
        // 42.17 + 18.40 points this month, written as String(format: "%.0f").
        compose.onNodeWithText("61 points this month").assertIsDisplayed()
        compose.onNodeWithText("Loyalty Points").performClick()
        assertEquals(listOf<Any>(AnalyticsSection.LOYALTY_POINTS), chosen)
        compose.onNodeWithText("1 basket tracked").performClick()
        assertEquals(1, baskets)
    }

    @Test
    fun `without the basket tracker its card doesn't show`() {
        show(AnalyticsSamples.state(AnalyticsSection.OVERVIEW, inputs = AnalyticsSamples.richInputs))
        compose.onNodeWithText("Basket Tracker").assertDoesNotExist()
    }

    @Test
    fun `with no receipts the overview asks for one, and Scan Receipt shows once scanning exists`() {
        show(AnalyticsSamples.state(AnalyticsSection.OVERVIEW, inputs = AnalyticsInputs()))
        compose.onNodeWithText("No Receipts Yet").assertIsDisplayed()
        compose.onNodeWithText("Scan receipts to unlock analytics.").assertIsDisplayed()
        compose.onAllNodesWithText("£0.00").assertCountEquals(3)
        compose.onNodeWithText("Scan Receipt…").assertDoesNotExist()
    }

    @Test
    fun `scan receipt starts the scanner`() {
        var scans = 0
        show(AnalyticsSamples.state(AnalyticsSection.OVERVIEW, inputs = AnalyticsInputs()), recording(onScanReceipt = { scans++ }))
        compose.onNodeWithText("Scan Receipt…").performClick()
        assertEquals(1, scans)
    }

    @Test
    fun `spending reads every week's total, and says when the period has none`() {
        show(AnalyticsSamples.state(AnalyticsSection.SPENDING))
        compose
            .onNodeWithTag(AnalyticsTags.chart("spending"))
            .assertContentDescriptionEquals("Spending Over Time: 14 Sept, £3.20; 19 Oct, £0.00; 26 Oct, £42.17")
            .onChildren()
            .assertCountEquals(0)
        compose.onNodeWithText("No receipt data for this period").assertDoesNotExist()
    }

    @Test
    fun `spending without receipts in the period says so`() {
        val state = AnalyticsSamples.state(AnalyticsSection.SPENDING, inputs = AnalyticsInputs())
        show(state)
        compose.onNodeWithText("No receipt data for this period").assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.chart("spending")).assertDoesNotExist()
    }

    @Test
    fun `spending not yet worked out keeps the chart's room and shows nothing`() {
        val state = AnalyticsSamples.state(AnalyticsSection.SPENDING).copy(series = emptyMap())
        show(state)
        compose.onNodeWithText("No receipt data for this period").assertDoesNotExist()
        compose.onNodeWithTag(AnalyticsTags.chart("spending")).assertDoesNotExist()
        compose.onNodeWithText("Spending Over Time").assertIsDisplayed()
    }

    @Test
    fun `the category donut and the store bars read each category and store`() {
        show(AnalyticsSamples.state(AnalyticsSection.CATEGORIES))
        val categories =
            compose
                .onNodeWithTag(
                    AnalyticsTags.chart("categories"),
                ).fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .single()
        assertTrue(categories, categories.startsWith("Spending by Category: Dairy & Eggs, £18.79, 50%; Meat & Seafood, £4.75, 13%; "))
        assertTrue(categories, categories.endsWith("Health & Pharmacy, £0.39, 1%"))
    }

    @Test
    fun `store comparison reads each store's average`() {
        show(AnalyticsSamples.state(AnalyticsSection.STORES))
        compose
            .onNodeWithTag(AnalyticsTags.chart("stores"))
            .assertContentDescriptionEquals(
                "Store Comparison: UI Test Superstore, £42.17; UI Test Corner Shop 🛒, £3.20; UI Test Empty Receipt, £0.00",
            )
        compose.onNodeWithText("£42.17 average per shop").assertIsDisplayed()
        compose.onAllNodesWithText("1 visit").assertCountEquals(3)
    }

    @Test
    fun `nutrition reads the macros and the calories by category`() {
        show(AnalyticsSamples.state(AnalyticsSection.NUTRITION))
        compose.onNodeWithText("1,000").assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.chart("macros")).assertContentDescriptionEquals("Protein 13%; Carbs 44%; Fat 42%")
        compose
            .onNodeWithTag(AnalyticsTags.chart("calories"))
            .performScrollTo()
            .assertContentDescriptionEquals("Calories by Category: Dairy & Eggs, 67%; Bakery, 33%")
        compose.onNodeWithText("Not enough scored items for a trend at this interval").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a period without receipts has no nutrition profile`() {
        val state = AnalyticsSamples.state(AnalyticsSection.NUTRITION, inputs = AnalyticsInputs())
        assertEquals(AnalyticsSectionData.Nutrition(null), state.data)
        show(state)
        compose.onNodeWithText("No Nutrition Data Yet").assertIsDisplayed()
    }

    @Test
    fun `points and household read their bars and shares`() {
        show(AnalyticsSamples.state(AnalyticsSection.HOUSEHOLD, inputs = AnalyticsSamples.richInputs))
        compose
            .onNodeWithTag(
                AnalyticsTags.chart("household"),
            ).assertContentDescriptionEquals("Household Spending: You, £60.57; Sam, £3.20")
        compose
            .onNodeWithTag(AnalyticsTags.chart("household-share"))
            .performScrollTo()
            .assertContentDescriptionEquals("Household Spending: You, 95%; Sam, 5%")
    }

    @Test
    fun `points over time reads each bucket's points`() {
        val state =
            AnalyticsSamples.state(
                AnalyticsSection.LOYALTY_POINTS,
                inputs = AnalyticsSamples.richInputs,
                interval = ChartInterval.MONTHLY,
            )
        assertTrue(state.currentSeries is AnalyticsSeries.LoyaltyPoints)
        show(state)
        compose.onNodeWithText("64").assertIsDisplayed()
        compose.onAllNodesWithText("£0.64").assertCountEquals(2)
        compose
            .onNodeWithTag(
                AnalyticsTags.chart("points"),
            ).performScrollTo()
            .assertContentDescriptionEquals("Points Over Time: 1 Sept, 3; 1 Oct, 61")
    }

    @Test
    fun `item lookup takes what's typed and shows what it found`() {
        show(AnalyticsSamples.state(AnalyticsSection.ITEMS, lookupText = "milk"))
        compose.onNodeWithTag(AnalyticsTags.LOOKUP_FIELD).performScrollTo().performTextInput("y")
        assertEquals(listOf<Any>("lookup:ymilk"), chosen)
        compose.onNodeWithText("Whole Milk 1 Pint").performScrollTo().assertIsDisplayed()
        // Each figure reads with its title.
        compose.onNode(hasText("Average Quantity") and hasText("2.0")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Cheapest At") and hasText("UI Test Corner Shop 🛒")).assertExists()
    }

    @Test
    fun `item lookup says when nothing is known`() {
        show(AnalyticsSamples.state(AnalyticsSection.ITEMS, lookupText = "tofu"))
        compose.onNodeWithText("No purchase data found for \"tofu\"").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `most purchased names products as iOS capitalises them`() {
        show(AnalyticsSamples.state(AnalyticsSection.ITEMS))
        compose.onNodeWithText("Free Range Eggs 12 Pack").assertIsDisplayed()
        compose.onNodeWithText("Bought 2 times").assertIsDisplayed()
        compose.onNodeWithText("Basmati Rice 1Kg").assertIsDisplayed()
        compose.onNodeWithText("Check off items while shopping to see frequency data").performScrollTo().assertIsDisplayed()
    }
}
