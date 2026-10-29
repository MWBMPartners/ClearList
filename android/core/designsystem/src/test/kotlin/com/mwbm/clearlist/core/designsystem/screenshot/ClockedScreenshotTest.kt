package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.AddItemBar
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Components captured on a stopped clock, in each style and mode: buttons held down (the accent button and New list
 * shrink and fade as `.tactile` does, scale 0.96 and 90%, 0.3 s in) and the add bar, whose recording mic pulses for
 * ever, so it never settles for a capture that waits for it. Ripples are off here: Android's ripple draws
 * time-seeded sparkles, so no two captures of one would match.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ClockedScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun pressed() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalRippleConfiguration provides null) {
                    ComponentFrame(listBackground()) {
                        Caption("pressed: accent button · new list (where the tab bar has it)")
                        AccentButton("Sign In", onClick = {}, modifier = Modifier.padding(horizontal = 16.dp).testTag("accent"))
                        StyleTabBar(ClearlistTab.LISTS, onSelect = {}, onNewList = {})
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        // Two fingers at once, one per button, so one image shows both held.
        compose.onNodeWithTag("accent").performTouchInput { down(0, center) }
        // Native and Compact have no New list in the bar.
        if (compose.onAllNodesWithTag("new-list").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("new-list").performTouchInput { down(1, center) }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.captureRoot("src/test/screenshots/components/pressed/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun addBar() {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                val list = GalleryLists.loml.hex
                ComponentFrame(listBackground()) {
                    Caption("empty")
                    AddItemBar("", {}, {}, list)
                    Caption("typing a remembered item")
                    AddItemBar("Get engaged", {}, {}, list, liveEmoji = "💍")
                    Caption("recording")
                    AddItemBar("Milk, eggs", {}, {}, GalleryLists.groceries.hex, isRecording = true)
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.captureRoot("src/test/screenshots/components/add-bar/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}
