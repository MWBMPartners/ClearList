package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/**
 * Orange as TEXT (iOS `WarningTextColor` and `Color.warningText`, UtilitiesExtensions.swift:98-109): the system orange is 2.0:1
 * on the pale orange row highlight and 2.2:1 on white, short of WCAG AA's 4.5:1. Light mode uses #B35300 (4.58:1 on the
 * highlighted row #FFF2E0, 5.06:1 on white); dark mode keeps the system orange (#FF9F0A). The bright orange
 * ([com.mwbm.clearlist.core.designsystem.SystemColors.orange]) stays for fills and bars, which aren't text.
 */
public object WarningText {
    public const val LIGHT_HEX: String = "#B35300"
    public const val DARK_HEX: String = "#FF9F0A"

    @Composable
    @ReadOnlyComposable
    public fun color(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFFFF9F0A) else Color(0xFFB35300)
}
