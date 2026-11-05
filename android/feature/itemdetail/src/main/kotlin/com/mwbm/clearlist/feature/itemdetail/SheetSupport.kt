package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import java.util.UUID

/**
 * Item Details' view model for one showing of the sheet: it lives in a store of the sheet's own, cleared when the
 * sheet leaves (iOS's sheet state goes with the sheet), and Hilt makes it for [listId] and [itemId].
 */
@Composable
public fun itemDetailViewModel(
    listId: UUID,
    itemId: UUID,
): ItemDetailViewModel {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Item Details needs a ViewModelStoreOwner" }
    val owner = remember(parent) { SheetViewModelStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return hiltViewModel<ItemDetailViewModel, ItemDetailViewModel.Factory>(owner, key = "$listId/$itemId") { it.create(listId, itemId) }
}

/** A sheet's own view model store, made with its screen's factory and extras (Hilt's, from the back stack entry). */
private class SheetViewModelStoreOwner(
    private val parent: ViewModelStoreOwner,
) : ViewModelStoreOwner,
    HasDefaultViewModelProviderFactory {
    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()

    override val defaultViewModelCreationExtras: CreationExtras
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
}

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`), as the list screen's sheets draw it
 * (`:feature:listdetail` AddSheets.kt): glass buttons 16 in, the title centred between them, or from the leading edge
 * when it's too long to centre. It's [height] tall, its title and buttons centred [centre] below its top: iOS 26's bar
 * sits a little below the middle of the space it takes under the grabber.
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
    val size: Dp = with(LocalDensity.current) { (pointSize * SYMBOL_BOX).sp.toDp() }
    SymbolIcon(symbol, contentDescription, tint, modifier, size)
}

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:design:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
    design: FontDesign = FontDesign.DEFAULT,
): TextStyle = AppFont.app(size, weight, design).copy(color = color)
