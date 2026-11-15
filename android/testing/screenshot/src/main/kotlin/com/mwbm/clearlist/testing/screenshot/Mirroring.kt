package com.mwbm.clearlist.testing.screenshot

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.LayoutDirection

/**
 * Where a node sits across its window, for tests that a layout mirrors right to left: in a left-to-right layout a
 * row's leading item has the smaller [centreX], in a right-to-left one the larger.
 */
public fun SemanticsNodeInteraction.centreX(): Float {
    val bounds = getBoundsInRoot()
    return (bounds.left.value + bounds.right.value) / 2f
}

/** Whether [leading] sits at the start side of [trailing] in a [direction] layout (left of it in LTR, right of it in RTL). */
public fun leadsBefore(
    direction: LayoutDirection,
    leading: SemanticsNodeInteraction,
    trailing: SemanticsNodeInteraction,
): Boolean =
    if (direction == LayoutDirection.Rtl) leading.centreX() > trailing.centreX() else leading.centreX() < trailing.centreX()
