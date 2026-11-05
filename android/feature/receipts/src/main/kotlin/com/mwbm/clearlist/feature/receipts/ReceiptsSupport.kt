package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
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

/** An iOS 26 sheet at its large detent with no background of its own: opaque white, or #1C1C1E in dark mode. */
@Composable
@ReadOnlyComposable
internal fun sheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`), as the other sheets draw it: glass
 * buttons 16 in, the title centred between them. It's [height] tall, its title and buttons centred [centre] below its
 * top. An empty [title] draws none (iOS hides it while reviewing).
 */
@Composable
internal fun SheetBar(
    title: String,
    height: Dp = 66.dp,
    centre: Dp = 37.dp,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Layout(
        content = {
            Box { leading?.invoke() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = appText(17f, SystemLabel.primary(), FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box { trailing?.invoke() }
        },
        modifier = Modifier.fillMaxWidth().height(height).padding(horizontal = 16.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[2].measure(loose)
        val gap = 8.dp.roundToPx()
        val inset = maxOf(if (start.width > 0) start.width + gap else 0, if (end.width > 0) end.width + gap else 0)
        val text = measurables[1].measure(loose.copy(maxWidth = (constraints.maxWidth - 2 * inset).coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val middle = centre.roundToPx()
            start.placeRelative(0, middle - start.height / 2)
            end.placeRelative(constraints.maxWidth - end.width, middle - end.height / 2)
            text.placeRelative((constraints.maxWidth - text.width) / 2, middle - text.height / 2)
        }
    }
}

/** A sheet bar's text button on iOS 26's glass capsule, 44 tall; greyed and off unless [enabled]. */
@Composable
internal fun SheetButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val shape = StyleMetrics.Capsule
    Box(
        Modifier
            .height(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = appText(17f, if (enabled) SystemLabel.primary() else SystemLabel.tertiary()), maxLines = 1) }
}

/** iOS 26's toolbar glass as a flat surface: a soft shadow on light screens, a faint rim on dark ones. */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(Color(0xFF2C2C2E), shape).border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    } else {
        shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.12f))
            .background(Color.White, shape)
    }
}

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
