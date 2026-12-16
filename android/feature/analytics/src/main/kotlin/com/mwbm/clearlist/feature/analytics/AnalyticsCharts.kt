package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.ChartScale
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.CartesianDrawingContext
import com.patrykandpatrick.vico.compose.cartesian.CartesianMeasuringContext
import com.patrykandpatrick.vico.compose.cartesian.Zoom
import com.patrykandpatrick.vico.compose.cartesian.axis.Axis
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModel
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.ColumnCartesianLayerModel
import com.patrykandpatrick.vico.compose.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.compose.cartesian.layer.CartesianLayerDimensions
import com.patrykandpatrick.vico.compose.cartesian.layer.CartesianLayerPadding
import com.patrykandpatrick.vico.compose.cartesian.layer.ColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.DashedShape
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.Insets
import com.patrykandpatrick.vico.compose.common.MeasuringContext
import com.patrykandpatrick.vico.compose.common.Position
import com.patrykandpatrick.vico.compose.common.component.LineComponent
import com.patrykandpatrick.vico.compose.common.component.TextComponent
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.compose.common.data.ExtraStore
import com.patrykandpatrick.vico.compose.pie.PieChart
import com.patrykandpatrick.vico.compose.pie.PieChartHost
import com.patrykandpatrick.vico.compose.pie.PieSize
import com.patrykandpatrick.vico.compose.pie.data.PieChartModel
import com.patrykandpatrick.vico.compose.pie.data.PieValueFormatter
import com.patrykandpatrick.vico.compose.pie.rememberPieChart
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.min
import kotlin.math.sqrt

// The analytics charts on Vico, each mapped from the Swift Charts marks iOS draws (ViewsAnalyticsView.swift,
// ViewsReceiptDetailView.swift): LineMark + AreaMark + PointMark with catmull-rom interpolation, BarMark with a value
// annotation, and SectorMark donuts. Axes follow `currencyYAxis` (leading, dashed grid lines, whole-currency labels)
// and `dayXAxis` ("21 Sep" labels only); their tick choice is ChartScale's. Each chart is one TalkBack element that
// reads every mark's values, as VoiceOver reads Swift Charts' marks.

/** One mark: where it sits on the x axis (a day, or a bar's place), its value, and how TalkBack names it. */
internal data class ChartPoint(
    val x: Double,
    val y: Double,
    val label: String,
    val value: String,
)

/** The day [at] falls on in the device's calendar, as the x of a time chart. */
internal fun chartDay(at: Instant): Double =
    at
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toEpochDay()
        .toDouble()

/** The instant of a time chart's [day] (its start in the device's zone), for its labels. */
internal fun chartInstant(day: Double): Instant = LocalDate.ofEpochDay(day.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant()

/** A chart's TalkBack description: its title, then each mark's label and value. */
@Composable
internal fun chartDescription(
    title: String,
    points: List<ChartPoint>,
): String {
    if (points.isEmpty()) return stringResource(R.string.chart_no_points, title)
    val marks = points.map { stringResource(R.string.chart_point, it.label, it.value) }
    return stringResource(R.string.chart_points, title, marks.joinToString("; "))
}

/** The chart drawn in [content], read by TalkBack as [description] alone, found by tests as `chart-[name]`. */
@Composable
internal fun ChartFrame(
    name: String,
    description: String,
    height: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .testTag(AnalyticsTags.chart(name))
            .clearAndSetSemantics { contentDescription = description },
    ) { content() }
}

/** Swift Charts' axis label: 11 pt (10 pt on the date axis) in the secondary text colour. */
@Composable
private fun axisLabel(
    size: Float,
    margins: Insets = Insets(2.dp, 2.dp),
): TextComponent = rememberTextComponent(style = appText(size, ClearlistTheme.colors.textSecondary), margins = margins)

/** `AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))`: half a point, dashed, in the separator grey. */
@Composable
private fun dashedGridLine(): LineComponent =
    rememberLineComponent(
        fill = Fill(ClearlistTheme.colors.textTertiary.copy(alpha = 0.45f)),
        thickness = 0.5.dp,
        shape = remember { DashedShape(dashLength = 4.dp, gapLength = 4.dp) },
    )

