package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion

/**
 * iOS 26's switch, drawn only (its row toggles it, and TalkBack reads the row as the switch): a 64 × 28 capsule in
 * [tint] when on (SwiftUI `Toggle`'s `.tint`, the brand colour by default; deeper where the knob wouldn't show on it),
 * systemGray4-ish when off, with a 36 × 22 white knob that slides across.
 */
@Composable
public fun IosSwitch(
    on: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = ClearlistTheme.tokens.brand,
) {
    val tokens = ClearlistTheme.tokens
    val off = if (tokens.darkMode) Color(0xFF5A5A5E) else Color(0xFFC5C5C7)
    val track = Contrast.underWhiteKnob(tint)
    val travel by animateDpAsState(if (on) SWITCH_TRAVEL else 0.dp, ClearlistMotion.snappy(), label = "switch knob")
    val fill by animateFloatAsState(if (on) 1f else 0f, ClearlistMotion.snappy(), label = "switch fill")
    Box(
        modifier
            .size(SWITCH_WIDTH, SWITCH_HEIGHT)
            .background(off, SWITCH_SHAPE)
            .background(track.copy(alpha = track.alpha * fill), SWITCH_SHAPE),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = SWITCH_INSET + travel)
                .size(SWITCH_KNOB_WIDTH, SWITCH_KNOB_HEIGHT)
                .dropShadow(SWITCH_SHAPE, Shadow(radius = 2.dp, color = Color.Black.copy(alpha = 0.12f), offset = DpOffset(0.dp, 1.dp)))
                .background(Color.White, SWITCH_SHAPE),
        )
    }
}

private val SWITCH_WIDTH = 64.dp
private val SWITCH_HEIGHT = 28.dp
private val SWITCH_KNOB_WIDTH = 36.dp
private val SWITCH_KNOB_HEIGHT = 22.dp
private val SWITCH_INSET = 3.dp
private val SWITCH_TRAVEL = SWITCH_WIDTH - SWITCH_KNOB_WIDTH - SWITCH_INSET * 2
private val SWITCH_SHAPE = RoundedCornerShape(50)
