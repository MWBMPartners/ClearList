package com.mwbm.clearlist.core.designsystem.component

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * How faded a crossed-out item draws (iOS `RowFade`, UtilitiesCrossOut.swift:72-79): 45%, or 70% when the system's
 * high-contrast text setting is on (iOS: Increase Contrast or Reduce Transparency), so the strike stays readable.
 */
public object CrossOutFade {
    public const val CROSSED_OUT: Float = 0.45f
    public const val CROSSED_OUT_HIGH_CONTRAST: Float = 0.7f

    public fun alpha(
        isCrossedOut: Boolean,
        highContrast: Boolean,
    ): Float =
        when {
            !isCrossedOut -> 1f
            highContrast -> CROSSED_OUT_HIGH_CONTRAST
            else -> CROSSED_OUT
        }
}

/** Overrides the system's high-contrast text setting, for tests and screenshots; null reads the device. */
public val LocalHighContrastText: ProvidableCompositionLocal<Boolean?> = staticCompositionLocalOf { null }

/**
 * Whether Settings ▸ Accessibility ▸ High contrast text is on (`Settings.Secure.high_text_contrast_enabled`; Android has
 * no public API for it). Read when the row enters the composition.
 */
@Composable
public fun rememberHighContrastText(): Boolean {
    val override = LocalHighContrastText.current
    val resolver = LocalContext.current.contentResolver
    return override ?: remember(resolver) {
        runCatching { Settings.Secure.getInt(resolver, HIGH_TEXT_CONTRAST_KEY, 0) == 1 }.getOrDefault(false)
    }
}

private const val HIGH_TEXT_CONTRAST_KEY = "high_text_contrast_enabled"
