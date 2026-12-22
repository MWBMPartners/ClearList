package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

/**
 * A card on the sheet or inside a row: [fill] (the style's surface) in the style's card radius, and, outside Native whose cards
 * stand out on their own, a hairline, so Ledger's flat white and Tint's near-white cards still read as cards. iOS `styledCard()`
 * (UtilitiesStyle.swift), which the Smart Inbox's proposal cards and the trip AI draft card use. Native keeps its 12 dp radius.
 */
@androidx.compose.runtime.Composable
public fun Modifier.styledCard(fill: Color = ClearlistTheme.colors.surface): Modifier {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(tokens.metrics.cardRadius)
    val filled = background(fill, shape)
    return if (tokens.style == ClearlistStyle.NATIVE) filled else filled.border(1.dp, tokens.colors.separator, shape)
}

/**
 * The shape of a big button (iOS `bigButtonShape`, UtilitiesStyle.swift): filled with [fill] for the main one, else the
 * surface outlined in the accent. The outline shows on a card and on the page in every style; `field` alone is the page's
 * own colour in Native and Soft. It clips, so a ripple put after it stays inside.
 */
@Composable
public fun Modifier.bigButtonShape(fill: Color?): Modifier {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
    val filled = clip(shape).background(fill ?: tokens.colors.surface, shape)
    return if (fill == null) filled.border(1.dp, tokens.colors.accent, shape) else filled
}
