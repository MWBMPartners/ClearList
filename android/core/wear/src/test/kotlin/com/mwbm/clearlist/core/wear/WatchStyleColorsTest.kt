package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.model.AppStyle
import kotlin.test.Test
import kotlin.test.assertEquals

/** The dark shades the wrist draws, pinned to docs/widgets/DESIGN.md §3.5 (the same values `ListColorsTest` pins on the phone). */
class WatchStyleColorsTest {
    private fun hex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

    /** §3.5: preset, `widgetFill` dark, `pastel` dark. */
    private val table =
        listOf(
            Triple("#2DD4BF", "#16524C", "#6CE1D2"),
            Triple("#FF6B6B", "#773536", "#FF9797"),
            Triple("#34C759", "#1A542A", "#71D88B"),
            Triple("#007AFF", "#054387", "#4DA2FF"),
            Triple("#5856D6", "#323172", "#8A89E2"),
            Triple("#FFCC00", "#584707", "#FFDB4D"),
            Triple("#FF2D55", "#861C31", "#FF6C88"),
            Triple("#AF52DE", "#5E2F77", "#C786E8"),
            Triple("#FF9500", "#6A4007", "#FFB54D"),
            Triple("#636366", "#37373A", "#929294"),
        )

    @Test
    fun `Tint's fill and Soft's pastel are the values the design pins`() {
        for ((preset, fill, pastel) in table) {
            assertEquals(fill, hex(WatchStyleColors.widgetFill(preset)), "widgetFill $preset")
            assertEquals(pastel, hex(WatchStyleColors.pastel(preset)), "pastel $preset")
        }
    }

    @Test
    fun `a ring is the list's own colour on Native, white on Ledger, and the style's shade otherwise`() {
        assertEquals("#34C759", hex(WatchStyleColors.ring("#34C759", AppStyle.NATIVE)))
        assertEquals("#FFFFFF", hex(WatchStyleColors.ring("#34C759", AppStyle.LEDGER)))
        assertEquals(hex(WatchStyleColors.pastel("#34C759")), hex(WatchStyleColors.ring("#34C759", AppStyle.SOFT)))
    }

    @Test
    fun `the dark tokens are the design system's`() {
        assertEquals("#232327", hex(WatchStyleColors.surface(AppStyle.SOFT)))
        assertEquals("#1A1A1E", hex(WatchStyleColors.surface(AppStyle.COMPACT)))
        assertEquals("#2A2A2A", hex(WatchStyleColors.separator(AppStyle.LEDGER)))
        // Native keeps watchOS's platter.
        assertEquals("#222223", hex(WatchStyleColors.surface(AppStyle.NATIVE)))
        assertEquals("#8E8E93", hex(WatchStyleColors.secondary(AppStyle.NATIVE)))
    }
}
