package com.mwbm.clearlist.core.designsystem.type

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

/** SwiftUI's text styles, in the sizes each Clearlist style sets them at (iOS `Theme.size(of:)`). */
public enum class AppTextStyle {
    LARGE_TITLE,
    TITLE,
    TITLE2,
    TITLE3,
    HEADLINE,
    BODY,
    CALLOUT,
    SUBHEADLINE,
    FOOTNOTE,
    CAPTION,
    CAPTION2,
}

/**
 * SwiftUI's `Font.Design` as Clearlist uses it. Only Native (the system font) draws a design: MONOSPACED is the
 * system monospace; ROUNDED has no Android system face, so it stays the default sans. The other styles set
 * MONOSPACED in their own mono when they have one and ignore the rest, as on iOS.
 */
public enum class FontDesign {
    DEFAULT,
    MONOSPACED,
    ROUNDED,
}

/**
 * The type a style sets (iOS `Theme.sans`/`mono` and `Font.app`/`.appNumber`, UtilitiesStyle.swift:181-184,
 * 186-214, 451-480). Sizes are in sp, so they follow the system font scale as iOS sizes follow Dynamic Type; iOS
 * `fixedSize` text scales on Android too, for accessibility (inventory §3.6).
 */
public object AppFont {
    /** The style's typeface; null is the system font (Native). */
    public fun sans(style: ClearlistStyle): ClearlistFontFamily? =
        when (style) {
            ClearlistStyle.NATIVE -> null
            ClearlistStyle.LEDGER -> ClearlistFonts.plexSans
            ClearlistStyle.TINT -> ClearlistFonts.figtree
            ClearlistStyle.SOFT -> ClearlistFonts.dmSans
            ClearlistStyle.COMPACT -> ClearlistFonts.manrope
        }

    /** Numbers and meta in Ledger and Compact; null: [sans] with tabular digits. */
    public fun mono(style: ClearlistStyle): ClearlistFontFamily? =
        when (style) {
            ClearlistStyle.LEDGER -> ClearlistFonts.plexMono
            ClearlistStyle.COMPACT -> ClearlistFonts.jetBrainsMono
            else -> null
        }

    /** Ledger sets everything a step lighter: semibold as medium, bold and heavier as semibold (UtilitiesStyle.swift:216-223). */
    public fun adjusted(
        style: ClearlistStyle,
        weight: FontWeight,
    ): FontWeight {
        if (style != ClearlistStyle.LEDGER) return weight
        return when (WeightClass.of(weight)) {
            WeightClass.SEMIBOLD -> FontWeight.Medium
            WeightClass.BOLD -> FontWeight.SemiBold
            else -> weight
        }
    }

    /** The point size a style sets a text style at, before the font scale (UtilitiesStyle.swift:226-242). */
    public fun size(
        style: ClearlistStyle,
        textStyle: AppTextStyle,
    ): Float {
        val compact = style == ClearlistStyle.COMPACT
        return when (textStyle) {
            AppTextStyle.LARGE_TITLE -> if (compact) 26f else 34f
            AppTextStyle.TITLE -> if (compact) 22f else 28f
            AppTextStyle.TITLE2 -> if (compact) 20f else 22f
            AppTextStyle.TITLE3 -> if (compact) 18f else 20f
            AppTextStyle.HEADLINE -> if (compact) 15f else 17f
            AppTextStyle.BODY -> if (compact) 15f else 17f
            AppTextStyle.CALLOUT -> if (compact) 14f else 16f
            AppTextStyle.SUBHEADLINE -> if (compact) 13f else 15f
            AppTextStyle.FOOTNOTE -> if (compact) 12f else 13f
            AppTextStyle.CAPTION -> if (compact) 11f else 12f
            AppTextStyle.CAPTION2 -> 11f
        }
    }

    /** iOS `Font.app(_:weight:design:)`: a text style in the style's typeface (UtilitiesStyle.swift:537-545). */
    public fun app(
        style: ClearlistStyle,
        textStyle: AppTextStyle,
        weight: FontWeight? = null,
        design: FontDesign = FontDesign.DEFAULT,
    ): TextStyle {
        val resolved = weight ?: if (textStyle == AppTextStyle.HEADLINE) FontWeight.SemiBold else FontWeight.Normal
        return app(style, size(style, textStyle), resolved, design)
    }

    /** iOS `Font.app(size:weight:design:)`: a size in the style's typeface (UtilitiesStyle.swift:548-555). */
    public fun app(
        style: ClearlistStyle,
        size: Float,
        weight: FontWeight = FontWeight.Normal,
        design: FontDesign = FontDesign.DEFAULT,
    ): TextStyle {
        val mono = mono(style)
        if (design == FontDesign.MONOSPACED && mono != null) return bundled(mono.face(weight), size)
        val sans = sans(style) ?: return system(size, weight, design)
        return bundled(sans.face(adjusted(style, weight)), size)
    }

    /**
     * iOS `Font.appNumber(size:weight:)`: counts and meta in the style's monospace (Ledger, Compact), else its
     * typeface with tabular digits (UtilitiesStyle.swift:559-563).
     */
    public fun appNumber(
        style: ClearlistStyle,
        size: Float,
        weight: FontWeight = FontWeight.Normal,
    ): TextStyle {
        val mono = mono(style) ?: return app(style, size, weight).copy(fontFeatureSettings = TABULAR_DIGITS)
        return bundled(mono.face(weight), size)
    }

    /** [app] in the current [ClearlistTheme]'s style. */
    @Composable
    @ReadOnlyComposable
    public fun app(
        textStyle: AppTextStyle,
        weight: FontWeight? = null,
        design: FontDesign = FontDesign.DEFAULT,
    ): TextStyle = app(ClearlistTheme.style, textStyle, weight, design)

    /** [app] in the current [ClearlistTheme]'s style. */
    @Composable
    @ReadOnlyComposable
    public fun app(
        size: Float,
        weight: FontWeight = FontWeight.Normal,
        design: FontDesign = FontDesign.DEFAULT,
    ): TextStyle = app(ClearlistTheme.style, size, weight, design)

    /** [appNumber] in the current [ClearlistTheme]'s style. */
    @Composable
    @ReadOnlyComposable
    public fun appNumber(
        size: Float,
        weight: FontWeight = FontWeight.Normal,
    ): TextStyle = appNumber(ClearlistTheme.style, size, weight)

    /** OpenType tabular figures: SwiftUI's `monospacedDigit()`. */
    public const val TABULAR_DIGITS: String = "tnum"

    // The face is the weight: never let Compose pick a neighbour or fake bold on top (iOS draws the named file).
    private fun bundled(
        face: FontFace,
        size: Float,
    ) = TextStyle(fontFamily = face.fontFamily, fontWeight = face.weight, fontSynthesis = FontSynthesis.None, fontSize = size.sp)

    private fun system(
        size: Float,
        weight: FontWeight,
        design: FontDesign,
    ) = TextStyle(
        fontFamily = if (design == FontDesign.MONOSPACED) FontFamily.Monospace else FontFamily.Default,
        fontWeight = weight,
        fontSize = size.sp,
    )
}
