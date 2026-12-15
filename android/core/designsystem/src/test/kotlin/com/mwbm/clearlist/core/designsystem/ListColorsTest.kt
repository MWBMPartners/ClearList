package com.mwbm.clearlist.core.designsystem

import com.mwbm.clearlist.core.model.AccentColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A list's colour in each style (iOS `RGB` and `ListColors`, UtilitiesStyle.swift:257-394). */
class ListColorsTest {
    /** Port of StyleTests `hexColoursParseMixAndPrint`. */
    @Test
    fun `hex colours parse mix and print`() {
        val rose = Rgb.fromHex("#FF2D55")
        assertEquals("#FF2D55", rose.hex)
        assertEquals(rose, Rgb.fromHex("FF2D55"))
        assertEquals("#FFFFFF", rose.mixed(Rgb.WHITE, 1.0).hex)
        assertEquals("#FF2D55", rose.mixed(Rgb.BLACK, 0.0).hex)
        assertEquals("#808080", Rgb.fromHex("#000000").mixed(Rgb.WHITE, 0.5).hex)
        // Anything unreadable is mid grey rather than a crash.
        assertEquals("#808080", Rgb.fromHex("not a colour").hex)
        assertEquals("#808080", Rgb.fromHex("#12345").hex)
    }

    @Test
    fun `only ascii hex digits read, as Swift's UInt32 radix 16`() {
        assertEquals("#808080", Rgb.fromHex("#ＦＦ2D55").hex)
        assertEquals("#808080", Rgb.fromHex("#١٢٣٤٥٦").hex)
        assertEquals("#808080", Rgb.fromHex("#GG2D55").hex)
        assertEquals("#FF2D55", Rgb.fromHex("  #ff2d55 ").hex)
    }

    @Test
    fun `half a step rounds up, as Swift's rounded() does`() {
        assertEquals("#010000", Rgb(0.5 / 255, 0.0, 0.0).hex)
        assertEquals("#FF0000", Rgb(1.5, -0.2, 0.0).hex)
    }

    /** Port of StyleTests `ledgerListColourIsItsButtonColour`. */
    @Test
    fun `ledger list colour is its button colour`() {
        for (dark in listOf(false, true)) {
            assertEquals(
                ClearlistColors.of(ClearlistStyle.LEDGER, dark).accent,
                ListColors.of("#FF2D55", ClearlistStyle.LEDGER, dark).base,
            )
            assertNotEquals(
                ClearlistColors.of(ClearlistStyle.TINT, dark).accent,
                ListColors.of("#FF2D55", ClearlistStyle.TINT, dark).base,
            )
        }
    }

    private fun shades(
        hex: String,
        style: ClearlistStyle,
        dark: Boolean,
    ): Map<String, String> =
        with(ListColors.of(hex, style, dark)) {
            mapOf("base" to base, "tile" to tile, "wash" to wash, "ink" to ink, "title" to title, "onTile" to onTile)
                .mapValues { it.value.hex() }
        }

