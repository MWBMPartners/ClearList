package com.mwbm.clearlist.core.designsystem

import com.mwbm.clearlist.core.designsystem.type.AppFont
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every style's colour tokens, light and dark, against iOS `Theme` (UtilitiesStyle.swift:408-531). */
class ClearlistColorsTest {
    private fun tokens(colors: ClearlistColors): Map<String, String> =
        with(colors) {
            mapOf(
                "canvas" to canvas,
                "surface" to surface,
                "field" to field,
                "addBar" to addBar,
                "separator" to separator,
                "rule" to rule,
                "text" to text,
                "textSecondary" to textSecondary,
                "textTertiary" to textTertiary,
                "accent" to accent,
                "accentFill" to accentFill,
                "onAccentFill" to onAccentFill,
                "cta" to cta,
                "onCTA" to onCta,
                "selection" to selection,
                "onSelection" to onSelection,
                "track" to track,
            ).mapValues { it.value.hex() }
        }

    private fun assertStyle(
        style: ClearlistStyle,
        expected: Map<String, Pair<String, String>>,
    ) {
        assertEquals(expected.mapValues { it.value.first }, tokens(ClearlistColors.of(style, darkMode = false)))
        assertEquals(expected.mapValues { it.value.second }, tokens(ClearlistColors.of(style, darkMode = true)))
    }

    @Test
    fun `native colours`() =
        assertStyle(
            ClearlistStyle.NATIVE,
            mapOf(
                "canvas" to ("#F2F2F7" to "#000000"),
                "surface" to ("#FFFFFF" to "#1C1C1E"),
                "field" to ("#F2F2F7" to "#2C2C2E"),
                "addBar" to ("#F2F2F7" to "#1C1C1E"),
                "separator" to ("#E5E5EA" to "#38383A"),
                "rule" to ("#E5E5EA" to "#38383A"),
                "text" to ("#000000" to "#FFFFFF"),
                "textSecondary" to ("#6C6C70" to "#8E8E93"),
                "textTertiary" to ("#6E6E73" to "#8A8A8E"),
                "accent" to ("#5856D6" to "#8C8CFF"),
                "accentFill" to ("#5856D6" to "#8C8CFF"),
                "onAccentFill" to ("#FFFFFF" to "#000000"),
                "cta" to ("#5856D6" to "#8C8CFF"),
                "onCTA" to ("#FFFFFF" to "#000000"),
                "selection" to ("#5856D6" to "#8C8CFF"),
                "onSelection" to ("#FFFFFF" to "#000000"),
                "track" to ("#E5E5EA" to "#38383A"),
            ),
        )

    @Test
    fun `ledger colours`() =
        assertStyle(
            ClearlistStyle.LEDGER,
            mapOf(
                "canvas" to ("#FFFFFF" to "#111111"),
                "surface" to ("#FFFFFF" to "#111111"),
                "field" to ("#F2F2F0" to "#1E1E1E"),
                "addBar" to ("#FFFFFF" to "#111111"),
                "separator" to ("#E4E4E2" to "#2A2A2A"),
                "rule" to ("#111111" to "#EDEDED"),
                "text" to ("#111111" to "#EDEDED"),
                "textSecondary" to ("#5E5E5E" to "#A3A3A3"),
                "textTertiary" to ("#767674" to "#7C7C7C"),
                "accent" to ("#111111" to "#EDEDED"),
                "accentFill" to ("#111111" to "#EDEDED"),
                "onAccentFill" to ("#FFFFFF" to "#111111"),
                "cta" to ("#111111" to "#EDEDED"),
                "onCTA" to ("#FFFFFF" to "#111111"),
                "selection" to ("#111111" to "#EDEDED"),
                "onSelection" to ("#FFFFFF" to "#111111"),
                "track" to ("#E4E4E2" to "#2A2A2A"),
            ),
        )

    @Test
    fun `tint colours`() =
        assertStyle(
            ClearlistStyle.TINT,
            mapOf(
                "canvas" to ("#FFFFFF" to "#121216"),
                "surface" to ("#FFFFFF" to "#18181D"),
                "field" to ("#F4F4F6" to "#232329"),
                "addBar" to ("#F4F4F6" to "#232329"),
                "separator" to ("#F0F0F3" to "#26262C"),
                "rule" to ("#F0F0F3" to "#26262C"),
                "text" to ("#17171C" to "#F2F2F5"),
                "textSecondary" to ("#62626C" to "#A6A6B0"),
                "textTertiary" to ("#6E6E78" to "#868690"),
                "accent" to ("#17171C" to "#F2F2F5"),
                "accentFill" to ("#17171C" to "#F2F2F5"),
                "onAccentFill" to ("#FFFFFF" to "#121216"),
                "cta" to ("#17171C" to "#F2F2F5"),
                "onCTA" to ("#FFFFFF" to "#121216"),
                "selection" to ("#17171C" to "#F2F2F5"),
                "onSelection" to ("#FFFFFF" to "#121216"),
                "track" to ("#F0F0F3" to "#26262C"),
            ),
        )

