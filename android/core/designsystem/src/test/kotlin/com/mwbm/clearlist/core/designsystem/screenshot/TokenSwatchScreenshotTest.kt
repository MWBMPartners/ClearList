package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Each style's tokens in light and dark (10 images in src/test/screenshots/token-swatch), for review beside the
 * iOS Lists screens in docs/ios-reference/styles. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class TokenSwatchScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun swatch() {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { TokenSwatch() } }
        compose.captureRoot("src/test/screenshots/token-swatch/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** A 360 dp-wide phone at 1.5×, small enough to keep images light in git, tall enough for the whole swatch. */
const val SCREENSHOT_QUALIFIERS: String = "w360dp-h880dp-hdpi"