/** Swift Charts' default grid line (the Nutri-Score trend's): solid, half a point. */
@Composable
private fun solidGridLine(): LineComponent =
    rememberLineComponent(fill = Fill(ClearlistTheme.colors.textTertiary.copy(alpha = 0.35f)), thickness = 0.5.dp)

/** Labels and lines at exactly [values] (days, or a fixed Nutri-Score scale), never more. */
private class FixedXPlacer(
    private val values: List<Double>,
) : HorizontalAxis.ItemPlacer {
    override fun getShiftExtremeLines(context: CartesianDrawingContext): Boolean = false

    override fun getLabelValues(
        context: CartesianDrawingContext,
        visibleXRange: ClosedFloatingPointRange<Double>,
        fullXRange: ClosedFloatingPointRange<Double>,
        maxLabelWidth: Float,
    ): List<Double> = values

    override fun getWidthMeasurementLabelValues(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        fullXRange: ClosedFloatingPointRange<Double>,
    ): List<Double> = emptyList()

    override fun getHeightMeasurementLabelValues(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        fullXRange: ClosedFloatingPointRange<Double>,
        maxLabelWidth: Float,
    ): List<Double> = values.take(1)

    override fun getStartLayerMargin(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        tickThickness: Float,
        maxLabelWidth: Float,
    ): Float = 0f

    override fun getEndLayerMargin(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        tickThickness: Float,
        maxLabelWidth: Float,
    ): Float = 0f
}

/**
 * Labels and grid lines at exactly the value axis's round numbers ([values]) and nowhere else, so a curve that
 * swings below zero adds no line for its lowest point; margins as Vico's step placer leaves them.
 */
private class FixedYPlacer(
    private val values: List<Double>,
) : VerticalAxis.ItemPlacer {
    private val base = VerticalAxis.ItemPlacer.step(shiftTopLines = false)

    override fun getShiftTopLines(context: CartesianDrawingContext): Boolean = false

    override fun getLabelValues(
        context: CartesianDrawingContext,
        axisHeight: Float,
        maxLabelHeight: Float,
        position: Axis.Position.Vertical,
    ): List<Double> = values

    override fun getWidthMeasurementLabelValues(
        context: CartesianMeasuringContext,
        axisHeight: Float,
        maxLabelHeight: Float,
        position: Axis.Position.Vertical,
    ): List<Double> = values

    override fun getHeightMeasurementLabelValues(
        context: CartesianMeasuringContext,
        position: Axis.Position.Vertical,
    ): List<Double> = values

    override fun getTopLayerMargin(
        context: CartesianMeasuringContext,
        verticalLabelPosition: Position.Vertical,
        maxLabelHeight: Float,
        maxLineThickness: Float,
    ): Float = base.getTopLayerMargin(context, verticalLabelPosition, maxLabelHeight, maxLineThickness)

    override fun getBottomLayerMargin(
        context: CartesianMeasuringContext,
        verticalLabelPosition: Position.Vertical,
        maxLabelHeight: Float,
        maxLineThickness: Float,
    ): Float = base.getBottomLayerMargin(context, verticalLabelPosition, maxLabelHeight, maxLineThickness)
}

private fun formatter(write: (Double) -> String): CartesianValueFormatter = CartesianValueFormatter { _, value, _ -> write(value) }

/** A chart that fits its width and never scrolls or zooms. */
@Composable
private fun StaticCartesianChart(
    chart: com.patrykandpatrick.vico.compose.cartesian.CartesianChart,
    model: CartesianChartModel,
    height: Dp,
) {
    CartesianChartHost(
        chart = chart,
        model = model,
        modifier = Modifier.fillMaxWidth().height(height),
        scrollState = rememberVicoScrollState(scrollEnabled = false),
        zoomState = rememberVicoZoomState(zoomEnabled = false, initialZoom = Zoom.Content, minZoom = Zoom.Content, maxZoom = Zoom.Content),
    )
}

