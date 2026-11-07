package com.mwbm.clearlist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import com.mwbm.clearlist.core.wear.HexColor

/**
 * The watch's look (iOS's Watch app, always dark, on watchOS's system colours, docs/ios-reference/watch): black, rows
 * on watchOS's grouped platter grey, secondary text in its secondary grey, green ticks.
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
}

@Composable
fun WatchTheme(content: @Composable () -> Unit) {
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
