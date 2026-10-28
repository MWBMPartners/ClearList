package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing

/**
 * A list's progress (iOS `StyleProgressBar`, ViewsComponentsStyleKit.swift:333-351): a [color] capsule on the
 * style's track, never shorter than it is tall, faint (35%) at nothing done; it eases to each new [progress] in
 * 0.35 s. Decorative: screens say the count in words.
 */
@Composable
public fun StyleProgressBar(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = StyleMetrics.ProgressBarHeight,
) {
    val track = ClearlistTheme.colors.track
    val shown by animateFloatAsState(
        progress.coerceIn(0f, 1f),
        tween(ClearlistDurations.PROGRESS, easing = ClearlistEasing.EaseInOut),
        label = "progress",
    )
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics {}) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        val width = maxOf(size.height, size.width * shown)
        drawRoundRect(color, Offset.Zero, Size(width, size.height), radius, alpha = if (progress > 0f) 1f else 0.35f)
    }
}

/**
 * A ring of progress (iOS `ProgressRing`, ViewsComponentsListCard.swift:12-28): [color] at 18% for the track, the
 * done part round-capped from twelve o'clock, easing in 0.35 s.
 */
@Composable
public fun ProgressRing(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    lineWidth: Dp = 3.5.dp,
) {
    val shown by animateFloatAsState(
        progress.coerceIn(0f, 1f),
        tween(ClearlistDurations.PROGRESS, easing = ClearlistEasing.EaseInOut),
        label = "progress ring",
    )
    Canvas(modifier.clearAndSetSemantics {}) {
        val stroke = lineWidth.toPx()
        // SwiftUI's `stroke` centres the line on the circle's edge, as Compose's does, so half falls outside.
        drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, style = Stroke(stroke))
        drawArc(color, -90f, 360f * shown, false, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}
