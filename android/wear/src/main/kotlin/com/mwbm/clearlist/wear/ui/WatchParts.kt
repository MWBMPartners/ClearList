package com.mwbm.clearlist.wear.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import com.mwbm.clearlist.core.model.AppStyle

/**
 * The watch's haptics (docs/widgets/DESIGN.md §9.2): a tick queued and a list done are [confirm]; the phone refusing a tick is
 * [reject]; a tick from someone else while the screen is open is [selection]. A view in the app, a recorder in tests.
 */
interface WatchHaptics {
    fun confirm()

    fun reject()

    fun selection()
}

/** `View.performHapticFeedback` with `CONFIRM` and `REJECT` (API 30, this app's minimum) and a click for a selection. */
class ViewHaptics(
    private val view: View,
) : WatchHaptics {
    override fun confirm() {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    override fun reject() {
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }

    override fun selection() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
}

/** The haptics the screens use; the screen's own view unless a test says otherwise. */
val LocalWatchHaptics = staticCompositionLocalOf<WatchHaptics?> { null }

@Composable
fun rememberWatchHaptics(): WatchHaptics {
    val given = LocalWatchHaptics.current
    val view = LocalView.current
    return given ?: ViewHaptics(view)
}

/**
 * A ring of [total] with [done] ticked in the ring colour and [waiting] more at 0.45 opacity (W12's child ring), the count left in
 * it. A style sets the stroke: 1.5 dp in Ledger, else a fifth of the ring.
 */
@Composable
fun WatchRing(
    done: Int,
    waiting: Int,
    total: Int,
    left: Int,
    color: Color,
    modifier: Modifier = Modifier,
    style: AppStyle = AppStyle.NATIVE,
    diameter: Dp = 48.dp,
    track: Color = color.copy(alpha = 0.25f),
    textColor: Color = Color.White,
) {
    val stroke = if (style == AppStyle.LEDGER) 1.5.dp else diameter / 8
    Box(modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(diameter)) {
            val width = stroke.toPx()
            val inset = width / 2
            val arc = Size(size.width - width, size.height - width)
            val butt = if (style == AppStyle.LEDGER) StrokeCap.Butt else StrokeCap.Round
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(width))
            if (total > 0) {
                val ticked = 360f * done / total
                val held = 360f * waiting / total
                if (ticked > 0f) drawArc(color, -90f, ticked, false, Offset(inset, inset), arc, style = Stroke(width, cap = butt))
                if (held >
                    0f
                ) {
                    drawArc(
                        color.copy(alpha = 0.45f),
                        -90f + ticked,
                        held,
                        false,
                        Offset(inset, inset),
                        arc,
                        style = Stroke(width, cap = butt),
                    )
                }
            }
        }
        Text(
            left.toString(),
            fontSize = (diameter.value * 0.36f).sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = if (style == AppStyle.LEDGER || style == AppStyle.COMPACT) FontFamily.Monospace else FontFamily.Default,
            color = textColor,
        )
    }
}
