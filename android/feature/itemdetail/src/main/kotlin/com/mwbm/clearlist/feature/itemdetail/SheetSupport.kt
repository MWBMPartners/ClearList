package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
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
