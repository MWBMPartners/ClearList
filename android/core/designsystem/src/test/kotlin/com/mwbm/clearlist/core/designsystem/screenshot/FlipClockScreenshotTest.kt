package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.CountdownPill
import com.mwbm.clearlist.core.designsystem.component.FlipClock
import com.mwbm.clearlist.core.designsystem.component.LiveFlipClock
import com.mwbm.clearlist.core.featureslogic.FlipClockFace
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

private val NOW: Instant = Instant.parse("2026-11-07T10:00:00Z")

/** The flip clock's states on the card colour a list screen draws it on (iOS testFlipClockCountdownShowsInEveryStyleAndAtLargeText). */
@Composable
private fun FlipClockStates(
    style: ClearlistStyle,
    rtl: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        ComponentFrame(listBackground()) {
            Caption("3 days 2 h 30 min · loml")
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                val date = NOW.plusSeconds(3 * 86_400L + 2 * 3_600 + 30 * 60 + 5)
                FlipClock(FlipClockFace.of(date, NOW)!!, tokens.listBaseColor(GalleryLists.loml.hex), 0.0, reduceMotion = false)
            }
            Caption("5 h 12 min 8 s · amber")
            Box(Modifier.padding(horizontal = 16.dp)) {
                val date = NOW.plusSeconds(5 * 3_600L + 12 * 60 + 8)
                FlipClock(FlipClockFace.of(date, NOW)!!, tokens.listBaseColor("#FFCC00"), 0.0, reduceMotion = false)
            }
            Caption("120 days · example")
            Box(Modifier.padding(horizontal = 16.dp)) {
                val date = NOW.plusSeconds(120 * 86_400L + 3_600)
                FlipClock(FlipClockFace.of(date, NOW)!!, tokens.listBaseColor(GalleryLists.example.hex), 0.0, reduceMotion = false)
            }
            Caption("live: this size draws the clock, or the pill past 1.5x text")
            Box(Modifier.padding(horizontal = 16.dp)) {
                LiveFlipClock(NOW.plusSeconds(5 * 3_600L + 12 * 60 + 8), tokens.listBaseColor(GalleryLists.weekend.hex), clock = { NOW })
            }
            Caption("the compact pill, for comparison")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CountdownPill("05:12:08", tokens.listBaseColor(GalleryLists.groceries.hex))
            }
        }
    }
}

/** Every style, light and dark, at the normal text size. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class FlipClockScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun flipClock() {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { FlipClockStates(style, rtl = false) } }
        compose.captureRoot("src/test/screenshots/components/flip-clock/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** Font scale 2.0: past the clock's limit, so the live clock gives way to the compact pill. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class FlipClockLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun flipClockAtFontScale2() {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { FlipClockStates(style, rtl = false) } }
        compose.captureRoot("src/test/screenshots/components/flip-clock-font-2/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = FlipClockScreenshotTest.cases()
    }
}

/** Right to left: the digits keep reading left to right, the frame's captions and padding mirror. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class FlipClockRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun flipClockRightToLeft() {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { FlipClockStates(style, rtl = true) } }
        compose.captureRoot("src/test/screenshots/components/flip-clock-rtl/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = FlipClockScreenshotTest.cases()
    }
}
