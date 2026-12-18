package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ItemRow
import com.mwbm.clearlist.core.designsystem.component.ItemSecondLine
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A tick waiting for an admin on the list's own item row (docs/groups/DESIGN.md D33, §5.3 8) in each style, light and dark
 * (src/test/screenshots/groups/item-row-pending-<style>-<mode>.png): an open item, a ticked one, and a pending one with its dashed
 * ring, clock and "Waiting for approval · Alex". `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class PendingItemRowScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun rows() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    Spacer(Modifier.height(62.dp))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        ItemRow("Milk", false, "#34C759", {}, emoji = "🥛")
                        ItemRow("Bread", true, "#34C759", {}, emoji = "🍞")
                        ItemRow(
                            "Take out the bins",
                            false,
                            "#34C759",
                            {},
                            emoji = "🗑️",
                            isPending = true,
                            secondLine = ItemSecondLine.Waiting("Waiting for approval · Alex"),
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/groups/item-row-pending-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
