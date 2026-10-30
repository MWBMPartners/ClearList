package com.mwbm.clearlist.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Shopping in each style, light and dark (src/test/screenshots/shopping/<state>-<style>-<mode>.png), beside the iOS
 * references docs/ios-reference/components/<state>-<style>-<mode>.png with the same gallery data: shopping mode
 * (`shopping`), with prices, a budget, a learned route and the collected rows open (`shopping-basket`), the summary
 * after Done Shopping (`shopping-summary`), the Start Shopping sheet (`combine`), and with tools/ios_gallery_combined.patch's
 * second grocery list chosen under Combine With at both detents (`combine-two`, `combine-two-large`), combined shopping
 * mode (`combined`) and its summary (`combined-summary`), and tools/ios_gallery_stores.patch's "Save Store Location?" over
 * the summary (`save-store`). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShoppingScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/shopping/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `shopping-*`: Groceries, 3 of 4 collected, Milk left in Dairy & Eggs. */
    @Test
    fun shopping() {
        compose.showForCapture(style, dark) { ShoppingMode(ShoppingSamples.state(), ShoppingModeActions()) }
        capture("shopping")
    }

    /** iOS `shopping-basket-*`: £6.45 of £40 in the basket, "Sorted by your usual path", the collected rows open. */
    @Test
    fun basket() {
        compose.showForCapture(style, dark) {
            ShoppingMode(
                ShoppingSamples.state(ShoppingSamples.groceries.copy(budget = 40.0), ShoppingSamples.pricedItems, ShoppingSamples.route),
                ShoppingModeActions(),
                initialShowCollected = true,
            )
        }
        capture("shopping-basket")
    }

    /** iOS `shopping-summary-*`: "3 of 4 items collected", Scan Receipt (a grocery list), Finish and Keep Shopping. */
    @Test
    fun summary() {
        compose.showForCapture(style, dark) {
            ShoppingMode(
                ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false)),
                ShoppingModeActions(scanReceipt = {}),
            )
        }
        capture("shopping-summary")
    }

    /**
     * iOS `save-store-*` (tools/ios_gallery_stores.patch): "Save Store Location?" over the summary after Finish, nothing
     * typed, Save off. The prompt is drawn in place over a dim, as a dialog window centres it.
     */
    @Test
    fun saveStore() {
        compose.showForCapture(style, dark) {
            CompositionLocalProvider(LocalPromptWindow provides CenteredPrompts) {
                ShoppingMode(
                    ShoppingSamples
                        .state(
                            summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false),
                        ).copy(savingStore = true),
                    ShoppingModeActions(scanReceipt = {}),
                )
            }
        }
        capture("save-store")
    }

    /** iOS `combine-*`: the Start Shopping sheet at its medium detent, the current list locked. */
    @Test
    fun combine() {
        compose.showForCapture(style, dark) {
            Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))
            StartShoppingSheet(ShoppingSamples.startState(), onStartSolo = {}, onStartCombined = {}, onToggle = {}, onDismiss = {})
        }
        capture("combine")
    }

    /** iOS `combine-two-*`: the sheet with Party under Combine With, chosen: Start Combined and "Just Groceries". */
    @Test
    fun combineTwo() {
        compose.showForCapture(style, dark) {
            Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))
            StartShoppingSheet(ShoppingSamples.combineState(), onStartSolo = {}, onStartCombined = {}, onToggle = {}, onDismiss = {})
        }
        capture("combine-two")
    }

    /** iOS `combine-two-large-*`: the same sheet at its large detent, the merge rule and the Summary in view. */
    @Test
    fun combineTwoLarge() {
        compose.showForCapture(style, dark) {
            Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))
            StartShoppingSheet(
                ShoppingSamples.combineState(),
                onStartSolo = {},
                onStartCombined = {},
                onToggle = {},
                onDismiss = {},
                initialDetent = SheetDetent.Large,
            )
        }
        capture("combine-two-large")
    }

    /** iOS `combined-*`: Groceries and Party shopped together, 1 of 3, Milk merged from both, Crisps collected. */
    @Test
    fun combined() {
        compose.showForCapture(style, dark) { CombinedShoppingMode(ShoppingSamples.combinedState(), CombinedShoppingActions()) }
        capture("combined")
    }

    /** iOS `combined-summary-*`: 🎉, "Shopping Complete!", "1 of 3 items collected", "From 2 lists". */
    @Test
    fun combinedSummary() {
        compose.showForCapture(
            style,
            dark,
        ) { CombinedShoppingMode(ShoppingSamples.combinedState(summary = true), CombinedShoppingActions()) }
        capture("combined-summary")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * Shopping's other states in each style, light (no iOS reference: the gallery can't show them): rows with chosen
 * emoji, notes and amounts; a row just collected, washed green; a shared list's "Tell everyone you're shopping" and
 * "Everyone knows you're shopping"; a permanent list's summary note; the summary's Scan Receipt; combined shopping
 * with its collected rows open and a row just collected; and the combined summary's note for a permanent list.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShoppingStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/shopping/$name-${style.raw}-light.png")
    }

    @Test
    fun emoji() {
        compose.showForCapture(style, dark = false) {
            ShoppingMode(
                ShoppingSamples.state(items = ShoppingSamples.emojiItems, remembered = ShoppingSamples.emojiRemembered),
                ShoppingModeActions(),
            )
        }
        capture("emoji")
    }

    @Test
    fun flashing() {
        val bananas = ShoppingSamples.emojiItems.first()
        val items = listOf(bananas.copy(isChecked = true, checkedAt = ShoppingSamples.NOW)) + ShoppingSamples.emojiItems.drop(1)
        compose.showForCapture(style, dark = false) {
            ShoppingMode(
                ShoppingSamples.state(items = items, flashing = setOf(bananas.id), remembered = ShoppingSamples.emojiRemembered),
                ShoppingModeActions(),
            )
        }
        capture("flashing")
    }

    @Test
    fun tellEveryone() {
        compose.showForCapture(
            style,
            dark = false,
        ) { ShoppingMode(ShoppingSamples.state(ShoppingSamples.sharedGroceries), ShoppingModeActions()) }
        capture("tell-everyone")
    }

    @Test
    fun everyoneKnows() {
        compose.showForCapture(style, dark = false) {
            ShoppingMode(ShoppingSamples.state(ShoppingSamples.sharedGroceries, told = true), ShoppingModeActions())
        }
        capture("everyone-knows")
    }

    @Test
    fun permanentSummary() {
        compose.showForCapture(style, dark = false) {
            ShoppingMode(
                ShoppingSamples.state(
                    ShoppingSamples.groceries.copy(isPermanent = true),
                    summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = true),
                ),
                ShoppingModeActions(scanReceipt = {}),
            )
        }
        capture("summary-permanent")
    }

    @Test
    fun scanReceipt() {
        compose.showForCapture(style, dark = false) {
            ShoppingMode(
                ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false)),
                ShoppingModeActions(scanReceipt = {}),
            )
        }
        capture("summary-scan-receipt")
    }

    /** Combined shopping with the collected rows open and Lemonade just collected, washed green. */
    @Test
    fun combinedCollected() {
        compose.showForCapture(style, dark = false) {
            CombinedShoppingMode(
                ShoppingSamples.combinedState(collect = listOf("Crisps", "Lemonade"), flashing = setOf("8:lemonadeeach")),
                CombinedShoppingActions(),
                initialShowCollected = true,
            )
        }
        capture("combined-collected")
    }

    /** The combined summary when Finish will clear a permanent list. */
    @Test
    fun combinedSummaryPermanent() {
        compose.showForCapture(style, dark = false) {
            CombinedShoppingMode(
                ShoppingSamples.combinedState(
                    lists =
                        listOf(
                            ShoppingSamples.groceries.copy(isPermanent = true) to ShoppingSamples.items,
                            ShoppingSamples.party to ShoppingSamples.partyItems,
                        ),
                    summary = true,
                ),
                CombinedShoppingActions(),
            )
        }
        capture("combined-summary-permanent")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf<Any>(it) }
    }
}
