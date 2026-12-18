package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.RangeCalendar
import com.mwbm.clearlist.core.designsystem.component.formCardColor
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The range calendar (iOS `RangeCalendar`, as a trip's dates sheet shows it) in each style, light and dark: a range picked, and a
 * first day waiting for the last. src/test/screenshots/range-calendar/<state>-<style>-<mode>.png; `check` compares them pixel for pixel
 * (docs/STYLE_COVERAGE.md).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class RangeCalendarScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        initial: DateRangePick,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                var pick by remember { mutableStateOf(initial) }
                Column(Modifier.background(ClearlistTheme.colors.canvas).width(360.dp).padding(16.dp)) {
                    Column(Modifier.background(formCardColor()).padding(8.dp)) {
                        RangeCalendar(pick = pick, onPick = { pick = it }, today = "2026-06-04")
                    }
                }
            }
        }
        compose.captureRoot("src/test/screenshots/range-calendar/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun range() = capture("range", DateRangePick(first = "2026-06-03", last = "2026-06-06"))

    @Test
    fun awaitingLast() = capture("awaiting-last", DateRangePick(first = "2026-06-10"))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}