/**
 * Spending Over Time (ViewsAnalyticsView.swift:1086-1121): the line through each bucket's spend in the accent,
 * catmull-rom, over an area fading from 30% to 5% of the accent, a point on each bucket with its whole-currency
 * amount above it; the money axis at the leading edge, dates below.
 */
@Composable
internal fun SpendingChart(
    points: List<ChartPoint>,
    money: Money,
    dates: AnalyticsDates,
    description: String,
) {
    TimeLineChart(
        name = "spending",
        points = points,
        height = 220.dp,
        description = description,
        valueLabel = { money.whole(it) },
        axisLabel = { money.whole(it) },
        dates = dates,
        area = true,
        pointDiameter = symbolDiameter(30.0),
        dataLabels = true,
    )
}

/** An item's Price History (:1411-1436): its unit price each time, line and points, prices at the leading edge. */
@Composable
internal fun PriceHistoryChart(
    points: List<ChartPoint>,
    money: Money,
    description: String,
) {
    TimeLineChart(
        name = "price-history",
        points = points,
        height = 120.dp,
        description = description,
        valueLabel = { money.of(it) },
        axisLabel = { money.of(it) },
        dates = null,
        area = false,
        pointDiameter = symbolDiameter(20.0),
        dataLabels = false,
        gridLines = false,
        axisLabelSize = 10f,
    )
}

/** SwiftUI's `symbolSize` is the symbol's area in square points; a circle of that area has this diameter. */
private fun symbolDiameter(area: Double): Dp = (2 * sqrt(area / Math.PI)).dp

@Composable
private fun TimeLineChart(
    name: String,
    points: List<ChartPoint>,
    height: Dp,
    description: String,
    valueLabel: (Double) -> String,
    axisLabel: (Double) -> String,
    dates: AnalyticsDates?,
    area: Boolean,
    pointDiameter: Dp,
    dataLabels: Boolean,
    gridLines: Boolean = true,
    axisLabelSize: Float = 11f,
) {
    val accent = ClearlistTheme.tokens.brand
    val secondary = ClearlistTheme.colors.textSecondary
    val ticks = remember(points) { ChartScale.valueTicks(points.minOf { it.y }, points.maxOf { it.y }) }
    val interpolator = remember { LineCartesianLayer.Interpolator.catmullRom() }
    // Swift Charts doesn't clip a catmull-rom curve that swings past its axis (it dips under £0 between a small and a
    // large week); Vico clips to the plot, so the plot reaches as far as the curve does, with the axis's lines kept.
    val curve = remember(points) { interpolator.getYRange(points.map { it.y }) }
    val model =
        remember(points) {
            CartesianChartModel(LineCartesianLayerModel.build { series(points.map { it.x }, points.map { it.y }) })
        }
    val dayTicks =
        remember(points) {
            ChartScale.dayTicks(points.minOf { it.x }.toLong(), points.maxOf { it.x }.toLong()).map { it.toDouble() }
        }
    val line =
        LineCartesianLayer.rememberLine(
            fill = remember(accent) { LineCartesianLayer.LineFill.single(Fill(accent)) },
            stroke = LineCartesianLayer.LineStroke.Continuous(thickness = 2.dp),
            areaFill =
                if (area) {
                    remember(accent) {
                        LineCartesianLayer.AreaFill.single(
                            Fill(Brush.verticalGradient(listOf(accent.copy(alpha = 0.3f), accent.copy(alpha = 0.05f)))),
                        )
                    }
                } else {
                    null
                },
            pointProvider =
                LineCartesianLayer.PointProvider.single(
                    LineCartesianLayer.Point(rememberShapeComponent(Fill(accent), CircleShape), pointDiameter),
                ),
            interpolator = interpolator,
            dataLabel =
                if (dataLabels) {
                    rememberTextComponent(style = appText(10f, secondary, FontWeight.Medium), margins = Insets(bottom = 6.dp))
                } else {
                    null
                },
            dataLabelValueFormatter = remember(valueLabel) { formatter(valueLabel) },
        )
    val layer =
        rememberLineCartesianLayer(
            lineProvider = remember(line) { LineCartesianLayer.LineProvider.series(line) },
            rangeProvider =
                remember(ticks, curve) {
                    CartesianLayerRangeProvider.fixed(
                        minY = minOf(ticks.min, curve.start),
                        maxY = maxOf(ticks.max, curve.endInclusive),
                    )
                },
        )
    val chart =
        rememberCartesianChart(
            layer,
            startAxis =
                VerticalAxis.rememberStart(
                    line = null,
                    tick = null,
                    label = axisLabel(axisLabelSize),
                    guideline = if (gridLines) dashedGridLine() else null,
                    valueFormatter = remember(axisLabel) { formatter(axisLabel) },
                    itemPlacer = remember(ticks) { FixedYPlacer(values = ticks.values) },
                ),
            bottomAxis =
                dates?.let {
                    HorizontalAxis.rememberBottom(
                        line = null,
                        tick = null,
                        guideline = null,
                        label = axisLabel(10f),
                        valueFormatter = remember(dates) { formatter { day -> dates.monthDay(chartInstant(day)) } },
                        itemPlacer = remember(dayTicks) { FixedXPlacer(dayTicks) },
                    )
                },
            layerPadding = remember { { CartesianLayerPadding(unscalableStart = 8.dp, unscalableEnd = 12.dp) } },
        )
    ChartFrame(name, description, height) { StaticCartesianChart(chart, model, height) }
}