    // Expected shades worked out independently from the Swift formulas (UtilitiesStyle.swift:281-344).
    private val rose =
        mapOf(
            ClearlistStyle.NATIVE to
                mapOf(
                    "base" to ("#C72342" to "#FF4D6F"),
                    "tile" to ("#C72342" to "#D12546"),
                    "wash" to ("#FFE6EB" to "#491F29"),
                    "ink" to ("#8C192F" to "#FF96AA"),
                    "title" to ("#B3203C" to "#FF5777"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
            ClearlistStyle.LEDGER to
                mapOf(
                    "base" to ("#111111" to "#EDEDED"),
                    "tile" to ("#111111" to "#EDEDED"),
                    "wash" to ("#F2F2F0" to "#1C1C1C"),
                    "ink" to ("#111111" to "#EDEDED"),
                    "title" to ("#111111" to "#EDEDED"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
            ClearlistStyle.TINT to
                mapOf(
                    "base" to ("#B8203D" to "#FF5374"),
                    "tile" to ("#B8203D" to "#FF5374"),
                    "wash" to ("#FFEAEE" to "#381620"),
                    "ink" to ("#7F2B3E" to "#FFABBB"),
                    "title" to ("#17171C" to "#F2F2F5"),
                    "onTile" to ("#FFFFFF" to "#26070D"),
                ),
            ClearlistStyle.SOFT to
                mapOf(
                    "base" to ("#CC2444" to "#FF6C88"),
                    "tile" to ("#CC2444" to "#FF6C88"),
                    "wash" to ("#FFE6EB" to "#5A2633"),
                    "ink" to ("#80172B" to "#FFA1B3"),
                    "title" to ("#1E1E24" to "#EFEFF2"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
            ClearlistStyle.COMPACT to
                mapOf(
                    "base" to ("#CC2444" to "#FF5777"),
                    "tile" to ("#CC2444" to "#FF5777"),
                    "wash" to ("#FFE6EB" to "#411721"),
                    "ink" to ("#80172B" to "#FF96AA"),
                    "title" to ("#16161A" to "#ECECEF"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
        )

    private val emerald =
        mapOf(
            ClearlistStyle.NATIVE to
                mapOf(
                    "base" to ("#299B45" to "#52CF72"),
                    "tile" to ("#299B45" to "#2BA349"),
                    "wash" to ("#E7F8EB" to "#213E2A"),
                    "ink" to ("#1D6D31" to "#9AE3AC"),
                    "title" to ("#248B3E" to "#5DD27A"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
            ClearlistStyle.TINT to
                mapOf(
                    "base" to ("#258F40" to "#59D177"),
                    "tile" to ("#258F40" to "#59D177"),
                    "wash" to ("#EBF9EE" to "#172F21"),
                    "ink" to ("#2E693F" to "#AEE9BD"),
                    "title" to ("#17171C" to "#F2F2F5"),
                    "onTile" to ("#FFFFFF" to "#081E0D"),
                ),
            ClearlistStyle.SOFT to
                mapOf(
                    "base" to ("#2A9F47" to "#71D88B"),
                    "tile" to ("#2A9F47" to "#71D88B"),
                    "wash" to ("#E7F8EB" to "#274C34"),
                    "ink" to ("#1A642D" to "#A4E6B4"),
                    "title" to ("#1E1E24" to "#EFEFF2"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
            ClearlistStyle.COMPACT to
                mapOf(
                    "base" to ("#2A9F47" to "#5DD27A"),
                    "tile" to ("#2A9F47" to "#5DD27A"),
                    "wash" to ("#E7F8EB" to "#193622"),
                    "ink" to ("#1A642D" to "#9AE3AC"),
                    "title" to ("#16161A" to "#ECECEF"),
                    "onTile" to ("#FFFFFF" to "#FFFFFF"),
                ),
        )

    @Test
    fun `a list colour's shades in every style and mode`() {
        for ((hex, table) in listOf("#FF2D55" to rose, "#34C759" to emerald)) {
            for ((style, expected) in table) {
                assertEquals("$hex ${style.raw} light", expected.mapValues { it.value.first }, shades(hex, style, false))
                assertEquals("$hex ${style.raw} dark", expected.mapValues { it.value.second }, shades(hex, style, true))
            }
        }
    }

    @Test
    fun `the base shade alone matches the full palette`() {
        for (preset in AccentColors.presets) {
            for (style in ClearlistStyle.entries) {
                for (dark in listOf(false, true)) {
                    assertEquals(ListColors.of(preset.hex, style, dark).base, ListColors.baseColor(preset.hex, style, dark))
                    assertEquals(ClearlistTokens.of(style, dark).listBaseColor(preset.hex), ListColors.baseColor(preset.hex, style, dark))
                }
            }
        }
    }

    @Test
    fun `list accent presets are the iOS palette`() {
        assertEquals(
            listOf(
                "#2DD4BF" to "Teal",
                "#FF6B6B" to "Coral",
                "#34C759" to "Emerald",
                "#007AFF" to "Blue",
                "#5856D6" to "Indigo",
                "#FFCC00" to "Amber",
                "#FF2D55" to "Rose",
                "#AF52DE" to "Violet",
                "#FF9500" to "Orange",
                "#636366" to "Slate",
            ),
            ClearlistTokens.listAccentPresets.map { it.hex to it.label },
        )
    }

    /**
     * Text on a filled list colour (iOS `ListColors.onBase`): white where it reads, else black, so every preset reaches
     * WCAG AA in every style and mode. White alone was 2.4-4.4:1 on light colours, and under 4.5:1 on every dark-mode base.
     */
    @Test
    fun `text on a list colour's base reads at 4,5 to 1`() {
        for (preset in AccentColors.presets) {
            for (style in ClearlistStyle.entries) {
                for (dark in listOf(false, true)) {
                    val colors = ListColors.of(preset.hex, style, dark)
                    assertEquals(ListColors.onBase(preset.hex, style, dark), colors.onBase)
                    val ratio = Contrast.ratio(colors.onBase, colors.base)
                    assertTrue("${preset.hex} $style dark=$dark: $ratio", ratio >= Contrast.AA_TEXT)
                }
            }
        }
    }

    @Test
    fun `white on a dark base, black on a light one, Ledger's inverse ink`() {
        assertEquals("#FFFFFF", ListColors.of("#007AFF", ClearlistStyle.NATIVE, false).onBase.hex())
        assertEquals("#000000", ListColors.of("#2DD4BF", ClearlistStyle.NATIVE, false).onBase.hex())
        assertEquals("#000000", ListColors.of("#FFCC00", ClearlistStyle.NATIVE, false).onBase.hex())
        // Dark mode lightens every base past where white reads.
        assertEquals("#000000", ListColors.of("#007AFF", ClearlistStyle.NATIVE, true).onBase.hex())
        for (dark in listOf(false, true)) {
            val ledger = ListColors.of("#2DD4BF", ClearlistStyle.LEDGER, dark)
            assertEquals(ClearlistColors.of(ClearlistStyle.LEDGER, dark).onCta, ledger.onBase)
        }
    }

    @Test
    fun `text on a list colour is white, or Ledger's inverse ink`() {
        for (dark in listOf(false, true)) {
            assertEquals(ClearlistColors.of(ClearlistStyle.LEDGER, dark).onCta, ClearlistTokens.of(ClearlistStyle.LEDGER, dark).onListColor)
            for (style in ClearlistStyle.entries - ClearlistStyle.LEDGER) {
                assertEquals("#FFFFFF", ClearlistTokens.of(style, dark).onListColor.hex())
            }
        }
    }
}
