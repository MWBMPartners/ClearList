package com.mwbm.clearlist.feature.analytics

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import com.mwbm.clearlist.core.featureslogic.CreateBasketForm
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Basket Tracker's screens as TalkBack and a tap reach them (iOS ViewsBasketTrackerView.swift), on an
 * iPhone-sized screen, over tools/ios_gallery_basket.patch's baskets and receipts.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class BasketTrackerScreenTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun heading(text: String) = compose.onNode(hasText(text) and isHeading())

    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    // The tracker

    private var tracker by mutableStateOf(BasketSamples.tracker())

    private fun showTracker() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                BasketTrackerFrame(
                    tracker,
                    BasketTrackerActions(
                        onBack = { calls += "back" },
                        onOpenBasket = { calls += "open $it" },
                        onDelete = { calls += "delete $it" },
                    ),
                    onCreate = { calls += "create" },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun card(name: String) = compose.onNodeWithTag(BasketTags.card(name))

    @Test
    fun `the tracker shows each basket's count and cost, and opens one`() {
        showTracker()
        heading("Basket Tracker").assertIsDisplayed()
        card("Weekly Essentials").assert(hasText("Weekly Essentials") and hasText("10 items") and hasText("£17.79"))
        card("Party").assert(hasText("Party") and hasText("2 items"))
        assertTrue(
            compose.onAllNodes(hasTestTag(BasketTags.card("Party")) and hasText("£", substring = true)).fetchSemanticsNodes().isEmpty(),
        )
        card("Party").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("open ${BasketGallery.party.id}", "back"), calls)
    }

    @Test
    fun `+ and the empty state's button both create a basket`() {
        tracker = BasketSamples.tracker(emptyList())
        showTracker()
        assertTrue(shows("Track Basket Costs"))
        assertTrue(shows("Create a basket of items you buy regularly and track how the total cost changes."))
        compose.onNodeWithContentDescription("Create Basket").performClick()
        compose.onNode(hasText("Create Basket…") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
        assertEquals(listOf("create", "create"), calls)
    }

    @Test
    fun `a swipe shows Delete, which asks first, and only Delete deletes`() {
        showTracker()
        val row = card("Weekly Essentials")
        // No full swipe: the button stays out, and only a tap on it asks.
        row.performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f) }
        compose.waitForIdle()
        assertTrue(calls.isEmpty())
        row.performTouchInput { click(centerRight.copy(x = right - 10f)) }
        compose.waitForIdle()
        assertTrue(shows("Delete “Weekly Essentials”?"))
        assertTrue(shows("The basket and its tracked items will be removed. Your receipts won't be affected."))
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue(!shows("Delete “Weekly Essentials”?"))
        assertTrue(calls.isEmpty())

        // TalkBack offers Delete as an action, and it asks the same.
        val action = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { action.action() }
        compose.waitForIdle()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete ${BasketGallery.weeklyEssentials.id}"), calls)
    }

    @Test
    fun `a basket that goes while it's being asked about is called basket`() {
        showTracker()
        val action = card("Party").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { action.action() }
        compose.waitForIdle()
        assertTrue(shows("Delete “Party”?"))
        tracker = BasketSamples.tracker(listOf(BasketGallery.weeklyEssentials))
        compose.waitForIdle()
        assertTrue(shows("Delete “basket”?"))
    }

    // Create Basket

    private var form by mutableStateOf(CreateBasketForm())
    private var saved = 0
    private var dismissed = 0

    private fun showCreate() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp)) {
                    if (dismissed == 0) {
                        CreateBasketSheet(
                            BasketSamples.create(form),
                            CreateBasketActions(
                                setName = { form = form.copy(name = it) },
                                setEmoji = { form = form.copy(emoji = it) },
                                setSearchText = { form = form.copy(searchText = it) },
                                pick = { form = form.picking(it.first, it.second) },
                                remove = { form = form.removing(it) },
                                useWeeklyEssentials = { form = form.withWeeklyEssentials() },
                                save = {
                                    saved++
                                    form.canSave
                                },
                            ),
                            onDismiss = { dismissed++ },
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun `Create Basket has iOS's sections, and Save waits for a name and a product`() {
        showCreate()
        heading("Create Basket").assertIsDisplayed()
        for (header in listOf("Basket Info", "Items (0)", "Quick Start")) heading(header).assertExists()
        compose.onNode(hasContentDescription("Basket Name")).assertExists()
        compose.onNode(hasContentDescription("Emoji")).assert(hasText("🛒"))
        compose.onNodeWithTag(BasketTags.SAVE).assertIsNotEnabled()
        compose.onNodeWithTag(BasketTags.NAME_FIELD).performTextInput("Lunch")
        compose.waitForIdle()
        assertEquals("Lunch", form.name)
        compose.onNodeWithTag(BasketTags.SAVE).assertIsNotEnabled()
        compose.onNodeWithTag(BasketTags.SEARCH_FIELD).performTextInput("bre")
        compose.waitForIdle()
        compose
            .onNodeWithTag(BasketTags.match("bread"))
            .assert(hasText("Bread"))
            .assertHasClickAction()
            .performClick()
        compose.waitForIdle()
        assertEquals("", form.searchText)
        heading("Items (1)").assertExists()
        compose.onNodeWithTag(BasketTags.chip("Bread")).assertIsDisplayed()
        // Quick Start goes once a product is picked.
        assertTrue(compose.onAllNodes(hasTestTag(BasketTags.TEMPLATE)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag(BasketTags.SAVE).assertIsEnabled().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun `the template fills the form, and a chip's ✕ removes its product`() {
        showCreate()
        compose.onNodeWithTag(BasketTags.TEMPLATE).assert(hasText("Use \"Weekly Essentials\" template")).performClick()
        compose.waitForIdle()
        assertEquals("Weekly Essentials", form.name)
        heading("Items (10)").assertExists()
        assertTrue(compose.onAllNodes(hasTestTag(BasketTags.TEMPLATE)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Remove Milk").performClick()
        compose.waitForIdle()
        heading("Items (9)").assertExists()
        assertEquals("bread", form.selectedItems.first().displayName)
        compose.onNodeWithTag(BasketTags.EMOJI_FIELD).performTextReplacement("🧺")
        compose.waitForIdle()
        assertEquals("🧺", form.emoji)
    }

    @Test
    fun `the search shows what it finds, and Cancel closes with nothing saved`() {
        form = CreateBasketForm(searchText = "mi")
        showCreate()
        compose.onNodeWithTag(BasketTags.match("milk")).assert(hasText("🥛") and hasText("Milk"))
        compose.onNodeWithTag(BasketTags.CANCEL).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(0, saved)
        assertEquals(1, dismissed)
    }

    // A basket's detail

    private var detail by mutableStateOf(BasketSamples.detail())

    private fun showDetail() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                BasketDetailFrame(
                    detail,
                    BasketDetailActions(onBack = { calls += "back" }, onSelectPeriod = { calls += "period ${it.raw}" }),
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `the detail shows the cost over time, each item's newest price and the highlights`() {
        showDetail()
        heading("Weekly Essentials").assertIsDisplayed()
        heading("Basket Cost Over Time").assertExists()
        compose.onNodeWithText("£11.20").assertIsDisplayed()
        compose.onNodeWithText("9%").assertIsDisplayed()
        // TalkBack reads the chart as its points.
        val chart = compose.onNodeWithTag(AnalyticsTags.chart("basket-cost")).fetchSemanticsNode()
        val description = chart.config[SemanticsProperties.ContentDescription].single()
        assertTrue(description, description.startsWith("Basket Cost Over Time: 18 Aug 2026, £10.24; 15 Sept 2026, £10.79"))
        compose.onNodeWithTag(BasketTags.item("milk")).assert(hasText("Milk") and hasText("£1.55") and hasText("Tesco"))
        heading("Highlights").assertExists()
        assertTrue(shows("Biggest increase:"))
        // The arrow says which way, as the cost's change: no sign (iOS).
        assertTrue(shows("15%") && !shows("+15%"))
        assertTrue(shows("Best saving:"))
        assertTrue(shows("16%") && !shows("-16%"))
        compose.onNodeWithTag(AnalyticsTags.period(TimePeriod.ONE_YEAR)).performClick()
        assertEquals(listOf("period oneYear"), calls)
    }

    @Test
    fun `without a trend the detail says so, unpriced items show a dash, and no highlights`() {
        detail = BasketSamples.detail(BasketGallery.party)
        showDetail()
        assertTrue(shows("Need more receipts to show trend"))
        compose.onNodeWithTag(BasketTags.item("crisps")).assert(hasText("Crisps") and hasText("—"))
        assertTrue(!shows("Highlights"))
        assertTrue(compose.onAllNodes(hasTestTag(AnalyticsTags.chart("basket-cost"))).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `the detail closes once its basket has gone`() {
        showDetail()
        detail = BasketDetailState(loaded = true, isGone = true)
        compose.waitForIdle()
        assertEquals(listOf("back"), calls)
    }
}