/**
 * Basket Cost Over Time (ViewsBasketTrackerView.swift:396-445): the basket's like-for-like cost at each receipt in the
 * accent, catmull-rom, over an area fading from 30% to 5% of the accent, a point on each (`symbolSize(25)`), 200 tall;
 * the money axis at the leading edge with dashed grid lines and whole-currency labels; and the date axis Swift Charts
 * draws when it's given none ([ChartScale.automaticDateMarks]): dotted lines at each mark that run on beside its label,
 * the label just after its line ("31 Aug", or "Sep", or "2026" for longer strides). The dates span exactly the first
 * point to the last.
 */
@Composable
internal fun BasketCostChart(
    points: List<ChartPoint>,
    marks: ChartScale.DateMarks,
    money: Money,
    dates: AnalyticsDates,
    description: String,
) {
    val accent = ClearlistTheme.tokens.brand
    val ticks = remember(points) { ChartScale.valueTicks(points.minOf { it.y }, points.maxOf { it.y }) }
    val interpolator = remember { LineCartesianLayer.Interpolator.catmullRom() }
    val curve = remember(points) { interpolator.getYRange(points.map { it.y }) }
    val model =
        remember(points) {
            CartesianChartModel(LineCartesianLayerModel.build { series(points.map { it.x }, points.map { it.y }) })
        }
    val markDays = remember(marks) { marks.days.map { it.toEpochDay().toDouble() } }
    val line =
        LineCartesianLayer.rememberLine(
            fill = remember(accent) { LineCartesianLayer.LineFill.single(Fill(accent)) },
            stroke = LineCartesianLayer.LineStroke.Continuous(thickness = 2.dp),
            areaFill =
                remember(accent) {
                    LineCartesianLayer.AreaFill.single(
                        Fill(Brush.verticalGradient(listOf(accent.copy(alpha = 0.3f), accent.copy(alpha = 0.05f)))),
                    )
                },
            pointProvider =
                LineCartesianLayer.PointProvider.single(
                    LineCartesianLayer.Point(rememberShapeComponent(Fill(accent), CircleShape), symbolDiameter(25.0)),
                ),
            interpolator = interpolator,
        )
    val layer =
        rememberLineCartesianLayer(
            lineProvider = remember(line) { LineCartesianLayer.LineProvider.series(line) },
            rangeProvider =
                remember(ticks, curve, points) {
                    CartesianLayerRangeProvider.fixed(
                        minX = points.minOf { it.x },
                        maxX = points.maxOf { it.x },
                        minY = minOf(ticks.min, curve.start),
                        maxY = maxOf(ticks.max, curve.endInclusive),
                    )
                },
        )
    val dateLine = dottedGridLine()
    val dateLabel = tickedDateLabel(dateLine)
    val chart =
        rememberCartesianChart(
            layer,
            startAxis =
                VerticalAxis.rememberStart(
                    line = null,
                    tick = null,
                    label = axisLabel(11f),
                    guideline = dashedGridLine(),
                    valueFormatter = remember(money) { formatter { money.whole(it) } },
                    itemPlacer = remember(ticks) { FixedYPlacer(values = ticks.values) },
                ),
            bottomAxis =
                HorizontalAxis.rememberBottom(
                    line = null,
                    tick = null,
                    guideline = dateLine,
                    label = dateLabel,
                    valueFormatter =
                        remember(dates, marks.stride) {
                            formatter { day -> dateMarkText(dates, chartInstant(day), marks.stride.unit) }
                        },
                    itemPlacer = remember(markDays) { FixedXPlacer(markDays) },
                ),
            layerPadding = remember { { CartesianLayerPadding(unscalableStart = 0.dp, unscalableEnd = 3.dp) } },
        )
    ChartFrame("basket-cost", description, 200.dp) { StaticCartesianChart(chart, model, 200.dp) }
}

