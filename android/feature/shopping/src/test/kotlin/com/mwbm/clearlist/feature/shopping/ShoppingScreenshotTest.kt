package com.mwbm.clearlist.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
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
 * after Done Shopping (`shopping-summary`), and the Start Shopping sheet (`combine`). `check` compares them pixel for
 * pixel.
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
        compose.onRoot().captureRoboImage("src/test/screenshots/shopping/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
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

    /**
     * iOS `shopping-summary-*`: "3 of 4 items collected", Finish and Keep Shopping. iOS also offers Scan Receipt on a
     * grocery list; Android shows it once the receipt scanner exists (M11b), as `summary-scan-receipt` draws it.
     */
    @Test
    fun summary() {
        compose.showForCapture(style, dark) {
            ShoppingMode(
                ShoppingSamples.state(summary = ShoppingSummary(3, 4, isGrocery = true, clearsCollected = false)),
                ShoppingModeActions(),
            )
        }
        capture("shopping-summary")
    }

    /** iOS `combine-*`: the Start Shopping sheet at its medium detent, the current list locked. */
    @Test
    fun combine() {
        compose.showForCapture(style, dark) {
            Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))
            StartShoppingSheet(ShoppingSamples.startState(), onStartSolo = {}, onDismiss = {})
        }
        capture("combine")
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
 * "Everyone knows you're shopping"; a permanent list's summary note; and the summary's Scan Receipt.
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
        compose.onRoot().captureRoboImage("src/test/screenshots/shopping/$name-${style.raw}-light.png")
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
                ShoppingModeActions(),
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

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf<Any>(it) }
    }
}
