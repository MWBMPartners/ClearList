package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.DayMapPin
import com.mwbm.clearlist.core.featureslogic.SchematicFit
import kotlin.math.roundToInt

/**
 * The map's drawn stand-in (holiday plan M9a §3.1, §3.4): the pins projected (Web Mercator, [SchematicFit]) into the box and joined by
 * the same dashed line, with the same badges, over `surface` with a 48 dp grid at 6% of textSecondary. MapLibre falls back to it when
 * the style fails or the device is offline before it has loaded once ([fallback]: it then carries "The map couldn't load. Your plans
 * are listed below.", `day-map-fallback`), and tests and screenshots provide it, so none loads a tile.
 */
internal class RouteSchematic(
    private val fallback: Boolean = false,
) : DayMapRenderer {
    @Composable
    override fun Render(
        pins: List<DayMapPin>,
        selected: String?,
        accent: Color,
        focus: DayMapFocus?,
        onSelect: (String) -> Unit,
        modifier: Modifier,
        route: Boolean,
    ) {
        // A map is geography: west stays left in a right-to-left language, so the pins and the line share one left-to-right frame.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Schematic(pins, selected, accent, onSelect, modifier, route)
        }
    }

    @Composable
    private fun Schematic(
        pins: List<DayMapPin>,
        selected: String?,
        accent: Color,
        onSelect: (String) -> Unit,
        modifier: Modifier,
        route: Boolean,
    ) {
        val colors = ClearlistTheme.colors
        val density = LocalDensity.current
        BoxWithConstraints(modifier.background(colors.surface)) {
            val widthPx = with(density) { maxWidth.toPx() }.toDouble()
            val heightPx = with(density) { maxHeight.toPx() }.toDouble()
            val fit = SchematicFit.fit(pins.map { it.point }, widthPx, heightPx, with(density) { PADDING.toPx() }.toDouble())
            val screen = pins.map { fit.project(it.point) }
            val grid = colors.textSecondary.copy(alpha = GRID_ALPHA)
            Canvas(Modifier.matchParentSize()) {
                val step = GRID.toPx()
                var x = 0f
                while (x <= size.width) {
                    drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                    x += step
                }
                var y = 0f
                while (y <= size.height) {
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                    y += step
                }
                if (route && screen.size >= 2) {
                    val dash = 6.dp.toPx()
                    for ((from, to) in screen.zipWithNext()) {
                        drawLine(
                            accent.copy(alpha = LINE_ALPHA),
                            Offset(from.x.toFloat(), from.y.toFloat()),
                            Offset(to.x.toFloat(), to.y.toFloat()),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
                        )
                    }
                }
            }
            for ((pin, at) in pins.zip(screen)) {
                val isSelected = pin.id == selected
                val half = with(density) { (if (isSelected) 18.dp else 14.dp).toPx() }
                val label =
                    when {
                        route -> stringResource(R.string.day_map_pin_label, pin.number, pin.name)
                        pin.stay -> stringResource(R.string.stay_map_bed, pin.name)
                        else -> stringResource(R.string.stay_map_plan, pin.number, pin.name)
                    }
                Box(
                    Modifier
                        // Absolute, not mirrored: the route is geography, and the line is drawn in the same screen coordinates.
                        .absoluteOffset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }
                        // Where to stay's pins aren't buttons: tapping one would do nothing.
                        .then(if (route) Modifier.clickable(role = Role.Button) { onSelect(pin.id) } else Modifier)
                        .clearAndSetSemantics {
                            testTag = "day-map-pin-${pin.id}"
                            contentDescription = label
                            if (route) {
                                role = Role.Button
                                onClick {
                                    onSelect(pin.id)
                                    true
                                }
                            }
                        },
                ) {
                    if (pin.stay) StayMapBed(accent) else DayMapBadge(pin.number, accent, isSelected, pin.checked)
                }
            }
            if (fallback) {
                BasicText(
                    stringResource(R.string.day_map_fallback),
                    Modifier.align(Alignment.TopStart).padding(8.dp).testTag("day-map-fallback"),
                    style = appText(12f, colors.textSecondary),
                )
            }
        }
    }

    private companion object {
        val PADDING = 48.dp
        val GRID = 48.dp
        const val GRID_ALPHA = 0.06f
        const val LINE_ALPHA = 0.7f
    }
}