/** A date mark's words: "31 Aug" for days and weeks, "Sep" for months, "2026" for years. */
private fun dateMarkText(
    dates: AnalyticsDates,
    at: Instant,
    unit: ChartScale.DateUnit,
): String =
    when (unit) {
        ChartScale.DateUnit.DAY, ChartScale.DateUnit.WEEK -> dates.monthDay(at)
        ChartScale.DateUnit.MONTH -> dates.month(at)
        ChartScale.DateUnit.YEAR -> dates.year(at)
    }

/** Swift Charts' default `AxisGridLine` on a date axis: half a point, finely dotted, in the separator grey. */
@Composable
private fun dottedGridLine(): LineComponent =
    rememberLineComponent(
        fill = Fill(ClearlistTheme.colors.textTertiary.copy(alpha = 0.45f)),
        thickness = 0.5.dp,
        shape = remember { DashedShape(dashLength = 1.5.dp, gapLength = 1.5.dp) },
    )

/** A date axis label as Swift Charts' default `AxisMarks` lays it out: just after its mark, whose [tick] runs beside it. */
@Composable
private fun tickedDateLabel(tick: LineComponent): TextComponent {
    val style = appText(11f, ClearlistTheme.colors.textSecondary)
    return remember(style, tick) { TickedTextComponent(style, tick) }
}

/**
 * Draws its text starting 3 pt after the x it's given, rather than centred on it, and [tick] from the text's top to
 * its foot at that x: Swift Charts' `AxisTick(length: .label)` beside a leading-aligned `AxisValueLabel`.
 */
private class TickedTextComponent(
    style: TextStyle,
    private val tick: LineComponent,
) : TextComponent(style, 1, TextOverflow.Clip, Insets(top = 3.dp), Insets.Zero, null, TextComponent.MinWidth.fixed(0.dp)) {
    override fun draw(
        context: com.patrykandpatrick.vico.compose.common.DrawingContext,
        text: CharSequence,
        x: Float,
        y: Float,
        horizontalPosition: Position.Horizontal,
        verticalPosition: Position.Vertical,
        maxWidth: Int,
        maxHeight: Int,
        rotationDegrees: Float,
    ) {
        val density = context.density.density
        tick.drawVertical(context, x, y, y + getHeight(context, text) + TICK_OVERHANG * density)
        super.draw(
            context,
            text,
            x + LABEL_GAP * density,
            y,
            Position.Horizontal.End,
            verticalPosition,
            Int.MAX_VALUE,
            maxHeight,
            rotationDegrees,
        )
    }

    private companion object {
        const val LABEL_GAP = 3f
        const val TICK_OVERHANG = 2f
    }
}

