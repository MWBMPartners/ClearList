package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

/** The receipt scanner's accent (iOS `Color(hex: "#2DD4BF")`, teal; inventory §2.19). */
internal val ScannerAccent = Color(0xFF2DD4BF)

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about
 * four fifths of their box, so the box is 1.25 × the point size, as the design system draws them.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    SymbolIcon(symbol, contentDescription, tint, modifier, with(LocalDensity.current) { (pointSize * SYMBOL_BOX).sp.toDp() })
}

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** `Font.app(_:)`: a SwiftUI text style at the size the current style sets it, in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    textStyle: AppTextStyle,
    color: Color,
): TextStyle = AppFont.app(textStyle).copy(color = color)

/**
 * UIKit's label colours (SwiftUI `.primary`, `.secondary`, `.tertiary`), which the scanner's text is drawn in whatever
 * the style, as iOS sets them (ViewsReceiptScannerView.swift).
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

/**
 * A screen over everything, the sheet included (iOS presents the camera picker over the scanner): a full-screen dialog
 * window of its own with no dim or window animation, its bars' icons light (the camera is dark). Back asks [onBack].
 * Under the design system's in-place sheets (tests and screenshots, [LocalSheetsInPlace]) it's drawn where it's composed.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun FullScreen(
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (LocalSheetsInPlace.current != null) {
        Box(Modifier.fillMaxSize()) { content() }
        return
    }
    Dialog(
        onDismissRequest = onBack,
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.let {
                it.setDimAmount(0f)
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
            onDispose {}
        }
        // A dialog is a composition of its own: its testTags reach UI Automator as resource ids too.
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() }
    }
}
