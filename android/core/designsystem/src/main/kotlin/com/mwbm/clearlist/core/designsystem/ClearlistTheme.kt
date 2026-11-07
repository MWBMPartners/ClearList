package com.mwbm.clearlist.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.AccentColors

/**
 * Everything one style draws with in one mode (iOS `Theme`, UtilitiesStyle.swift:119-228, plus `AppTheme`,
 * UtilitiesTheme.swift:13-72). Read it inside [ClearlistTheme] as `ClearlistTheme.tokens`.
 */
@Immutable
public class ClearlistTokens private constructor(
    public val style: ClearlistStyle,
    public val darkMode: Boolean,
    public val colors: ClearlistColors,
    public val metrics: StyleMetrics,
) {
    /** Text on a list's colour: white, or Ledger's inverse of its ink (UtilitiesStyle.swift:166). */
    public val onListColor: Color get() = if (style == ClearlistStyle.LEDGER) colors.onCta else Color.White

    /** iOS `AppTheme.brand`: the style's accent (UtilitiesTheme.swift:19). */
    public val brand: Color get() = colors.accent

    /** UIKit's system colours in this mode, for what iOS draws in `.blue`, `.green`, `.red`… */
    public val system: SystemColors get() = SystemColors.of(darkMode)

    /** A list's colour in this style and mode (iOS `Theme.listColors`). */
    public fun listColors(hex: String): ListColors = ListColors.of(hex, style, darkMode)

    /** Just a list's base shade, for rows that need only it (iOS `Theme.listBaseColor`). */
    public fun listBaseColor(hex: String): Color = ListColors.baseColor(hex, style, darkMode)

    override fun equals(other: Any?): Boolean = other is ClearlistTokens && other.style == style && other.darkMode == darkMode

    override fun hashCode(): Int = style.hashCode() * 31 + darkMode.hashCode()

    override fun toString(): String = "ClearlistTokens(${style.raw}, ${if (darkMode) "dark" else "light"})"

    public companion object {
        private val cache =
            ClearlistStyle.entries.associateWith { style ->
                listOf(false, true).associateWith { dark ->
                    val colors = ClearlistColors.of(style, dark)
                    ClearlistTokens(style, dark, colors, StyleMetrics.of(style, colors))
                }
            }

        public fun of(
            style: ClearlistStyle,
            darkMode: Boolean,
        ): ClearlistTokens = cache.getValue(style).getValue(darkMode)

        /**
         * The list colour picker's presets and the default per list type (iOS `AppTheme.presetColors` and
         * `defaultAccentHex`, UtilitiesTheme.swift:47-71), shared with the JVM modules.
         */
        public val listAccentPresets: List<AccentColors.Preset> get() = AccentColors.presets
    }
}

/** The tokens below the nearest [ClearlistTheme]. */
public val LocalClearlistTokens: ProvidableCompositionLocal<ClearlistTokens> =
    staticCompositionLocalOf { ClearlistTokens.of(ClearlistStyle.NATIVE, darkMode = false) }

/**
 * Draws [content] in a Clearlist style, light or dark. Clearlist components read [ClearlistTheme.tokens]; stock
 * Material components get a colour scheme and typography made from the same tokens. Dynamic Color is never used:
 * the styles are the app's own (PLAN.md §1, principle 3).
 */
@Composable
public fun ClearlistTheme(
    style: ClearlistStyle = ClearlistStyle.NATIVE,
    darkMode: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val tokens = ClearlistTokens.of(style, darkMode)
    val colorScheme = remember(tokens) { materialColorScheme(tokens.colors, darkMode) }
    val typography = remember(style) { materialTypography(style) }
    CompositionLocalProvider(LocalClearlistTokens provides tokens) {
        MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
    }
}

/** The current style's tokens, as `MaterialTheme` gives its own. */
public object ClearlistTheme {
    public val tokens: ClearlistTokens
        @Composable @ReadOnlyComposable
        get() = LocalClearlistTokens.current

    public val style: ClearlistStyle
        @Composable @ReadOnlyComposable
        get() = LocalClearlistTokens.current.style

    public val colors: ClearlistColors
        @Composable @ReadOnlyComposable
        get() = LocalClearlistTokens.current.colors

    public val metrics: StyleMetrics
        @Composable @ReadOnlyComposable
        get() = LocalClearlistTokens.current.metrics
}

/**
 * The Material colour roles stock components read, filled from a style's tokens: primary is the accent (text,
 * icons, toggles), its container the accent fill, secondary the call to action, the secondary container a
 * selected tab; backgrounds are canvas, surfaces surface, wells field. Error stays Material's.
 */
internal fun materialColorScheme(
    colors: ClearlistColors,
    darkMode: Boolean,
): ColorScheme {
    val base = if (darkMode) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = colors.accent,
        onPrimary = colors.onAccentFill,
        primaryContainer = colors.accentFill,
        onPrimaryContainer = colors.onAccentFill,
        inversePrimary = colors.accent,
        secondary = colors.cta,
        onSecondary = colors.onCta,
        secondaryContainer = colors.selection,
        onSecondaryContainer = colors.onSelection,
        tertiary = colors.accent,
        onTertiary = colors.onAccentFill,
        tertiaryContainer = colors.field,
        onTertiaryContainer = colors.text,
        background = colors.canvas,
        onBackground = colors.text,
        surface = colors.surface,
        onSurface = colors.text,
        surfaceVariant = colors.field,
        onSurfaceVariant = colors.textSecondary,
        // No tonal tint: Clearlist surfaces are flat colours.
        surfaceTint = colors.surface,
        inverseSurface = colors.text,
        inverseOnSurface = colors.surface,
        outline = colors.textTertiary,
        outlineVariant = colors.separator,
        surfaceBright = colors.surface,
        surfaceDim = colors.canvas,
        surfaceContainerLowest = colors.surface,
        surfaceContainerLow = colors.surface,
        surfaceContainer = colors.surface,
        surfaceContainerHigh = colors.surface,
        surfaceContainerHighest = colors.field,
    )
}

/** Material's type scale in the style's typeface (sizes stay Material's; Clearlist's own text uses [AppFont]). */
internal fun materialTypography(style: ClearlistStyle): Typography {
    val family: FontFamily = AppFont.sans(style)?.fontFamily ?: return Typography()

    fun TextStyle.inFamily() = copy(fontFamily = family)
    val t = Typography()
    return t.copy(
        displayLarge = t.displayLarge.inFamily(),
        displayMedium = t.displayMedium.inFamily(),
        displaySmall = t.displaySmall.inFamily(),
        headlineLarge = t.headlineLarge.inFamily(),
        headlineMedium = t.headlineMedium.inFamily(),
        headlineSmall = t.headlineSmall.inFamily(),
        titleLarge = t.titleLarge.inFamily(),
        titleMedium = t.titleMedium.inFamily(),
        titleSmall = t.titleSmall.inFamily(),
        bodyLarge = t.bodyLarge.inFamily(),
        bodyMedium = t.bodyMedium.inFamily(),
        bodySmall = t.bodySmall.inFamily(),
        labelLarge = t.labelLarge.inFamily(),
        labelMedium = t.labelMedium.inFamily(),
        labelSmall = t.labelSmall.inFamily(),
    )
}
