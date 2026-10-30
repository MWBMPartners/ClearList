package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * UIKit's system colours as tools/print_ios_system_colors.swift printed them from the iOS 26.2 simulator
 * ("#RRGGBB a=alpha", light then dark).
 */
class SystemColorsTest {
    private fun Color.uikit(): String {
        val argb = toArgb()
        return "#%06X a=%.3f".format(Locale.ROOT, argb and 0xFFFFFF, (argb ushr 24) / 255.0)
    }

    private fun table(colors: SystemColors) =
        mapOf(
            "systemBlue" to colors.blue,
            "systemGreen" to colors.green,
            "systemOrange" to colors.orange,
            "systemRed" to colors.red,
            "systemTeal" to colors.teal,
            "systemGray" to colors.gray,
            "systemYellow" to colors.yellow,
            "systemGray3" to colors.gray3,
            "systemGray4" to colors.gray4,
            "systemFill" to colors.fill,
            "placeholderText" to colors.placeholder,
        ).mapValues { it.value.uikit() }

    @Test
    fun `system colours are the iOS 26 simulator's`() {
        // The tool's output, light and dark, with alphas to the nearest byte (systemFill's dark 0.360 is 92/255).
        val printed =
            mapOf(
                "systemBlue" to ("#0088FF a=1.000" to "#0091FF a=1.000"),
                "systemGreen" to ("#34C759 a=1.000" to "#30D158 a=1.000"),
                "systemOrange" to ("#FF8D28 a=1.000" to "#FF9230 a=1.000"),
                "systemRed" to ("#FF383C a=1.000" to "#FF4245 a=1.000"),
                "systemTeal" to ("#00C3D0 a=1.000" to "#00D2E0 a=1.000"),
                "systemGray" to ("#8E8E93 a=1.000" to "#8E8E93 a=1.000"),
                // Measured for M12o's AI hint on the iOS 26.5 simulator.
                "systemYellow" to ("#FFCC00 a=1.000" to "#FFD600 a=1.000"),
                "systemGray3" to ("#C7C7CC a=1.000" to "#48484A a=1.000"),
                "systemGray4" to ("#D1D1D6 a=1.000" to "#3A3A3C a=1.000"),
                "systemFill" to ("#787880 a=0.200" to "#787880 a=0.361"),
                "placeholderText" to ("#3C3C43 a=0.298" to "#EBEBF5 a=0.298"),
            )
        assertEquals(printed.mapValues { it.value.first }, table(SystemColors.of(darkMode = false)))
        assertEquals(printed.mapValues { it.value.second }, table(SystemColors.of(darkMode = true)))
    }
}
