package com.mwbm.clearlist.feature.shopping

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * How TalkBack reads a Shopping Mode row against iOS's `ShoppingModeRow` inside `SwipeableShoppingRow`
 * (ViewsShoppingModeView.swift:889-940, ViewsComponentsSwipeableRow.swift:21-26): the row is one element that combines
 * its name, its note (or, merged, its lists) and its amount, in that order; the emoji is hidden from VoiceOver; only a
 * collected row is selected; and the action is "Collect", or "Mark Not Collected" once collected.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShoppingRowSemanticsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun showSolo() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    ShoppingMode(
                        ShoppingSamples.state(
                            ShoppingSamples.groceries,
                            ShoppingSamples.pricedItems.map { if (it.name == "Milk") it.copy(emoji = "🥛") else it },
                        ),
                        ShoppingModeActions(),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun showCombined() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { CombinedShoppingMode(ShoppingSamples.combinedState(), CombinedShoppingActions()) }
            }
        }
        compose.waitForIdle()
    }

    private val hasCustomActions =
        SemanticsMatcher("has custom actions") {
            it.config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .isNotEmpty()
        }

    /** The row's one element: what its name's merged node reads, in order, and whether it is selected. */
    private fun row(name: String): SemanticsNode = compose.onNode(hasText(name, substring = true) and hasCustomActions).fetchSemanticsNode()

    private fun SemanticsNode.words(): List<String> = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.actions(): List<String> = config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    @Test
    fun `shopping rows read their name, amount and collected state`() {
        showSolo()
        // Milk, still to get: name, note, amount (iOS reads its three texts together); no emoji; not selected; Collect.
        val milk = row("Milk")
        assertEquals(listOf("Milk", "Semi-skimmed", "2 L"), milk.words())
        assertNull(milk.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf("Collect"), milk.actions())

        compose.onNodeWithText("Show Collected (3)").performClick()
        // Bananas, collected: its amount, selected, and Mark Not Collected.
        val bananas = row("Bananas")
        assertEquals(listOf("Bananas", "1 kg"), bananas.words())
        assertEquals(true, bananas.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf("Mark Not Collected"), bananas.actions())
        // Sourdough has no amount or note: its name alone.
        assertEquals(listOf("Sourdough"), row("Sourdough").words())
    }

    @Test
    fun `merged shopping rows read their name, lists and amount, and collected state`() {
        showCombined()
        val milk = row("Milk")
        assertEquals(listOf("Collect"), milk.actions())
        assertNull(milk.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf("Milk", "Groceries, Party", "2 each"), milk.words())
        compose.onNodeWithText("Show Collected (1)").performClick()
        val crisps = row("Crisps")
        assertEquals(true, crisps.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf("Mark Not Collected"), crisps.actions())
    }
}
