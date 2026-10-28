package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The burst a checkbox gives when an item is collected (iOS `ConfettiView`, ViewsComponentsItemRow.swift:315-338):
 * five 5 dp dots in [color] at 85%, 72° apart, offset up to 22 dp from the centre while they fade and shrink to
 * 60%. SwiftUI scales each offset dot about the centre, so its distance shrinks with it (22 dp × 0.6 at the end).
 * [progress] runs 0 → 1; [AnimatedConfetti] plays it once.
 */
@Composable
public fun Confetti(
    color: Color,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    // Centred on whatever it sits in and as large as the burst whatever that is, so the dots spill over, as on iOS.
    Canvas(modifier.requiredSize(CONFETTI_EXTENT).clearAndSetSemantics {}) {
        val p = progress.coerceIn(0f, 1f)
        val scale = 1 - p * 0.4f
        val distance = CONFETTI_DISTANCE.dp.toPx() * p * scale
        val radius = CONFETTI_DOT.dp.toPx() / 2 * scale
        val alpha = CONFETTI_ALPHA * (1 - p)
        for (dot in 0 until CONFETTI_DOTS) {
            val angle = dot * 72 * PI / 180
            drawCircle(
                color = color,
                radius = radius,
                center = center + Offset((distance * cos(angle)).toFloat(), (distance * sin(angle)).toFloat()),
                alpha = alpha,
            )
        }
    }
}

/** [Confetti] played once: out over 0.38 s, easeOut (ViewsComponentsItemRow.swift:335). */
@Composable
public fun AnimatedConfetti(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(ClearlistDurations.CONFETTI_TRAVEL, easing = ClearlistEasing.EaseOut)) }
    Confetti(color, progress.value, modifier)
}

internal const val CONFETTI_DOTS = 5
internal const val CONFETTI_DOT = 5f
internal const val CONFETTI_DISTANCE = 22f
internal const val CONFETTI_ALPHA = 0.85f
private val CONFETTI_EXTENT = (CONFETTI_DISTANCE * 2 + CONFETTI_DOT).dp
