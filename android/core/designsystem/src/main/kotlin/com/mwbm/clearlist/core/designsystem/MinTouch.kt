package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Android's minimum touch target, 48 × 48 dp (house style §9, docs/HOUSE_STYLE.md; iOS's is 44 pt, `.frame(minWidth: 44,
 * minHeight: 44)`): the least a control's tap area takes, whatever it draws. Compose also reaches 48 dp past a smaller
 * element when nothing else is near (docs/ACCESSIBILITY.md §3); this makes the target its own where a neighbour would take
 * that reach.
 */
public val MinTouch: Dp = 48.dp