/**
 * The Nutri-Score trend (:687-715): the average score (A = 5 … E = 1) per bucket in the accent, catmull-rom, over a
 * 15% accent area, on a fixed 1…5 scale whose grid lines are labelled E, D, C, B, A.
 */
@Composable
internal fun NutriScoreTrendChart(
    points: List<ChartPoint>,
    description: String,
) {
    val accent = ClearlistTheme.tokens.brand
    val model =
        remember(points) {
            CartesianChartModel(LineCartesianLayerModel.build { series(points.map { it.x }, points.map { it.y }) })
        }
    val line =
        LineCartesianLayer.rememberLine(
            fill = remember(accent) { LineCartesianLayer.LineFill.single(Fill(accent)) },
            stroke = LineCartesianLayer.LineStroke.Continuous(thickness = 2.dp),
            areaFill = remember(accent) { LineCartesianLayer.AreaFill.single(Fill(accent.copy(alpha = 0.15f)), splitY = { 1 }) },
            interpolator = remember { LineCartesianLayer.Interpolator.catmullRom() },
        )
    val layer =
        rememberLineCartesianLayer(
            lineProvider = remember(line) { LineCartesianLayer.LineProvider.series(line) },
            rangeProvider = remember { CartesianLayerRangeProvider.fixed(minY = 1.0, maxY = 5.0) },
        )
    val letters = listOf("", "E", "D", "C", "B", "A")
    val chart =
        rememberCartesianChart(
            layer,
            endAxis =
                VerticalAxis.rememberEnd(
                    line = null,
                    tick = null,
                    label = axisLabel(11f),
                    guideline = solidGridLine(),
                    valueFormatter = remember { formatter { letters.getOrElse(it.toInt()) { "" } } },
                    itemPlacer = remember { FixedYPlacer(values = listOf(1.0, 2.0, 3.0, 4.0, 5.0)) },
                ),
            layerPadding = remember { { CartesianLayerPadding(unscalableStart = 4.dp, unscalableEnd = 4.dp) } },
        )
    ChartFrame("nutri-score-trend", description, 180.dp) { StaticCartesianChart(chart, model, 180.dp) }
}

/**
 * A bar per [points] entry (:931-951, :984-998, :1240-1254): Store Comparison's average spend per store in the accent
 * fill, the household's spend per member in each member's colour, points over time in yellow; rounded [cornerRadius],
 * the value (whole currency, or points) above each bar, the value axis at the leading edge. [dates] puts days on the
 * bottom axis (Points Over Time); without it each bar is named by its [ChartPoint.label].
 */
