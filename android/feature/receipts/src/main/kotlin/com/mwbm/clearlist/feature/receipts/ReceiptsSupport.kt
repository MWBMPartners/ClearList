package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.appText

/**
 * The receipt scanner's teal for text and buttons (iOS `ReceiptScannerView.accentColor`, inventory §2.19): deep in
 * light mode (5.5:1 on white, and white on it), bright in dark (9.1:1 on the sheet). The bright teal alone was 1.9:1
 * on white.
 */
internal val ScannerAccent: Color
    @Composable
    @ReadOnlyComposable
    get() = if (ClearlistTheme.tokens.darkMode) Color(0xFF2DD4BF) else Color(0xFF0F766E)

/** The bright teal, only for the AI sparkles' circle (iOS `ReceiptScannerView.sparkleColor`; decoration, not text). */
internal val ScannerSparkle = Color(0xFF2DD4BF)

/**
 * UIKit's label colours (SwiftUI `.primary`, `.secondary`, `.tertiary`), which the scanner's text is drawn in whatever
 * the style, as iOS sets them (ViewsReceiptScannerView.swift). Its grey words use the style's `textSecondary` instead:
 * the system greys were 3.4:1 (secondary) and 1.7:1 (tertiary) on white.
 */
internal object SystemLabel {
    @Composable
    @ReadOnlyComposable
    fun primary(): Color = if (ClearlistTheme.tokens.darkMode) Color.White else Color.Black

    @Composable
    @ReadOnlyComposable
    fun secondary(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x99EBEBF5) else Color(0x993C3C43)

    @Composable
    @ReadOnlyComposable
    fun tertiary(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x4CEBEBF5) else Color(0x4C3C3C43)
}

/** UIKit's `separator` colour, which SwiftUI's `Divider` draws whatever the style. */
@Composable
@ReadOnlyComposable
internal fun systemSeparator(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x99545458) else Color(0x4A3C3C43)

/** SwiftUI's `Divider()`: UIKit's separator, a hairline. */
@Composable
internal fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height((1f / 3f).dp).background(systemSeparator()))
}

/** An iOS 26 sheet at its large detent with no background of its own: opaque white, or #1C1C1E in dark mode. */
@Composable
@ReadOnlyComposable
internal fun sheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

/**
 * The scanner's sheet bars ([com.mwbm.clearlist.core.designsystem.component.SheetBar], `centredOnly`: the title stays
 * centred between its buttons): 66 tall, the title and buttons 37 below the top, in UIKit's label colour. An empty
 * title draws none (iOS hides it while reviewing).
 */
internal val SHEET_BAR_HEIGHT = 66.dp
internal val SHEET_BAR_CENTRE = 37.dp

/** Under a bar's buttons in dark mode, whatever the style: UIKit's #2C2C2E. */
internal val SystemGlass = Color(0xFF2C2C2E)

/** A sheet bar's title: the bar's 17-point semibold in UIKit's label colour. */
@Composable
@ReadOnlyComposable
internal fun sheetBarTitle(): TextStyle = appText(17f, SystemLabel.primary(), FontWeight.SemiBold)

/** A sheet bar's text button's label: UIKit's label colour, greyed (`.tertiary`) when it's off. */
@Composable
@ReadOnlyComposable
internal fun sheetButtonText(enabled: Boolean = true): TextStyle =
    appText(17f, if (enabled) SystemLabel.primary() else SystemLabel.tertiary())
