package com.mwbm.clearlist.core.designsystem.icon

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.model.ListType

/**
 * The app's icons, looked up by the SF Symbol name iOS draws. Lists keep that name as their icon's identity
 * (`ListKind.symbol`, `ListIcon`), so both apps agree on which icon a list has; Android draws the Material Symbol
 * that means the same (inventory §3.12; tools/generate_icons.py holds the table).
 */
public object ClearlistIcons {
    /** The drawable for an SF Symbol name, or null for one the iOS app doesn't use. */
    @DrawableRes
    public fun forSymbol(symbol: String): Int? = sfSymbolDrawables[symbol]

    /** A list's icon: its kind's, else the one for its emoji, else its type's (iOS `ListIcon.symbol`). */
    @DrawableRes
    public fun forList(
        emoji: String,
        type: ListType,
    ): Int = forSymbol(ListIcon.symbol(emoji, type)) ?: checkNotNull(forSymbol(ListIcon.fallback(type)))

    /** Every SF Symbol name with a drawable. */
    public val symbols: Set<String> get() = sfSymbolDrawables.keys

    /** SF Symbols the iOS app uses that this design system leaves to something else, with the reason. */
    public val notDrawn: Map<String, String> get() = sfSymbolsNotDrawn
}

/**
 * An SF Symbol's Android icon at [size] in [tint] (SwiftUI `Image(systemName:)`). Draws nothing for a name
 * [ClearlistIcons] doesn't know.
 */
@Composable
public fun SymbolIcon(
    symbol: String,
    contentDescription: String?,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val drawable = ClearlistIcons.forSymbol(symbol) ?: return
    Image(
        painter = painterResource(drawable),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        colorFilter = ColorFilter.tint(tint),
    )
}