    @Test
    fun `soft colours`() =
        assertStyle(
            ClearlistStyle.SOFT,
            mapOf(
                "canvas" to ("#F4F3F0" to "#18181B"),
                "surface" to ("#FFFFFF" to "#232327"),
                "field" to ("#F4F3F0" to "#2E2E33"),
                "addBar" to ("#FFFFFF" to "#232327"),
                "separator" to ("#EDEBE6" to "#2E2E33"),
                "rule" to ("#EDEBE6" to "#2E2E33"),
                "text" to ("#1E1E24" to "#EFEFF2"),
                "textSecondary" to ("#6B6A70" to "#A1A0A8"),
                "textTertiary" to ("#6E6D73" to "#8E8D95"),
                "accent" to ("#5050D0" to "#9C9CF5"),
                "accentFill" to ("#5050D0" to "#9C9CF5"),
                "onAccentFill" to ("#FFFFFF" to "#15152A"),
                "cta" to ("#5050D0" to "#9C9CF5"),
                "onCTA" to ("#FFFFFF" to "#15152A"),
                "selection" to ("#EEEEFB" to "#2F2F4C"),
                "onSelection" to ("#3E3EA8" to "#CFCFFF"),
                "track" to ("#EDEBE6" to "#333338"),
            ),
        )

    @Test
    fun `compact colours`() =
        assertStyle(
            ClearlistStyle.COMPACT,
            mapOf(
                "canvas" to ("#FAFAFB" to "#121214"),
                "surface" to ("#FFFFFF" to "#1A1A1E"),
                "field" to ("#ECECF0" to "#1C1C20"),
                "addBar" to ("#FFFFFF" to "#1C1C20"),
                "separator" to ("#E2E2E7" to "#2A2A30"),
                "rule" to ("#E2E2E7" to "#2A2A30"),
                "text" to ("#16161A" to "#ECECEF"),
                "textSecondary" to ("#55555E" to "#A0A0A8"),
                "textTertiary" to ("#6A6A74" to "#8C8C96"),
                "accent" to ("#9A6100" to "#F5B544"),
                "accentFill" to ("#F2B13C" to "#F5B544"),
                "onAccentFill" to ("#16161A" to "#121214"),
                "cta" to ("#16161A" to "#ECECEF"),
                "onCTA" to ("#FFFFFF" to "#121214"),
                "selection" to ("#FFFFFF" to "#2A2A30"),
                "onSelection" to ("#16161A" to "#ECECEF"),
                "track" to ("#E6E6EB" to "#24242A"),
            ),
        )

    /**
     * The grey and accent text reads (WCAG AA, 4.5:1) on the canvas and on a card, in every style and mode: Native's and
     * Soft's tertiary grey were 3.1-4.0:1, Compact's amber links 4.3-4.4:1 (audit H4, M13).
     */
    @Test
    fun `secondary, tertiary and accent text read on the canvas and on a card`() {
        for (style in ClearlistStyle.entries) {
            for (dark in listOf(false, true)) {
                val colors = ClearlistColors.of(style, dark)
                val texts =
                    listOf("textSecondary" to colors.textSecondary, "textTertiary" to colors.textTertiary, "accent" to colors.accent)
                for ((name, text) in texts) {
                    for ((ground, fill) in listOf("canvas" to colors.canvas, "surface" to colors.surface)) {
                        val ratio = Contrast.ratio(text, fill)
                        assertTrue("$style dark=$dark $name on $ground: $ratio", ratio >= Contrast.AA_TEXT)
                    }
                }
            }
        }
    }

    /**
     * Reads the five `Theme` definitions out of the Swift source, so a colour, radius, typeface or header rule
     * changed on iOS fails here until Android follows.
     */
    @Test
    fun `every token matches the iOS source`() {
        val swift = iosSource("Clearlist/UtilitiesStyleTokens.swift").readText()
        val faces =
            mapOf(
                ".plexSans" to "IBMPlexSans",
                ".plexMono" to "IBMPlexMono",
                ".figtree" to "Figtree",
                ".dmSans" to "DMSans",
                ".manrope" to "Manrope",
                ".jetBrainsMono" to "JetBrainsMono",
                "nil" to null,
            )
        for (style in ClearlistStyle.entries) {
            val block =
                Regex("""static let ${style.raw} = Theme\((.*?)\n    \)""", RegexOption.DOT_MATCHES_ALL).find(swift)?.groupValues?.get(1)
                    ?: error("no Theme.${style.raw} in UtilitiesStyle.swift")
            val swiftColours =
                Regex("""(\w+): Color\(light: "(#[0-9A-F]{6})", dark: "(#[0-9A-F]{6})"\)""")
                    .findAll(block)
                    .associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
            assertEquals("${style.raw} light", swiftColours.mapValues { it.value.first }, tokens(ClearlistColors.of(style, false)))
            assertEquals("${style.raw} dark", swiftColours.mapValues { it.value.second }, tokens(ClearlistColors.of(style, true)))

            val metrics = ClearlistTokens.of(style, false).metrics
            val radii = Regex("""cardRadius: (\d+), fieldRadius: (\d+), chipRadius: (\d+)""").find(block)!!.groupValues
            assertEquals(
                radii.drop(1).map { it.toFloat() },
                listOf(metrics.cardRadius, metrics.fieldRadius, metrics.chipRadius).map { it.value },
            )
            val capitals = Regex("""capitalHeaders: (true|false)""").find(block)!!.groupValues[1]
            assertEquals(capitals.toBoolean(), metrics.capitalHeaders)
            val (sans, mono) = Regex("""sans: ([.\w]+), mono: ([.\w]+)""").find(block)!!.destructured
            assertEquals(
                faces.getValue(sans),
                AppFont
                    .sans(style)
                    ?.regular
                    ?.postScriptName
                    ?.substringBefore('-'),
            )
            assertEquals(
                faces.getValue(mono),
                AppFont
                    .mono(style)
                    ?.regular
                    ?.postScriptName
                    ?.substringBefore('-'),
            )
        }
    }
}
