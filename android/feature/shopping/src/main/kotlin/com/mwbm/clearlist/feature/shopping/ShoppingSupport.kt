package com.mwbm.clearlist.feature.shopping

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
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
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.model.ClearList

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about
 * four fifths of their box, so the box is 1.25 × the point size, as the design system draws them; it follows the
 * font scale as the text beside it does.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    SymbolIcon(symbol, contentDescription, tint, modifier, symbolBox(pointSize))
}

/** A list's icon (its kind's, else its emoji's, else its type's; iOS `ListIcon.symbol`) at [pointSize] in [tint]. */
@Composable
internal fun ListSymbol(
    list: ClearList,
    pointSize: Float,
    tint: Color,
) {
    Image(
        painterResource(ClearlistIcons.forList(list.emoji, list.listType)),
        contentDescription = null,
        modifier = Modifier.size(symbolBox(pointSize)),
        colorFilter = ColorFilter.tint(tint),
    )
}

@Composable
@ReadOnlyComposable
private fun symbolBox(pointSize: Float): Dp = with(LocalDensity.current) { (pointSize * SYMBOL_BOX).sp.toDp() }

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** `Font.app(_:weight:)`: a SwiftUI text style at the size the current style sets it, in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    textStyle: AppTextStyle,
    color: Color,
    weight: FontWeight? = null,
): TextStyle = AppFont.app(textStyle, weight).copy(color = color)

/** SwiftUI `.monospacedDigit()`: tabular digits in the style's typeface. */
@Composable
@ReadOnlyComposable
internal fun appDigits(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = appText(size, color, weight).copy(fontFeatureSettings = "tnum")

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`), as the other sheets draw it
 * (`:feature:sharing` SheetSupport.kt): glass buttons 16 in, the title centred between them, or from the leading
 * edge when it's too long to centre. It's [height] tall, its title and buttons centred [centre] below its top.
 */
@Composable
internal fun SheetBar(
    title: String,
    height: Dp,
    centre: Dp,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    Layout(
        content = {
            Box { leading?.invoke() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = appText(17f, colors.text, FontWeight.SemiBold),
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
        val leadingEdge = if (start.width > 0) start.width + gap else 0
        val trailingEdge = constraints.maxWidth - if (end.width > 0) end.width + gap else 0
        val text = measurables[1].measure(loose.copy(maxWidth = (trailingEdge - leadingEdge).coerceAtLeast(0)))
        val margin = maxOf(leadingEdge, constraints.maxWidth - trailingEdge)
        val centred = (constraints.maxWidth - text.width) / 2
        val x = if (text.width <= constraints.maxWidth - 2 * margin) centred else leadingEdge
        layout(constraints.maxWidth, constraints.maxHeight) {
            val middle = centre.roundToPx()
            start.placeRelative(0, middle - start.height / 2)
            text.placeRelative(x, middle - text.height / 2)
            end.placeRelative(constraints.maxWidth - end.width, middle - end.height / 2)
        }
    }
}

/** A sheet bar's text button on iOS 26's glass capsule, 44 tall. */
@Composable
internal fun SheetButton(
    text: String,
    color: Color,
    weight: FontWeight,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = StyleMetrics.Capsule
    Box(
        modifier
            .height(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = appText(17f, color, weight), maxLines = 1) }
}

/** iOS 26's toolbar glass as a flat surface: a soft shadow on light screens, a faint rim on dark ones. */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(tokens.colors.field, shape).border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    } else {
        shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.12f))
            .background(Color.White, shape)
    }
}

/** A full-screen cover sliding up into place and back down (iOS `fullScreenCover`'s transition). */
@Stable
internal class CoverState {
    /** How far down the screen the cover is: 1 below it, 0 in place. */
    internal val offset = Animatable(1f)

    internal suspend fun show() {
        offset.animateTo(0f, tween(COVER_MILLIS, easing = ClearlistEasing.EaseInOut))
    }

    /** Slides the cover away; then the caller closes it. */
    suspend fun hide() {
        offset.animateTo(1f, tween(COVER_MILLIS, easing = ClearlistEasing.EaseInOut))
    }
}

@Composable
internal fun rememberCoverState(): CoverState = remember { CoverState() }

/**
 * A screen over everything, the tab bar included (iOS `.fullScreenCover`): a full-screen dialog window of its own
 * that slides up from the foot, no dim or window animation of its own, its bars' icons following the theme. Back
 * asks [onBack]. Under the design system's in-place sheets (tests and screenshots, [LocalSheetsInPlace]) it's drawn
 * where it's composed, already in place.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun FullScreenCover(
    state: CoverState,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (LocalSheetsInPlace.current != null) {
        LaunchedEffect(state) { state.offset.snapTo(0f) }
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
        val darkMode = ClearlistTheme.tokens.darkMode
        // As the design system's sheets do: no platform dim or animation (the cover slides itself), and the bars'
        // icons dark over a light screen, light in dark mode.
        DisposableEffect(window, darkMode) {
            window?.let {
                it.setDimAmount(0f)
                it.setWindowAnimations(0)
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = !darkMode
                    isAppearanceLightNavigationBars = !darkMode
                }
            }
            onDispose {}
        }
        LaunchedEffect(state) { state.show() }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = state.offset.value * size.height }
                // A dialog is a composition of its own: its testTags reach UI Automator as resource ids too.
                .semantics { testTagsAsResourceId = true },
        ) { content() }
    }
}

/** iOS's full-screen cover takes about this long to slide up or down. */
private const val COVER_MILLIS = 350
