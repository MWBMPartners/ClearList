package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.AccentColors

/** A kind in [ListKindPicker] (iOS `kind-{id}`). */
public fun listKindTag(kind: ListKind): String = "kind-${kind.id}"

/**
 * The kinds (iOS `ListKindPicker`, ViewsComponentsListKinds.swift:197-244), as New List and Icon & Colour show them:
 * two rows of 78 swiped sideways, filled column by column, each kind 74 wide, 8 apart: a 42 × 42 tile (the tint, or a
 * 12% wash of it) with its icon, and its name, which is what TalkBack reads. The selected kind scrolls to the middle
 * (0.25 s) as the picker appears and whenever it changes.
 */
@Composable
public fun ListKindPicker(
    selected: ListKind?,
    tint: Color,
    onPick: (ListKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(selected?.id, scroll.viewportSize) {
        val index = ListKind.all.indexOf(selected).takeIf { it >= 0 } ?: return@LaunchedEffect
        if (scroll.viewportSize == 0) return@LaunchedEffect
        val column = index / KIND_ROWS
        val center = with(density) { (2.dp + KIND_PITCH * column + KIND_WIDTH / 2).toPx() }
        val target = (center - scroll.viewportSize / 2f).toInt().coerceIn(0, scroll.maxValue)
        scroll.animateScrollTo(target, tween(250, easing = ClearlistEasing.EaseInOut))
    }
    KindColumns(scroll, selected, tint, onPick, modifier)
}

@Composable
private fun KindColumns(
    scroll: ScrollState,
    selected: ListKind?,
    tint: Color,
    onPick: (ListKind) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(KIND_SPACING),
    ) {
        for (column in ListKind.all.chunked(KIND_ROWS)) {
            Column(verticalArrangement = Arrangement.spacedBy(KIND_SPACING)) {
                for (kind in column) KindButton(kind, kind == selected, tint, onPick)
            }
        }
    }
}

@Composable
private fun KindButton(
    kind: ListKind,
    selected: Boolean,
    tint: Color,
    onPick: (ListKind) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val fill by animateColorAsState(
        if (selected) tint else tint.copy(alpha = 0.12f),
        tween(150, easing = ClearlistEasing.EaseInOut),
        label = "kind tile",
    )
    val icon by animateColorAsState(
        if (selected) tokens.onListColor else tint,
        tween(150, easing = ClearlistEasing.EaseInOut),
        label = "kind icon",
    )
    Column(
        Modifier
            .width(KIND_WIDTH)
            .height(KIND_ROW_HEIGHT)
            .clickable(role = Role.Button) { onPick(kind) }
            .semantics { this.selected = selected }
            .testTag(listKindTag(kind)),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(42.dp).background(fill, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            SymbolIcon(kind.symbol, contentDescription = null, tint = icon, size = (20f * SYMBOL_BOX).dp)
        }
        BasicText(
            kind.name,
            style =
                AppFont
                    .app(11f, if (selected) FontWeight.SemiBold else FontWeight.Medium)
                    .copy(
                        color = if (selected) tokens.colors.text else tokens.colors.textSecondary,
                        textAlign = TextAlign.Center,
                    ),
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * The ten colours (ViewsNewListSheet.swift:234-248, 332-357; ViewsComponentsListKinds.swift): 34 circles 14
 * apart (iOS 12), swiped sideways; the chosen one (its hex compared ignoring case, as Icon & Colour compares a stored one)
 * ringed in the text colour at 70% and ticked in white. TalkBack reads each colour's name.
 */
@Composable
public fun ListColourSwatches(
    selectedHex: String,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = if (ClearlistTheme.tokens.darkMode) Color.White else Color.Black
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 2.dp, vertical = 4.dp),
        // iOS sets them 12 apart; 14 gives each 34 dp circle Android's 48 dp to touch (Compose reaches 7 past each,
        // docs/ACCESSIBILITY.md §3), where 12 left each 46.
        horizontalArrangement = Arrangement.spacedBy(MinTouch - SWATCH_SIZE),
    ) {
        for (preset in AccentColors.presets) {
            val selected = preset.hex.equals(selectedHex, ignoreCase = true)
            val ring by animateFloatAsState(if (selected) 1f else 0f, tween(150, easing = ClearlistEasing.EaseInOut), label = "swatch")
            Box(
                Modifier
                    .size(SWATCH_SIZE)
                    .clip(CircleShape)
                    .background(Rgb.fromHex(preset.hex).toColor(), CircleShape)
                    .clickable(role = Role.Button) { onPick(preset.hex) }
                    .semantics {
                        this.selected = selected
                        contentDescription = preset.label
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (ring > 0f) {
                    Box(
                        Modifier
                            .alpha(ring)
                            .padding(3.dp)
                            .fillMaxSize()
                            .border(2.5.dp, primary.copy(alpha = 0.7f), CircleShape),
                    )
                    SymbolIcon(
                        "checkmark",
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.alpha(ring),
                        size =
                            (
                                11f *
                                    SYMBOL_BOX
                            ).dp,
                    )
                }
            }
        }
    }
}

private const val KIND_ROWS = 2
private val SWATCH_SIZE = 34.dp
private val KIND_WIDTH = 74.dp
private val KIND_ROW_HEIGHT = 78.dp
private val KIND_SPACING = 8.dp
private val KIND_PITCH = KIND_WIDTH + KIND_SPACING
