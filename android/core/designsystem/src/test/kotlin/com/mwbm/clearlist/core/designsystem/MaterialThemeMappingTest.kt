package com.mwbm.clearlist.core.designsystem

import androidx.compose.material3.Typography
import com.mwbm.clearlist.core.designsystem.type.ClearlistFonts
import org.junit.Assert.assertEquals
import org.junit.Test

/** Stock Material components take their colours and typeface from the style, never from Dynamic Color. */
class MaterialThemeMappingTest {
    @Test
    fun `material roles come from the style's tokens`() {
        for (style in ClearlistStyle.entries) {
            for (dark in listOf(false, true)) {
                val c = ClearlistColors.of(style, dark)
                val scheme = materialColorScheme(c, dark)
                assertEquals(c.accent, scheme.primary)
                assertEquals(c.onAccentFill, scheme.onPrimary)
                assertEquals(c.accentFill, scheme.primaryContainer)
                assertEquals(c.cta, scheme.secondary)
                assertEquals(c.selection, scheme.secondaryContainer)
                assertEquals(c.onSelection, scheme.onSecondaryContainer)
                assertEquals(c.canvas, scheme.background)
                assertEquals(c.surface, scheme.surface)
                assertEquals(c.text, scheme.onSurface)
                assertEquals(c.field, scheme.surfaceVariant)
                assertEquals(c.textSecondary, scheme.onSurfaceVariant)
                assertEquals(c.separator, scheme.outlineVariant)
                // Flat surfaces: elevation adds no tint, dialogs and menus sit on the surface.
                assertEquals(c.surface, scheme.surfaceTint)
                assertEquals(c.surface, scheme.surfaceContainerHigh)
            }
        }
    }

    @Test
    fun `material text is set in the style's typeface`() {
        assertEquals(Typography(), materialTypography(ClearlistStyle.NATIVE))
        assertEquals(ClearlistFonts.figtree.fontFamily, materialTypography(ClearlistStyle.TINT).bodyLarge.fontFamily)
        assertEquals(ClearlistFonts.plexSans.fontFamily, materialTypography(ClearlistStyle.LEDGER).titleMedium.fontFamily)
        assertEquals(Typography().bodyLarge.fontSize, materialTypography(ClearlistStyle.SOFT).bodyLarge.fontSize)
    }
}
