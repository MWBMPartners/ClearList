package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Android's minimum touch target, 48 × 48 dp (house style §9, docs/HOUSE_STYLE.md; iOS's is 44 pt, `.frame(minWidth: 44,
 * minHeight: 44)`): the least a control's tap area takes, whatever it draws. Compose also reaches 48 dp past a smaller
 * element when nothing else is near (docs/ACCESSIBILITY.md §3); this makes the target its own where a neighbour would take
 * that reach.
 */
public val MinTouch: Dp = 48.dp

/**
 * A sideways-scrolling row whose controls are smaller than [MinTouch]: the scroll view reaches [reach] past each side,
 * where nothing draws, and the content is padded by the same inside it, so the first and last controls keep their whole
 * 48 dp target (a scroll view takes no touch past its edge) and still line up with the text above. iOS pads inside the
 * ScrollView and takes the same back outside it (`.padding(7)`, `.padding(.horizontal, -7)`, ViewsSettingsView.swift:439,
 * :442). Put it before `horizontalScroll`, and `padding(horizontal = reach)` after it.
 */
public fun Modifier.scrollEdgeReach(reach: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = (reach * 2).roundToPx()
        val wider =
            if (constraints.hasBoundedWidth) {
                constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
            } else {
                constraints.copy(minWidth = constraints.minWidth + extra)
            }
        val placeable = measurable.measure(wider)
        val width = (placeable.width - extra).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, placeable.height) { placeable.placeRelative(-extra / 2, 0) }
    }
