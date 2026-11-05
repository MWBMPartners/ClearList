package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A label and its value on one line (iOS `HStack { label; Spacer(); value }`): the value at the trailing edge, at least
 * [gap] from the label (SwiftUI's `Spacer` keeps 8 points), the label wrapping between its words if it must. iOS's text
 * here is a fixed size and always fits; Android's sp grow with the font size, and at the largest font and display size
 * a row's label ran into its value ("CreatedNov 4, 2026"), split a word, or lost its letters. So when the label's
 * longest word and the value don't fit side by side, the value goes under the label, at the trailing edge, as a
 * Form lays out its rows at iOS's accessibility sizes. Side by side, they lay out as the Row they replace did, centred
 * on a line [lineHeight] tall if given (a row of a fixed height measured on iOS), else as tall as the value.
 */
@Composable
public fun LabelValueRow(
    modifier: Modifier = Modifier,
    gap: Dp = LABEL_VALUE_GAP,
    stackedSpacing: Dp = STACKED_SPACING,
    lineHeight: Dp? = null,
    label: @Composable RowScope.() -> Unit,
    value: @Composable () -> Unit,
) {
    Layout(
        content = {
            // A Row, so what the label holds centres on the line itself, as it did in the Row this replaces.
            Row(verticalAlignment = Alignment.CenterVertically, content = label)
            Box(contentAlignment = Alignment.CenterEnd) { value() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val (labelMeasurable, valueMeasurable) = measurables
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else valueMeasurable.maxIntrinsicWidth(Constraints.Infinity)
        val gapPx = gap.roundToPx()
        val valueWidth = valueMeasurable.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(width)
        if (labelMeasurable.minIntrinsicWidth(Constraints.Infinity) + gapPx + valueWidth <= width) {
            // As a Row of [lineHeight] (or the value's height) lays them out: both centred on the line, the label as
            // tall as the line so that what it holds (an icon beside a title) centres on the line too.
            val line = lineHeight?.roundToPx()
            val valuePlaceable = valueMeasurable.measure(Constraints(maxWidth = width, maxHeight = line ?: Constraints.Infinity))
            val lineMin = maxOf(constraints.minHeight, line ?: valuePlaceable.height)
            val labelPlaceable = labelMeasurable.measure(Constraints(maxWidth = width - gapPx - valuePlaceable.width, minHeight = lineMin))
            val height = maxOf(labelPlaceable.height, lineMin)
            val centre = Alignment.CenterVertically
            layout(width, height) {
                labelPlaceable.placeRelative(0, centre.align(labelPlaceable.height, height))
                valuePlaceable.placeRelative(width - valuePlaceable.width, centre.align(valuePlaceable.height, height))
            }
        } else {
            val valuePlaceable = valueMeasurable.measure(Constraints(maxWidth = width))
            val labelPlaceable = labelMeasurable.measure(Constraints(maxWidth = width))
            val spacing = stackedSpacing.roundToPx()
            val height = maxOf(labelPlaceable.height + spacing + valuePlaceable.height, constraints.minHeight)
            layout(width, height) {
                labelPlaceable.placeRelative(0, 0)
                valuePlaceable.placeRelative(width - valuePlaceable.width, labelPlaceable.height + spacing)
            }
        }
    }
}

private val LABEL_VALUE_GAP = 8.dp
private val STACKED_SPACING = 4.dp