@Composable
internal fun BarChart(
    name: String,
    points: List<ChartPoint>,
    colors: List<Brush>,
    cornerRadius: Dp,
    height: Dp,
    description: String,
    valueLabel: ((Double) -> String)?,
    axisLabel: (Double) -> String,
    dates: AnalyticsDates? = null,
) {
    val ticks = remember(points) { ChartScale.valueTicks(points.minOf { it.y }, points.maxOf { it.y }) }
    val model =
        remember(points) {
            CartesianChartModel(ColumnCartesianLayerModel.build { series(points.map { it.x }, points.map { it.y }) })
        }
    val names = points.map { it.label }
    val secondary = ClearlistTheme.colors.textSecondary
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Swift Charts gives each bar about seven tenths of its band (the bands share the plot's width).
        val slots = if (dates == null) points.size else ((points.maxOf { it.x } - points.minOf { it.x }) / xStep(points) + 1).toInt()
        val band = (maxWidth - AXIS_ALLOWANCE) / slots.coerceAtLeast(1)
        val thickness = (band * BAR_SHARE).coerceIn(4.dp, 120.dp)
        val columns =
            colors.map { brush ->
                LineComponent(fill = Fill(brush), thickness = thickness, shape = RoundedCornerShape(cornerRadius))
            }
        val layer =
            rememberColumnCartesianLayer(
                columnProvider = remember(columns) { EntryColumns(columns) },
                columnCollectionSpacing = band - thickness,
                dataLabel = valueLabel?.let { rememberTextComponent(style = appText(11f, secondary, FontWeight.Medium)) },
                dataLabelValueFormatter = remember(valueLabel) { formatter { valueLabel?.invoke(it) ?: "" } },
                rangeProvider = remember(ticks) { CartesianLayerRangeProvider.fixed(minY = ticks.min, maxY = ticks.max) },
            )
        val dayTicks =
            remember(points) {
                ChartScale.dayTicks(points.minOf { it.x }.toLong(), points.maxOf { it.x }.toLong()).map { it.toDouble() }
            }
        val chart =
            rememberCartesianChart(
                layer,
                startAxis =
                    VerticalAxis.rememberStart(
                        line = null,
                        tick = null,
                        label = axisLabel(11f),
                        guideline = dashedGridLine(),
                        valueFormatter = remember(axisLabel) { formatter(axisLabel) },
                        itemPlacer = remember(ticks) { FixedYPlacer(values = ticks.values) },
                    ),
                bottomAxis =
                    if (dates != null) {
                        HorizontalAxis.rememberBottom(
                            line = null,
                            tick = null,
                            guideline = null,
                            label = axisLabel(10f),
                            valueFormatter = remember(dates) { formatter { day -> dates.monthDay(chartInstant(day)) } },
                            itemPlacer = remember(dayTicks) { FixedXPlacer(dayTicks) },
                        )
                    } else {
                        HorizontalAxis.rememberBottom(
                            line = null,
                            tick = null,
                            guideline = dashedGridLine(),
                            label = axisLabel(11f),
                            valueFormatter = remember(names) { formatter { names.getOrElse(it.toInt()) { "" } } },
                            // Every bar named under it (cut short to its band), grid lines between the bands.
                            itemPlacer = remember { HorizontalAxis.ItemPlacer.segmented() },
                        )
                    },
            )
        ChartFrame(name, description, height) { StaticCartesianChart(chart, model, height) }
    }
}

/** The x step between [points] (days apart, or 1 for named bars): the smallest gap between neighbours. */
private fun xStep(points: List<ChartPoint>): Double =
    points
        .map { it.x }
        .sorted()
        .zipWithNext { a, b -> b - a }
        .filter { it > 0 }
        .minOrNull() ?: 1.0

/** Room for the value axis's labels, taken from the bars' bands. */
private val AXIS_ALLOWANCE = 40.dp

/** The share of its band a bar fills (measured on docs/ios-reference/analytics/analytics-stores-native-light.png). */
private const val BAR_SHARE = 0.7f

/** Each bar its own colour, by its place in the series (Swift's per-mark `foregroundStyle`). */
private class EntryColumns(
    private val columns: List<LineComponent>,
) : ColumnCartesianLayer.ColumnProvider {
    override fun getColumn(
        entry: ColumnCartesianLayerModel.Entry,
        extraStore: ExtraStore,
    ): LineComponent = if (columns.size == 1) columns[0] else columns[entry.x.toInt().mod(columns.size)]

    override fun getWidestSeriesColumn(
        seriesKey: Any,
        seriesIndex: Int,
        extraStore: ExtraStore,
    ): LineComponent = columns.first()
}

/** SwiftUI's `Color.gradient`: the colour with a slightly lighter top. */
internal fun Color.gradient(): Brush = Brush.verticalGradient(listOf(lerp(this, Color.White, 0.18f), this))

/**
 * A slice: its colour and what sits inside it (the receipt's P, C and F), if anything, in white, or in black when
 * [darkInside] (on a light slice: white on the fat's yellow was 1.5:1).
 */
internal data class DonutSlice(
    val value: Double,
    val color: Color,
    val inside: String? = null,
    val darkInside: Boolean = false,
)

/**
 * A SectorMark donut (:1186-1195, :1004-1013, :590-598): slices clockwise from the top, a hole 60% of the radius,
 * [spacing] between slices (Swift's `angularInset: 2` on each side). Swift's `cornerRadius: 4` on the slices isn't
 * drawn: Vico's slices have square corners.
 */
