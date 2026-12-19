package com.mwbm.clearlist.feature.sharing

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "Code for a Watch" dialog (docs/widgets/DESIGN.md §8.6; OWNER REVIEW copy) over the owner's Share List sheet, in each style
 * and mode, with the code in 34 pt mono and 14:32 of its 15 minutes left, and a code that has run out
 * (src/test/screenshots/share/share-watchcode-<state>-<style>-<mode>.png). The row beside the invite links is ShareListScreenshotTest's.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class WatchCodeScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        secondsLeft: Long,
    ) {
        val state =
            ShareListSamples.owner().copy(
                watchCode =
                    WatchCodeUi(
                        available = true,
                        code = "ABCDE-FGHJK",
                        expiresAt = ShareListSamples.now.plusSeconds(secondsLeft),
                    ),
            )
        compose.showForCapture(style, dark) { Sheet(state, SheetDetent.Large) }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/share/share-watchcode-$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun counting() = capture("counting", 14 * 60 + 32)

    @Test
    fun expired() = capture("expired", -1)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
