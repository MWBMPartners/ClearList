package com.mwbm.clearlist.feature.shopping

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Shopping mode's and the Start Shopping sheet's controls and how TalkBack reads them (iOS `ShoppingModeView`,
 * `ShoppingSummaryView`, `CombineShoppingSheet`, with iOS's words, labels and the identifiers `tell-everyone` and
 * `start-shopping-solo`): the header and progress, opening the collected rows, collecting by TalkBack's actions,
 * the basket, Tell everyone, Done and the summary's buttons, and the sheet's solo start and Cancel.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShoppingModeScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ShoppingSamples.state())
    private val milk = ShoppingSamples.items[0]
    private val eggs = ShoppingSamples.items[3]

    private fun actions(scanReceipt: Boolean = false) =
        ShoppingModeActions(
            collect = { id -> calls += "collect ${ShoppingSamples.items.firstOrNull { it.id == id }?.name}" },
            uncollect = { id -> calls += "uncollect ${ShoppingSamples.items.firstOrNull { it.id == id }?.name}" },
            tellEveryone = { calls += "tell" },
            close = { calls += "close" },
            done = { calls += "done" },
            keepShopping = { calls += "keep" },
            finish = { calls += "finish" },
            scanReceipt = if (scanReceipt) ({ calls += "scan" }) else null,
        )

    private fun show(
        initial: ShoppingModeState,
        scanReceipt: Boolean = false,
    ) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { Phone { ShoppingMode(state, actions(scanReceipt)) } }
        }
    }

    /** Lets the sheet and the summary's animations run their course. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun hasCustomAction(label: String) =
        SemanticsMatcher("has the custom action $label") { node ->
            node.config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .any { it.label == label }
        }

    private fun customAction(
        text: String,
        label: String,
    ) {
        compose.onNode(hasText(text) and hasCustomAction(label), useUnmergedTree = false).assertExists()
        val node = compose.onNode(hasCustomAction(label) and hasText(text)).fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    @Test
    fun `the header says how much is collected, and the close button and progress read as iOS has them`() {
        show(ShoppingSamples.state())
        compose.onNodeWithText("Groceries").assertExists()
        compose.onNodeWithText("3 of 4 items").assertExists()
        compose
            .onNode(hasContentDescription("Shopping progress"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "3 of 4 items collected"))
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        assertEquals(listOf("close"), calls)
        compose.onNodeWithText("Sorted by your usual path").assertDoesNotExist()
    }

    @Test
    fun `a confident learned route says the aisles follow the usual path`() {
        show(ShoppingSamples.state(learned = ShoppingSamples.route))
        compose.onNodeWithText("Sorted by your usual path").assertExists()
    }

    @Test
    fun `Show Collected opens the collected rows, newest first, and Hide Collected closes them`() {
        show(ShoppingSamples.state())
        compose.onNodeWithText("Eggs").assertDoesNotExist()
        compose.onNodeWithText("Show Collected (3)").performClick()
        compose.onNodeWithText("Eggs").assertExists()
        compose.onNodeWithText("Sourdough").assertExists()
        compose.onNodeWithText("Hide Collected").performClick()
        compose.onNodeWithText("Eggs").assertDoesNotExist()
    }

    @Test
    fun `TalkBack collects a row with Collect and puts a collected one back with Uncollect`() {
        show(ShoppingSamples.state())
        customAction("Milk", "Collect")
        compose.onNodeWithText("Show Collected (3)").performClick()
        compose.onNode(hasText("Eggs")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        customAction("Eggs", "Uncollect")
        assertEquals(listOf("collect Milk", "uncollect Eggs"), calls)
    }

    @Test
    fun `a view-only copy's rows can't be collected`() {
        val viewer = ShoppingSamples.sharedGroceries.copy(shareRole = ShareRole.VIEWER)
        show(ShoppingSamples.state(viewer))
        customAction("Milk", "Collect")
        compose.onNodeWithTag("tell-everyone").assertDoesNotExist()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `the basket shows the collected total beside the budget, only once something collected has a price`() {
        show(ShoppingSamples.state())
        compose.onNodeWithText("Basket").assertDoesNotExist()
        state = ShoppingSamples.state(ShoppingSamples.groceries.copy(budget = 40.0), ShoppingSamples.pricedItems)
        compose.onNodeWithText("Basket").assertExists()
        compose.onNodeWithText("£6.45").assertExists()
        compose.onNodeWithText("of £40").assertExists()
    }

    @Test
    fun `Tell everyone on a shared list, then everyone knows and it can't be tapped`() {
        show(ShoppingSamples.state(ShoppingSamples.sharedGroceries))
        compose.onNodeWithTag("tell-everyone").assertIsEnabled().performClick()
        compose.onNodeWithText("Tell everyone you're shopping").assertExists()
        assertEquals(listOf("tell"), calls)
        state = ShoppingSamples.state(ShoppingSamples.sharedGroceries, told = true)
        compose.onNodeWithText("Everyone knows you're shopping").assertExists()
        compose.onNodeWithTag("tell-everyone").assertIsNotEnabled()
    }

    @Test
    fun `a personal list has no Tell everyone`() {
        show(ShoppingSamples.state())
        compose.onNodeWithTag("tell-everyone").assertDoesNotExist()
    }

    @Test
    fun `Done Shopping asks for the summary, whose buttons finish or go back to the shop`() {
        show(ShoppingSamples.state())
        compose.onNodeWithText("Done Shopping").performClick()
        state = ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false))
        settle()
        compose.onAllNodesWithText("✅").assertCountEquals(0) // decoration: hidden from TalkBack (FL2-S1)
        compose.onNodeWithText("3 of 4").assertExists()
        compose.onNodeWithText("items collected").assertExists()
        compose.onNodeWithText("Finishing clears collected items from this list. This shop is saved in Archive.").assertDoesNotExist()
        // With no scanner to open (no scanReceipt action) there's no Scan Receipt.
        compose.onNodeWithText("Scan Receipt…").assertDoesNotExist()
        compose.onNodeWithText("Finish").performClick()
        compose.onNodeWithText("Keep Shopping").performClick()
        // A tap on the dim goes back to the shop too; TalkBack doesn't get it as a second Keep Shopping (FL2-S1).
        compose.onRoot().performTouchInput { click(Offset(8f, 8f)) }
        assertEquals(listOf("done", "finish", "keep", "keep"), calls)
        compose.onAllNodesWithContentDescription("Keep Shopping").assertCountEquals(0)
        compose.onAllNodesWithText("Keep Shopping").assertCountEquals(1)
    }

    /** FL2-S1: the summary opens by itself when the last item is collected, so it is its own pane with the count as its title. */
    @Test
    fun `the summary is its own pane, titled with the count, and the count is a live region`() {
        show(ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false)))
        settle()
        val pane =
            compose.onNode(
                SemanticsMatcher("is the summary's pane") {
                    it.config.getOrNull(SemanticsProperties.PaneTitle) == "3 of 4 items collected"
                },
            )
        pane.assertExists()
        assertEquals(true, pane.fetchSemanticsNode().config.getOrNull(SemanticsProperties.IsTraversalGroup))
        compose.onNode(hasText("3 of 4"), useUnmergedTree = false).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )
        // The ✅ is decoration.
        compose.onAllNodesWithText("✅").assertCountEquals(0)
    }

    /** FL2-S2: Finish takes white or black, whichever reads on the list's colour: a yellow list can't take white. */
    @Test
    fun `Finish reads in black on a light list colour and white on a dark one`() {
        fun summaryOn(hex: String) =
            ShoppingSamples.state(
                ShoppingSamples.groceries.copy(accentColorHex = hex),
                summary = ShoppingSummary(3, 4, isGrocery = false, clearsCollected = false),
            )
        show(summaryOn("#FFD60A"))
        for ((hex, darkText) in listOf("#FFD60A" to true, "#AF52DE" to false)) {
            state = summaryOn(hex)
            settle()
            val pixels = compose.onNodeWithText("Finish").captureToImage().toPixelMap()
            val ink = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
            val darkest = ink.minOf { it.luminance() }
            val lightest = ink.maxOf { it.luminance() }
            if (darkText) {
                assertTrue("black text on $hex (darkest $darkest)", darkest < 0.1f)
            } else {
                assertTrue("white text on $hex (lightest $lightest)", lightest > 0.9f)
            }
        }
    }

    @Test
    fun `a permanent list's summary says Finish clears it, and Scan Receipt shows on grocery lists once there's a scanner`() {
        show(ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = true)), scanReceipt = true)
        settle()
        compose.onNodeWithText("Finishing clears collected items from this list. This shop is saved in Archive.").assertExists()
        compose.onNodeWithText("Scan Receipt…").performClick()
        assertEquals(listOf("scan"), calls)
        state =
            ShoppingSamples.state(
                ShoppingSamples.groceries.copy(listType = ListType.TODO),
                summary = ShoppingSummary(3, 4, isGrocery = false, clearsCollected = false),
            )
        compose.onNodeWithText("Scan Receipt…").assertDoesNotExist()
    }

    @Test
    fun `a summary of one item says item collected, as iOS does`() {
        show(ShoppingSamples.state(summary = ShoppingSummary(1, 1, isGrocery = true, clearsCollected = false)))
        settle()
        compose.onNodeWithText("1 of 1").assertExists()
        compose.onNodeWithText("item collected").assertExists()
        compose.onNodeWithText("items collected").assertDoesNotExist()
    }

    @Test
    fun `shopping mode keeps the screen awake while it shows, as Keep Screen On says`() {
        var keep by mutableStateOf(true)
        var shown by mutableStateOf(true)
        lateinit var view: android.view.View
        compose.setContent {
            view = LocalView.current
            if (shown) KeepScreenOn(keep)
        }
        assertTrue(view.keepScreenOn)
        keep = false
        compose.waitForIdle()
        assertFalse(view.keepScreenOn)
        keep = true
        compose.waitForIdle()
        assertTrue(view.keepScreenOn)
        shown = false
        compose.waitForIdle()
        assertFalse(view.keepScreenOn)
    }

    // The Start Shopping sheet

    private fun showSheet(initial: StartShoppingState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    StartShoppingSheet(
                        initial,
                        onStartSolo = { calls += "solo" },
                        onStartCombined = { calls += "combined" },
                        onToggle = { calls += "toggle" },
                        onDismiss = { calls += "dismissed" },
                    )
                }
            }
        }
        settle()
    }

    @Test
    fun `the Start Shopping sheet shows the current list, ticked and locked, and starts a solo shop`() {
        showSheet(ShoppingSamples.startState())
        compose.onNodeWithText("Start Shopping").assertExists()
        compose.onNodeWithText("Current List").assertExists()
        // FL2-L7: always in, said as such; not "disabled", which TalkBack reads as a fault.
        compose
            .onNode(hasText("Groceries") and hasText("1 item"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected, always included"))
            .assertIsEnabled()
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Start Shopping (1 item)").performClick()
        settle()
        assertEquals(listOf("solo"), calls)
    }

    @Test
    fun `Cancel closes the sheet, and a list with nothing to get, or a viewer's, can't start`() {
        val two = ShoppingSamples.items.mapIndexed { index, item -> if (index == 1) item.copy(isChecked = false) else item }
        showSheet(ShoppingSamples.startState(items = two))
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Start Shopping (2 items)")
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertEquals(listOf("dismissed"), calls)
    }

    @Test
    fun `a viewer's sheet can't start shopping`() {
        showSheet(ShoppingSamples.startState(ShoppingSamples.sharedGroceries.copy(shareRole = ShareRole.VIEWER)))
        compose.onNodeWithTag("start-shopping-solo").assertIsNotEnabled()
    }

    @Test
    fun `after Finish, Save Store Location asks for a name, Save stays off until one is typed, and Not Now closes`() {
        state = ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false)).copy(savingStore = true)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalPromptWindow provides InPlacePrompts) {
                    Phone {
                        ShoppingMode(
                            state,
                            ShoppingModeActions(saveStore = { calls += "save $it" }, notNow = { calls += "not now" }),
                        )
                    }
                }
            }
        }
        settle()
        compose.onNodeWithText("Save Store Location?").assertExists()
        compose.onNodeWithText("Remember this location so we can remind you next time you're nearby.").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasText("Store name")).performTextInput("   ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("Tesco Extra")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.onNodeWithText("Not Now").performClick()
        assertEquals(listOf("save Tesco Extra", "not now"), calls)
    }
}
