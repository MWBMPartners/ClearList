package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * More ▸ Icon & Colour over the gallery's LOML list in each style, light and dark, for review beside the iOS captures
 * in docs/ios-reference/components (`look-…`, the stock gallery's `-ClearlistGallery look`):
 * src/test/screenshots/look/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListLookScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    /** iOS `look-<style>-<mode>.png`: the sheet at its medium detent, Date ideas and Rose chosen. */
    @Test
    fun look() {
        val state = Gallery.state(Gallery.loml, Gallery.lomlItems)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides PopupSheetWindow) {
                    PhoneFrame(Gallery.loml) {
                        ListDetailScreen(
                            state,
                            ListDetailActions(onShare = {}, setListKind = {}, setListColour = {}),
                            panel = Gallery.panel(Gallery.loml, Gallery.lomlItems),
                            initialLookSheet = true,
                        )
                    }
                }
            }
        }
        compose.captureScreen("src/test/screenshots/look/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}
