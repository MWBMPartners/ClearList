package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.FlipClockMotion
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Each digit card shows its digit once and whole: the top half is the top of one digit, the bottom half (7% darker) its
 * bottom (M3/M4 review item 1: both halves drew the middle band of the digit, so every card showed it doubled), and it
 * fits the card at the largest font scale the clock is drawn at (item 2: the size was scaled twice).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class FlipDigitCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val ink = Color(0xFF0A2A66)

    @Composable
    private fun Cards(digit: Int) {
        val fontSize = with(LocalDensity.current) { 30.sp.toDp() }
        val width: Dp = fontSize * 0.84f
        val height: Dp = fontSize * 1.18f
        Row(Modifier.padding(8.dp)) {
            Box(Modifier.testTag("card")) { FlipDigitCard(digit, ink, FlipClockMotion.FLIP, width, height, FLIP_CLOCK_FONT_SP) }
            Box(Modifier.padding(start = 8.dp).testTag("whole")) { CardFace(digit, ink, width, height, FLIP_CLOCK_FONT_SP) }
        }
    }

    private fun pixels(image: ImageBitmap): IntArray {
        val out = IntArray(image.width * image.height)
        image.readPixels(out, 0, 0, image.width, image.height)
        return out
    }

    private fun channel(
        argb: Int,
        shift: Int,
    ) = (argb shr shift) and 0xFF

    private fun near(
        a: Int,
        b: Int,
        tolerance: Int,
    ) = listOf(16, 8, 0).all { abs(channel(a, it) - channel(b, it)) <= tolerance }

    private fun darker(argb: Int): Int {
        fun mix(shift: Int) = (channel(argb, shift) * (1f - FlipClockInk.BOTTOM_HALF_DARKNESS)).toInt() shl shift
        return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }

    @Test
    fun `the top half is the top of the digit and the bottom half its bottom, so the digit is drawn once`() {
        var shown by mutableIntStateOf(7)
        compose.setContent { ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { Cards(shown) } }
        for (digit in listOf(7, 2, 5)) {
            shown = digit
            compose.waitForIdle()
            val card = compose.onNodeWithTag("card").captureToImage()
            val whole = compose.onNodeWithTag("whole").captureToImage()
            assertTrue(card.width == whole.width && card.height == whole.height)
            val a = pixels(card)
            val b = pixels(whole)
            val width = card.width
            val middle = card.height / 2
            var wrongTop = 0
            var wrongBottom = 0
            var inkRows = 0
            for (y in 0 until card.height) {
                if (abs(y - middle) <= 2) continue // the hinge
                for (x in 0 until width) {
                    val expected = if (y < middle) b[y * width + x] else darker(b[y * width + x])
                    if (!near(a[y * width + x], expected, 14)) {
                        if (y < middle) {
                            wrongTop++
                        } else {
                            wrongBottom++
                        }
                    }
                }
                if ((0 until width).any { x -> near(b[y * width + x], 0xFF0A2A66.toInt(), 40) }) inkRows++
            }
            assertTrue("digit $digit: its ink was not drawn", inkRows > 8)
            assertTrue("digit $digit: $wrongTop pixels of the top half differ from the top of one digit", wrongTop == 0)
            assertTrue("digit $digit: $wrongBottom pixels of the bottom half differ from the bottom of one digit", wrongBottom == 0)
        }
    }
}

/** At font scale 1.5, the largest the clock is drawn at, the digit still fits its card (it grew with the square before). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi", fontScale = 1.5f)
class FlipDigitCardFontScaleTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the digit fits its card at font scale 1_5`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) {
                val fontSize = with(LocalDensity.current) { 30.sp.toDp() }
                Box(Modifier.testTag("card")) { CardFace(8, Color.Black, fontSize * 0.84f, fontSize * 1.18f, FLIP_CLOCK_FONT_SP) }
            }
        }
        val card = compose.onNodeWithTag("card").getUnclippedBoundsInRoot()
        val digit = compose.onNodeWithText("8").getUnclippedBoundsInRoot()
        assertTrue(
            "digit ${digit.width} x ${digit.height} in card ${card.width} x ${card.height}",
            digit.width <= card.width && digit.height <= card.height,
        )
    }
}
