package com.mwbm.clearlist.feature.shopping

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ShoppingChoice
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The Start Shopping sheet's Combine With, combined shopping mode and its summary, and how TalkBack reads them (iOS
 * `CombineShoppingSheet`, `CombinedShoppingModeView`, with iOS's words, values and the identifier
 * `start-shopping-solo`): choosing lists, the Summary, Start Combined and "Just {name}"; the merged rows with their
 * lists, collecting by TalkBack's actions, no basket or Tell everyone; Done and the summary's Finish and Keep Shopping.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class CombinedShoppingScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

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
        val node = compose.onNode(hasCustomAction(label) and hasText(text, substring = true)).fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    // The sheet

    private var sheet by mutableStateOf(ShoppingSamples.combineState(selected = false))

    private fun showSheet(initial: StartShoppingState) {
        sheet = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    StartShoppingSheet(
                        sheet,
                        onStartSolo = { calls += "solo" },
                        onStartCombined = { ids ->
                            calls +=
                                "combined ${ids.map { id -> if (id == ShoppingSamples.party.id) "Party" else "Groceries" }}"
                        },
                        onToggle = { id ->
                            calls += "toggle"
                            sheet =
                                sheet.copy(selectedIds = if (id in sheet.selectedIds) sheet.selectedIds - id else sheet.selectedIds + id)
                        },
                        onDismiss = { calls += "dismissed" },
                    )
                }
            }
        }
        settle()
    }

    @Test
    fun `Combine With lists the other grocery lists, and choosing one brings the Summary and Start Combined`() {
        showSheet(ShoppingSamples.combineState(selected = false))
        compose.onNodeWithText("Combine With").assertExists()
        compose.onNodeWithText("Items with the same name will be merged and quantities added together.").assertExists()
        compose
            .onNode(hasText("Party") and hasText("3 items"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))
        compose.onNodeWithText("Summary").assertDoesNotExist()
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Start Shopping (1 item)")

        compose.onNode(hasText("Party") and hasText("3 items")).performClick()
        settle()
        compose
            .onNode(hasText("Party") and hasText("3 items"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
        compose.onNode(hasText("Lists") and hasText("2")).assertExists()
        // The items to get show once, on Start Combined, not again in the summary.
        compose.onNodeWithText("Total Items").assertDoesNotExist()
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Just Groceries").assertHeightIsAtLeast(48.dp)

        compose.onNodeWithText("Start Combined (4 items)").performClick()
        settle()
        assertEquals(listOf("toggle", "combined [Groceries, Party]"), calls)
    }

    @Test
    fun `the current list can't be unticked, and Just Groceries starts a solo shop`() {
        showSheet(ShoppingSamples.combineState(selected = true))
        compose.onNode(hasText("Groceries") and hasText("1 item")).performClick()
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Just Groceries").performClick()
        settle()
        assertEquals(listOf("solo"), calls)
    }

    @Test
    fun `with nothing to get across the chosen lists, Start Combined can't start, and says item for one`() {
        val one = ShoppingSamples.combineState(selected = true, combinable = listOf(ShoppingChoice(ShoppingSamples.party, 1)))
        showSheet(one.copy(items = one.items.map { it.copy(isChecked = true) }))
        // The current list has nothing left to get: only Party's one item.
        compose.onNodeWithText("Start Combined (1 item)").assertExists()

        val nothing = ShoppingSamples.combineState(selected = true, combinable = listOf(ShoppingChoice(ShoppingSamples.party, 0)))
        sheet = nothing.copy(items = nothing.items.map { it.copy(isChecked = true) })
        settle()
        compose.onNodeWithText("Start Combined (0 items)").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("start-shopping-solo").performClick()
        settle()
        assertTrue(calls.isEmpty())
    }

    // Combined shopping mode

    private var state by mutableStateOf(ShoppingSamples.combinedState())

    private fun actions() =
        CombinedShoppingActions(
            collect = { calls += "collect $it" },
            uncollect = { calls += "uncollect $it" },
            close = { calls += "close" },
            done = { calls += "done" },
            keepShopping = { calls += "keep" },
            finish = { calls += "finish" },
        )

    private fun show(initial: CombinedShoppingState) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { Phone { CombinedShoppingMode(state, actions()) } }
        }
    }

    @Test
    fun `the header reads the lists combined, rows name their lists, and there's no basket or Tell everyone`() {
        show(ShoppingSamples.combinedState())
        compose.onNodeWithText("🛒 2 lists combined").assertExists()
        compose.onNodeWithText("1 of 3 items").assertExists()
        compose
            .onNode(hasContentDescription("Shopping progress"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1 of 3 items collected"))
        compose.onNodeWithText("Groceries, Party").assertExists()
        compose.onNodeWithText("2 each").assertExists()
        compose.onNodeWithTag("tell-everyone").assertDoesNotExist()
        compose.onNodeWithText("Basket").assertDoesNotExist()
        compose.onNodeWithText("Sorted by your usual path").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        assertEquals(listOf("close"), calls)
    }

    @Test
    fun `TalkBack collects a merged row and puts a collected one back, by its row`() {
        show(ShoppingSamples.combinedState())
        customAction("Milk", "Collect")
        compose.onNodeWithText("Show Collected (1)").performClick()
        compose.onNode(hasText("Crisps")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        customAction("Crisps", "Uncollect")
        assertEquals(listOf("collect 4:milkeach", "uncollect 6:crispseach"), calls)
    }

    @Test
    fun `one list left reads by its name`() {
        show(ShoppingSamples.combinedState(lists = listOf(ShoppingSamples.groceries to ShoppingSamples.items), collect = emptyList()))
        compose.onNodeWithText("🛒 Groceries").assertExists()
        compose.onNodeWithText("Groceries, Party").assertDoesNotExist()
    }

    @Test
    fun `Done Shopping asks for the summary, which says how many lists, and its buttons finish or go back`() {
        show(ShoppingSamples.combinedState())
        val hiddenShop = hasText("Lemonade") and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        compose.onNode(hiddenShop).assertDoesNotExist()
        compose.onNodeWithText("Done Shopping").performClick()
        state = ShoppingSamples.combinedState(summary = true)
        settle()
        // Under the summary the shop is out of TalkBack's reach, as it's out of sight.
        compose.onNode(hiddenShop).assertExists()
        // Said as solo's summary says it: not "complete", as two of the three are still to get.
        compose.onAllNodesWithText("✅").assertCountEquals(0) // decoration: hidden from TalkBack (FL2-S1)
        compose.onNodeWithText("1 of 3").assertExists()
        compose.onNodeWithText("items collected").assertExists()
        compose.onNodeWithText("From 2 lists").assertExists()
        compose.onNodeWithText("Finishing clears collected items from permanent lists. This shop is saved in Archive.").assertDoesNotExist()
        compose.onNodeWithText("Finish").performClick()
        compose.onNodeWithText("Keep Shopping").performClick()
        assertEquals(listOf("done", "finish", "keep"), calls)
    }

    @Test
    fun `a permanent list's collected items are cleared by Finish, and the summary says so`() {
        val weekly = ShoppingSamples.groceries.copy(isPermanent = true)
        show(
            ShoppingSamples.combinedState(
                lists = listOf(weekly to ShoppingSamples.items, ShoppingSamples.party to ShoppingSamples.partyItems),
                summary = true,
            ),
        )
        settle()
        compose.onNodeWithText("Finishing clears collected items from permanent lists. This shop is saved in Archive.").assertExists()
    }

    @Test
    fun `a view-only list never joins the shop, and the rest can still be collected`() {
        val viewer =
            ShoppingSamples.party.copy(
                id = UUID.randomUUID(),
                isSharedRemotely = true,
                sharedAccountScope = ShoppingSamples.ME,
                shareRole = ShareRole.VIEWER,
            )
        show(
            ShoppingSamples.combinedState(
                lists =
                    listOf(
                        ShoppingSamples.groceries to ShoppingSamples.items,
                        viewer to ShoppingSamples.partyItems,
                    ),
                collect = emptyList(),
            ),
        )
        compose.onNodeWithText("🛒 Groceries").assertExists()
        compose.onNodeWithText("Crisps").assertDoesNotExist()
        customAction("Milk", "Collect")
        assertEquals(listOf("collect 4:milkeach"), calls)
    }
}
