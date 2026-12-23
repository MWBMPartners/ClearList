package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG 2 contrast and the text that reads on a fill (iOS `RGB.contrast(with:)` and `RGB.textOnFill`). */
class ContrastTest {
    @Test
    fun `ratios are WCAG 2's`() {
        assertEquals(21.0, Contrast.ratio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, Contrast.ratio(Color(0xFF5856D6), Color(0xFF5856D6)), 1e-9)
        // The receipt scanner's bright teal on white (audit H1), and the deep teal that replaces it in light mode.
        assertEquals(1.86, Contrast.ratio(Color(0xFF2DD4BF), Color.White), 0.01)
        assertEquals(5.47, Contrast.ratio(Color(0xFF0F766E), Color.White), 0.01)
        // The order doesn't matter.
        assertEquals(Contrast.ratio(Color.White, Color(0xFF0F766E)), Contrast.ratio(Color(0xFF0F766E), Color.White), 1e-9)
    }

    @Test
    fun `text on a fill is white where white reads, else black`() {
        assertEquals(Color.White, Contrast.textOn(Color(0xFF0F766E)))
        assertEquals(Color.Black, Contrast.textOn(Color(0xFF2DD4BF)))
        assertEquals(Color.White, Contrast.textOn(Color.Black))
        assertEquals(Color.Black, Contrast.textOn(Color.White))
        // Either way it reads: the two cross at 4.58:1.
        for (grey in 0..255) {
            val fill = Color(grey, grey, grey)
            val ratio = Contrast.ratio(Contrast.textOn(fill), fill)
            assertTrue("grey $grey: $ratio", ratio >= Contrast.AA_TEXT)
        }
    }

    /** iOS `StyleTests.aSwitchThatIsOnShowsItsKnob`. */
    @Test
    fun `a switch that is on shows its white knob, and shows on its card`() {
        for (style in ClearlistStyle.entries) {
            for (dark in listOf(false, true)) {
                val colors = ClearlistColors.of(style, dark)
                val track = Contrast.underWhiteKnob(colors.accent)
                val knob = Contrast.ratio(Color.White, track)
                assertTrue("$style dark=$dark: the knob, $knob", knob >= 3)
                val card = Contrast.ratio(colors.surface, track)
                assertTrue("$style dark=$dark: the card, $card", card >= 3)
            }
        }
        // Any colour, a list's too; one that shows it already is left alone.
        for (grey in 0..255) assertTrue(Contrast.ratio(Color.White, Contrast.underWhiteKnob(Color(grey, grey, grey))) >= 3)
        assertEquals(Color(0xFF5856D6), Contrast.underWhiteKnob(Color(0xFF5856D6)))
    }

    /** iOS `StyleTests.theMainButtonsLabelReads`. */
    @Test
    fun `the main button's label reads in every style`() {
        for (style in ClearlistStyle.entries) {
            for (dark in listOf(false, true)) {
                val colors = ClearlistColors.of(style, dark)
                val ratio = Contrast.ratio(colors.onAccentFill, colors.accentFill)
                assertTrue("$style dark=$dark: $ratio", ratio >= Contrast.AA_TEXT)
            }
        }
    }
}
