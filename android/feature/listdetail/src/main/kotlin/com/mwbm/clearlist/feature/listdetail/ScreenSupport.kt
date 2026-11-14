package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListDetailBackground
import com.mwbm.clearlist.core.designsystem.TextToken
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.time.ZoneId

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about
 * four fifths of their box, so the box is 1.25 × the point size, as the design system draws them. [scales]: it sits
 * in a line of text and follows the font scale.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    scales: Boolean = true,
    contentDescription: String? = null,
) {
    val box = pointSize * SYMBOL_BOX
    val size: Dp = if (scales) with(LocalDensity.current) { box.sp.toDp() } else box.dp
    SymbolIcon(symbol, contentDescription, tint, modifier, size)
}

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:)` in [color], with SwiftUI `tracking` in sp. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
    tracking: Float = 0f,
): TextStyle = AppFont.app(size, weight).copy(color = color, letterSpacing = tracking.sp)

/** A [TextToken] in the current style's typeface, in [color]. */
@Composable
@ReadOnlyComposable
internal fun TextToken.textStyle(color: Color): TextStyle {
    val base = if (number) AppFont.appNumber(size, weight) else AppFont.app(size, weight)
    return base.copy(color = color, letterSpacing = tracking.sp)
}

/**
 * Behind a list's whole screen (iOS `ListDetailView.screenBackground`, ViewsListDetailView.swift:724-731): Tint washes
 * it in the list's colour (the items sit on a sheet over it), Native's is pure white or black, the rest their canvas.
 */
@Composable
@ReadOnlyComposable
internal fun screenBackground(list: ClearList): Color {
    val tokens = ClearlistTheme.tokens
    return when (tokens.metrics.listDetail.background) {
        ListDetailBackground.LIST_WASH -> tokens.listColors(list.accentColorHex).wash
        ListDetailBackground.PLAIN -> if (tokens.darkMode) Color.Black else Color.White
        ListDetailBackground.CANVAS -> tokens.colors.canvas
    }
}

/** What the rows sit on: Tint's sheet is its surface, Soft's rows sit in surface cards, the rest on the screen. */
@Composable
@ReadOnlyComposable
internal fun rowsBackground(list: ClearList): Color {
    val tokens = ClearlistTheme.tokens
    return when (tokens.metrics.listDetail.background) {
        ListDetailBackground.LIST_WASH -> tokens.colors.surface
        else -> screenBackground(list)
    }
}

/** The list's colour as this style draws it (iOS `accentColor`: `listColors(hex).base`; Ledger's is its ink). */
@Composable
@ReadOnlyComposable
internal fun listAccent(list: ClearList): Color = ClearlistTheme.tokens.listBaseColor(list.accentColorHex)

/** The time rows measure ages and due dates against ("Added 5 min. ago", "Overdue"); fixed in screenshots. */
internal val LocalNow: ProvidableCompositionLocal<() -> Instant> = staticCompositionLocalOf { Instant::now }

/** The zone due dates are read in ("Due today, 18:00"): the device's; fixed in screenshots. */
internal val LocalZone: ProvidableCompositionLocal<() -> ZoneId> = staticCompositionLocalOf { ZoneId::systemDefault }

/** A tap that does nothing while [disabled] (iOS `.disabled`), as a button for TalkBack. */
internal fun Modifier.clickableUnless(
    disabled: Boolean,
    onClick: () -> Unit,
): Modifier = clickable(enabled = !disabled, role = Role.Button, onClick = onClick)

/**
 * A screen reader (touch exploration, as TalkBack turns on) is running, as iOS reads `accessibilityVoiceOverEnabled`; it
 * follows the setting while the screen shows.
 */
@Composable
internal fun rememberScreenReaderOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
