package com.mwbm.clearlist.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListMarkerKind
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.model.ListType

/**
 * A list's colour mark (iOS `ListMarker`, ViewsComponentsStyleKit.swift:286-319): its icon on a tile (Native,
 * Tint), a dot (Soft), a small square (Compact); Ledger shows none. Decorative: the list's name is always beside it.
 *
 * @param colorHex the list's `accentColorHex`.
 * @param emoji, [type] pick the list's icon, as `ListIcon.symbol(for:type:)` does.
 * @param size the tile's side; dots and squares size themselves.
 */
@Composable
public fun ListMarker(
    colorHex: String,
    emoji: String,
    type: ListType,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    Marker(colorHex, ClearlistIcons.forList(emoji, type), modifier, size)
}

/** A colour and an icon marked as [ListMarker] marks a list (iOS `ColorMarker`), for what isn't a list: a recipe. */
@Composable
public fun ColorMarker(
    colorHex: String,
    symbol: String,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    Marker(colorHex, ClearlistIcons.forSymbol(symbol) ?: return, modifier, size)
}

@Composable
private fun Marker(
    colorHex: String,
    @DrawableRes icon: Int,
    modifier: Modifier,
    size: Dp,
) {
    val tokens = ClearlistTheme.tokens
    val marker = tokens.metrics.listMarker
    val hidden = modifier.clearAndSetSemantics {}
    when (marker.kind) {
        ListMarkerKind.TILE -> {
            val colors = tokens.listColors(colorHex)
            Box(
                hidden
                    .size(size)
                    .background(colors.tile, RoundedCornerShape(size * marker.tileCornerFactor)),
                contentAlignment = Alignment.Center,
            ) {
                // The tile is a fixed frame, so its icon doesn't follow the font scale.
                DrawableSymbol(
                    icon,
                    symbolSize(size.value * marker.iconScale, scales = false),
                    colors.onTile,
                )
            }
        }
        ListMarkerKind.DOT ->
            Box(hidden.size(marker.dotSize).background(tokens.listBaseColor(colorHex), CircleShape))
        ListMarkerKind.SQUARE ->
            Box(
                hidden
                    .size(marker.squareSize)
                    .background(tokens.listBaseColor(colorHex), RoundedCornerShape(marker.squareRadius)),
            )
        ListMarkerKind.NONE -> Unit
    }
}

/** How wide [ListMarker] draws at [size] in this style: a row's separator starts after it, under the row's text. */
@Composable
public fun listMarkerWidth(size: Dp = 30.dp): Dp {
    val marker = ClearlistTheme.metrics.listMarker
    return when (marker.kind) {
        ListMarkerKind.TILE -> size
        ListMarkerKind.DOT -> marker.dotSize
        ListMarkerKind.SQUARE -> marker.squareSize
        ListMarkerKind.NONE -> 0.dp
    }
}
