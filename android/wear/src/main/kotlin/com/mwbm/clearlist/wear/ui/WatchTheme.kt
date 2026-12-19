package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.IconButtonColors
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.HexColor
import com.mwbm.clearlist.core.wear.WatchStyleColors

/**
 * The watch's look (iOS's Watch app, always dark, on watchOS's system colours, docs/ios-reference/watch): black, rows
 * on watchOS's grouped platter grey, secondary text in its secondary grey, green ticks. These are Native's, which every
 * other style starts from ([WatchLook] for the rest).
 */
object WatchColors {
    /** watchOS's list row platter (measured on the simulator: #222223). */
    val row = Color(0xFF222223)

    /** `.secondary` text on watchOS. */
    val secondary = Color(0xFF8E8E93)

    /** `.green` on watchOS (always dark): #30D158. */
    val green = Color(0xFF30D158)

    /** A list's colour (iOS `Color(hex:)`). */
    fun list(hex: String): Color = Color(HexColor.argb(hex).toInt())

    /** The colours of [style] on the wrist (W39, §3.3), which follow the phone's. */
    fun of(style: AppStyle): WatchLook = WatchLook.of(style)
}

/**
 * What a style changes on the wrist (docs/widgets/DESIGN.md §3.3, "Watch, on the wrist"): the canvas is black in every style.
 * Native's row is the system platter; Ledger has no fill, with 0.5 dp dark rules between rows and square corners; Tint fills a
 * row with the list's dark `widgetFill` under white text; Soft and Compact fill with the dark `surface`, at radius 18 and 10.
 * Rings and ticks take the style's ring colour (white for Ledger, the pastel for Soft, `base` for Tint and Compact; Native keeps
 * the list's own colour, as it always has). Ledger and Compact set counts in a monospaced face.
 */
@Immutable
class WatchLook private constructor(
    val style: AppStyle,
) {
    /** Row text. */
    val text: Color = Color(WatchStyleColors.text(style))

    /** Secondary text. */
    val secondary: Color = Color(WatchStyleColors.secondary(style))

    /** The rule under a row in Ledger; null elsewhere. */
    val rule: Color? = if (style == AppStyle.LEDGER) Color(WatchStyleColors.separator(style)) else null

    /** A row's corner radius; null is the system's (Native, Tint). */
    val radius: Dp? =
        when (style) {
            AppStyle.SOFT -> 18.dp
            AppStyle.COMPACT -> 10.dp
            else -> null
        }

    /** Ledger and Compact draw their counts in Monospace (W5). */
    val monoDigits: Boolean = style == AppStyle.LEDGER || style == AppStyle.COMPACT

    /** A row's fill: a list's `widgetFill` in Tint, none in Ledger, else the style's surface. */
    fun rowFill(listHex: String?): Color =
        when (style) {
            AppStyle.LEDGER -> Color.Transparent
            AppStyle.TINT -> if (listHex == null) Color(WatchStyleColors.surface(style)) else Color(WatchStyleColors.widgetFill(listHex))
            else -> Color(WatchStyleColors.surface(style))
        }

    /** Text on [rowFill]: white on Tint's fill, the style's text elsewhere. */
    val onRow: Color get() = if (style == AppStyle.TINT) Color.White else text

    /** Secondary text on [rowFill]. */
    val onRowSecondary: Color get() = if (style == AppStyle.TINT) Color.White.copy(alpha = 0.7f) else secondary

    /** The colour of a ring, an arc or an unticked checkbox for a list. */
    fun ring(listHex: String): Color = Color(WatchStyleColors.ring(listHex, style))

    /** A button's colours on a row for [listHex]. */
    @Composable
    fun buttonColors(listHex: String? = null): ButtonColors {
        val fill = rowFill(listHex)
        return ButtonDefaults.filledTonalButtonColors(
            containerColor = fill,
            contentColor = onRow,
            secondaryContentColor = onRowSecondary,
            disabledContainerColor = fill,
            disabledContentColor = onRow,
        )
    }

    /** A row's shape. */
    @Composable
    fun shape(): Shape =
        when {
            style == AppStyle.LEDGER -> RectangleShape
            radius != null -> RoundedCornerShape(radius)
            else -> ButtonDefaults.shape
        }

    /** The progress row's shape: its own 26 dp round corners in Native and Tint, as it was, else the style's. */
    fun progressShape(): Shape =
        when {
            style == AppStyle.LEDGER -> RectangleShape
            radius != null -> RoundedCornerShape(radius)
            else -> RoundedCornerShape(26.dp)
        }

    /** An icon button's colours (Shop, Approve): the row's fill under the row's text. */
    @Composable
    fun iconButtonColors(listHex: String? = null): IconButtonColors =
        IconButtonDefaults.filledTonalIconButtonColors(containerColor = rowFill(listHex), contentColor = onRow)

    /** The 0.5 dp rule under a Ledger row. */
    fun Modifier.ruled(): Modifier =
        if (rule == null) {
            this
        } else {
            drawBehind {
                val y = size.height - 0.25.dp.toPx()
                drawLine(rule, Offset(0f, y), Offset(size.width, y), strokeWidth = 0.5.dp.toPx())
            }
        }

    companion object {
        private val all = AppStyle.entries.associateWith { WatchLook(it) }

        fun of(style: AppStyle): WatchLook = all.getValue(style)
    }
}

/** The look the screens draw in; Native until [WatchTheme] says otherwise. */
val LocalWatchLook = staticCompositionLocalOf { WatchLook.of(AppStyle.NATIVE) }

@Composable
fun WatchTheme(
    style: AppStyle = AppStyle.NATIVE,
    content: @Composable () -> Unit,
) {
    val look = remember(style) { WatchLook.of(style) }
    CompositionLocalProvider(LocalWatchLook provides look) {
        MaterialTheme(
            colorScheme =
                ColorScheme(
                    background = Color.Black,
                    onBackground = Color.White,
                    surfaceContainer = WatchColors.row,
                    onSurface = Color.White,
                    onSurfaceVariant = WatchColors.secondary,
                ),
            content = content,
        )
    }
}
