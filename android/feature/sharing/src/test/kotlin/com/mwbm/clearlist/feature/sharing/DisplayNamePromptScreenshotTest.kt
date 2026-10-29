package com.mwbm.clearlist.feature.sharing

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The name prompt in each style, light and dark: src/test/screenshots/name/name-<style>-<mode>.png beside
 * docs/ios-reference/components/name-<style>-<mode>.png (iOS's prompt over the share sheet, from the debug gallery
 * patch tools/ios_gallery_sharing.patch). Here it shows over the style's canvas; the share sheet under it is M8d's.
 * `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class DisplayNamePromptScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun prompt() {
        compose.showForCapture(style, dark) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                PhoneFrame {}
                DisplayNamePromptSheet(DisplayNamePrompter.Prompt(1, ""), onEdited = {}, onSave = {}, onDismissed = {})
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/name/name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