@Composable
internal fun DonutChart(
    name: String,
    slices: List<DonutSlice>,
    height: Dp,
    description: String,
    spacing: Dp = 0.dp,
) {
    val whiteText = rememberTextComponent(style = appText(11f, Color.White, FontWeight.Bold))
    val blackText = rememberTextComponent(style = appText(11f, Color.Black, FontWeight.Bold))
    val chart =
        rememberPieChart(
            sliceProvider =
                remember(slices, whiteText, blackText) {
                    val labelled = slices.any { it.inside != null }
                    val white = PieChart.SliceLabel.Inside(whiteText)
                    val black = PieChart.SliceLabel.Inside(blackText)
                    PieChart.SliceProvider.series(
                        slices.map {
                            PieChart.Slice(
                                fill = Fill(it.color),
                                label =
                                    if (!labelled) {
                                        null
                                    } else if (it.darkInside) {
                                        black
                                    } else {
                                        white
                                    },
                            )
                        },
                    )
                },
            spacing = spacing,
            innerSize = remember { HoleRatio(DONUT_HOLE) },
            startAngle = -90f,
            valueFormatter = remember(slices) { PieValueFormatter { _, _, index -> slices.getOrNull(index)?.inside ?: "" } },
        )
    val model = remember(slices) { PieChartModel.build(*slices.map { it.value.toFloat() }.toTypedArray()) }
    ChartFrame(name, description, height) {
        PieChartHost(chart, model, Modifier.fillMaxWidth().height(height), chartAreaHeight = height)
    }
}

/** Swift's `innerRadius: .ratio(r)`: the hole is [ratio] of the outer radius. */
private class HoleRatio(
    private val ratio: Float,
) : PieSize.Inner {
    override fun getRadius(
        context: MeasuringContext,
        availableWidth: Float,
        availableHeight: Float,
    ): Float = ratio * min(availableWidth, availableHeight) / 2f
}

private const val DONUT_HOLE = 0.6f

/**
 * Calories by Category (:727-744): a bar per category, as long as its share of the calories, in its aisle colour,
 * each under its name, with Swift Charts' percent axis below (0%, 25%, 50%…). Drawn in Compose: Vico has no
 * horizontal bars.
 */
@Composable
internal fun HorizontalBarChart(
    bars: List<Triple<String, Double, Color>>,
    description: String,
    axisLabel: (Double) -> String,
) {
    val colors = ClearlistTheme.colors
    val ticks = remember(bars) { ChartScale.valueTicks(0.0, bars.maxOfOrNull { it.second } ?: 0.0) }
    val grid = colors.textTertiary.copy(alpha = 0.35f)
    val labelStyle: TextStyle = appText(11f, colors.textSecondary)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(AnalyticsTags.chart("calories"))
            .clearAndSetSemantics { contentDescription = description },
    ) {
        for ((name, value, color) in bars) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(grid))
            Column(Modifier.fillMaxWidth().height(BAR_ROW - 0.5.dp), verticalArrangement = Arrangement.Center) {
                Line(name, labelStyle, Modifier.padding(start = 4.dp))
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    val share = (value / ticks.max).coerceIn(0.0, 1.0).toFloat()
                    Box(Modifier.width(maxWidth * share).height(8.dp).background(color, RoundedCornerShape(2.dp)))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(grid))
        BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp)) {
            val width = maxWidth
            for (tick in ticks.values.dropLast(1)) {
                Line(
                    axisLabel(tick),
                    labelStyle,
                    Modifier.padding(start = width * (tick / ticks.max).toFloat() + 4.dp, top = 3.dp),
                )
            }
        }
    }
}

private val BAR_ROW = 36.dp

/** A coloured dot and its words, as the legends draw them. */
@Composable
internal fun LegendDot(
    color: Color,
    text: String,
    style: TextStyle,
    size: Dp = 8.dp,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(size).background(color, CircleShape))
        Line(text, style)
    }
}
