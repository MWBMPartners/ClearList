package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * Orange as text on a bill (iOS `BillEditorFormTests.warningTextHasAtLeast4Point5ToOneOnTheRowAndOnWhite`,
 * ClearlistTests/BillEditorFormTests.swift:447-472; `WarningTextColor`, UtilitiesExtensions.swift:98-109): #B35300 in light
 * mode reads at 4.5:1 on white and on the 12% orange row highlight, while the bright orange stays for fills and bars.
 */
class WarningTextTest {
    private fun hex(text: String): Color = Color(0xFF000000 or text.removePrefix("#").toLong(16))

    private fun ratio(
        a: Color,
        b: Color,
    ): Double {
        val x = srgbLuminance(a)
        val y = srgbLuminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    private fun srgbLuminance(color: Color): Double {
        fun channel(value: Float): Double = value.toDouble().let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    @Test
    fun `warning text has at least 4 point 5 to one on the row and on white`() {
        val text = hex(WarningText.LIGHT_HEX)
        val white = Color.White
        val orange = Color(255, 149, 0)
        // The 12% highlight on a white card: 255 · 0.88 + {255, 149, 0} · 0.12.
        val row = Color(255, 242, 224)
        assertTrue("on the highlighted row: ${ratio(text, row)}", ratio(text, row) >= 4.5)
        assertTrue("on white: ${ratio(text, white)}", ratio(text, white) >= 4.5)
        assertTrue("the bright orange stays for non-text accents only", ratio(orange, row) < 3)
    }

    @Test
    fun `the hexes are iOS's`() {
        assertEquals("#B35300", WarningText.LIGHT_HEX)
        assertEquals("#FF9F0A", WarningText.DARK_HEX)
        assertTrue("dark mode keeps the system orange, bright on a dark row", Color(0xFFFF9F0A).luminance() > 0.4f)
    }
}
