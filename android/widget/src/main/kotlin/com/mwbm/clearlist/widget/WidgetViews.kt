package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetCountdown
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetRingColor
import com.mwbm.clearlist.core.featureslogic.WidgetRow
import com.mwbm.clearlist.core.platform.AppEntry
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.Shape
import com.mwbm.clearlist.widget.theme.TypefaceKind
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetMetrics
import com.mwbm.clearlist.widget.theme.WidgetPalette
import com.mwbm.clearlist.widget.theme.faded
import com.mwbm.clearlist.widget.theme.flatten
import com.mwbm.clearlist.widget.theme.resolve
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/*
 * The widget's three sizes and its empty state, as iOS's ClearlistWidgetViews.swift draws them (WidgetKit sizes in
 * points are dp here, and text keeps iOS's fixed point sizes whatever the font scale, as WidgetKit's does), with ClearList
 * PR #3's countdown row. The whole widget opens its list; a large widget's row ticks its item instead.
 */

/** The system's 16 pt content margins around a widget's content. */
internal val CONTENT_MARGIN: Dp = 16.dp

// A medium widget's row and a large one's are as tall as iOS's (a 15 pt emoji with 2 pt above and below; a 15 pt circle
// with 4): Android's emoji font is taller than its text, so the rows are given iOS's height rather than the font's
// (WidgetMetrics.mediumRowHeight and largeRowHeight, by style).

/** San Francisco's line height per point of type, which the header and countdown rows take for the same reason. */
private const val LINE_HEIGHT: Float = 1.2f
private val COUNTDOWN_ROW: Dp = (12 * LINE_HEIGHT).dp

/** iOS's fixed point sizes: [points] whatever the font scale, as WidgetKit's `.system(size:)` text. */
@Composable
internal fun fixed(points: Float): TextUnit {
    val scale = LocalContext.current.resources.configuration.fontScale
    return (points / scale).sp
}

private fun weight(
    bold: Boolean = false,
    medium: Boolean = false,
): FontWeight =
    when {
        bold -> FontWeight.Bold
        medium -> FontWeight.Medium
        else -> FontWeight.Normal
    }

/** An SF Symbol as iOS sizes it beside text of [points] (the design system's Material Symbols box, 1.25 × the size). */
@Composable
private fun Symbol(
    name: String,
    points: Float,
    tint: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
) {
    val drawable = ClearlistIcons.forSymbol(name) ?: return
    Image(
        provider = ImageProvider(drawable),
        contentDescription = null,
        modifier = modifier.size((points * 1.25f).dp),
        colorFilter = ColorFilter.tint(tint),
    )
}

/** Opens the list (iOS `.widgetURL(listURL(s))`): the app's own `clearlist://list?id=` link. */
internal fun openList(
    context: Context,
    link: String,
): Action = actionStartActivity(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(context.packageName))

/** A whole widget's tap: it opens the list ([openList]); [description] is what a screen reader says for all of it. */
private fun GlanceModifier.opensList(
    context: Context,
    link: String,
    description: String? = null,
): GlanceModifier =
    semantics {
        testTag = WIDGET_TAG
        if (description != null) contentDescription = description
    }.clickable(openList(context, link))

/**
 * What a screen reader says for a list's header, one sentence (iOS `WidgetListSnapshot.spokenSummary`,
 * UtilitiesAppGroup.swift:506-512): "Groceries, 3 of 8 collected", or "Groceries, 45 percent of budget used".
 */
internal fun Context.spokenSummary(snapshot: WidgetListSnapshot): String {
    val ratio = snapshot.budgetUsageRatio?.coerceIn(0.0, WidgetContent.MAX_RATIO)
    return if (ratio != null) {
        getString(R.string.widget_summary_budget, snapshot.name, Math.round(ratio * 100).toInt())
    } else {
        getString(R.string.widget_summary_count, snapshot.name, snapshot.checkedCount, snapshot.totalCount)
    }
}

/** A row's one phrase for a screen reader: "🥛 Milk, 2 L" (iOS combines the emoji, name and quantity). */
private fun spokenRow(
    context: Context,
    row: WidgetRow,
): String {
    val spoken =
        if (row.quantityText.isEmpty()) "${row.item.emoji} ${row.item.name}" else "${row.item.emoji} ${row.item.name}, ${row.quantityText}"
    // A tick waiting for an admin says so (docs/groups/DESIGN.md D40): the clock is not read out.
    return if (row.item.isPending) "$spoken, ${context.getString(R.string.widget_pending)}" else spoken
}

/** The widget's content, which opens its list. */
internal const val WIDGET_TAG: String = "widget"

/** The final day's ticking countdown. */
internal const val COUNTDOWN_TIMER_TAG: String = "widget-countdown-timer"

/** The medium widget's accent line and the large widget's progress bar. */
internal const val ACCENT_LINE_TAG: String = "widget-accent-line"
internal const val PROGRESS_TAG: String = "widget-progress"

/** A large widget's row, by its item's id. */
internal fun rowTag(itemId: String): String = "widget-row-$itemId"

/** Whether the widget is drawn dark now. */
private fun Context.isNight(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

/**
 * How one widget is drawn: its [look], the [palette] for its list and the [metrics] of the look. Built once per
 * composition by [rememberSkin].
 */
internal class WidgetSkin(
    val look: WidgetLook,
    val palette: WidgetPalette,
    val metrics: WidgetMetrics,
) {
    /** The colour of [provider] as the launcher draws it now, flat over the widget's container (an image's tint can't be translucent). */
    fun solid(
        context: Context,
        provider: ColorProvider,
        alpha: Float = 1f,
    ): Color = flatten(provider.resolve(context), alpha, palette.container.resolve(context))

    /** The face a count is set in (Ledger's and Compact's are monospace; Glance has no bundled faces, DESIGN W5). */
    fun countStyle(
        color: ColorProvider,
        size: TextUnit,
        weight: FontWeight = FontWeight.Bold,
    ): TextStyle =
        TextStyle(
            color = color,
            fontSize = size,
            fontWeight = weight,
            fontFamily = if (look.typeface == TypefaceKind.MONO_COUNTS) FontFamily.Monospace else null,
        )
}

/** The skin of [look] for a list coloured [listHex]; Material You reads the system's colours. */
@Composable
internal fun rememberSkin(
    look: WidgetLook,
    listHex: String,
): WidgetSkin {
    val palette =
        if (look.style == LookStyle.MATERIAL_YOU) {
            WidgetPalette.materialYou(GlanceTheme.colors, listHex)
        } else {
            remember(look.style, listHex) { WidgetPalette.of(look.style, listHex) }
        }
    return WidgetSkin(look, palette, remember(look.style) { WidgetMetrics.of(look.style) })
}

/** The background every size sits on (iOS `.containerBackground`), the system's corners. */
@Composable
internal fun WidgetFrame(
    skin: WidgetSkin,
    modifier: GlanceModifier = GlanceModifier,
    content: @Composable () -> Unit,
) {
    val background = modifier.fillMaxSize().background(skin.palette.container)
    // The launcher's own corners from Android 12; earlier launchers draw widgets square.
    val rounded =
        if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.S
        ) {
            background.cornerRadius(android.R.dimen.system_app_widget_background_radius)
        } else {
            background
        }
    Box(modifier = rounded.padding(CONTENT_MARGIN), contentAlignment = Alignment.Center) { content() }
}

// Small: the ring, its count or budget, then the list's emoji and name.

/** The ring's colour: the list's, or SwiftUI's orange and red near and over the budget. */
private fun ringColor(
    skin: WidgetSkin,
    context: Context,
    color: WidgetRingColor,
): Pair<Color, Color> {
    val p = skin.palette
    if (color == WidgetRingColor.ACCENT) return p.ringProgress.resolve(context) to p.ringTrack.resolve(context)
    val system = WidgetPalette.ring(p, color, context.isNight()).resolve(context)
    // A budget ring's track follows it on Native, as iOS's does; the other styles keep their own track.
    val track =
        if (skin.look.style == LookStyle.NATIVE) system.faded(0.18f) else p.ringTrack.resolve(context)
    return system to track
}

@Composable
internal fun SmallWidget(
    skin: WidgetSkin,
    content: WidgetContent.Small,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val p = skin.palette
    val m = skin.metrics
    val (progress, track) = ringColor(skin, context, content.ringColor)
    val density = context.resources.displayMetrics.density
    val ring =
        remember(content.ring, progress, track, density, m) {
            ringBitmap(content.ring, progress, track, m.ringPoints, m.ringStroke, m.roundCaps, density)
        }
    Column(
        // The ring, count, emoji and name are one sentence, not four fragments.
        modifier = GlanceModifier.fillMaxSize().opensList(context, content.link, context.spokenSummary(s)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = GlanceModifier.size(m.ringPoints.dp), contentAlignment = Alignment.Center) {
            Image(provider = ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(m.ringPoints.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val percent = content.budgetPercent
                if (percent != null) {
                    Text(percent, style = skin.countStyle(p.text, fixed(m.countPoints - 2f)))
                    Text(
                        context.getString(R.string.widget_budget),
                        style = TextStyle(color = p.textSecondary, fontSize = fixed(10f), fontWeight = FontWeight.Medium),
                    )
                } else {
                    Text(content.checkedText, style = skin.countStyle(p.text, fixed(m.countPoints)))
                    Text(
                        content.totalText,
                        style = TextStyle(color = p.textSecondary, fontSize = fixed(m.captionPoints), fontWeight = FontWeight.Medium),
                    )
                }
            }
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Marker(skin, context)
            Text(s.emoji, style = TextStyle(fontSize = fixed(13f)))
            Spacer(GlanceModifier.width(4.dp))
            Text(
                s.name,
                style = TextStyle(color = p.text, fontSize = fixed(12f), fontWeight = weight(medium = true)),
                maxLines = 1,
            )
        }
    }
}

/** The list's colour as a dot before its name (Native and Compact; "the list colour as a dot"). */
@Composable
private fun Marker(
    skin: WidgetSkin,
    context: Context,
) {
    val points = skin.metrics.markerPoints ?: return
    val color = skin.palette.marker?.resolve(context) ?: return
    val density = context.resources.displayMetrics.density
    val dot = remember(color, points, density) { shapeBitmap(Shape.CIRCLE, points, null, color, density) }
    Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(points.dp))
    Spacer(GlanceModifier.width(5.dp))
}

/** The ring: its track and the arc from the top, clockwise, with round ends (Ledger's are butt). */
internal fun ringBitmap(
    value: Double,
    color: Color,
    track: Color,
    points: Float,
    strokePoints: Float,
    round: Boolean,
    density: Float,
): Bitmap {
    val size = (points * density).roundToInt()
    val stroke = strokePoints * density
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val bounds = RectF(stroke / 2, stroke / 2, size - stroke / 2, size - stroke / 2)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }
    paint.color = track.toArgb()
    canvas.drawOval(bounds, paint)
    if (value > 0) {
        paint.color = color.toArgb()
        paint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        canvas.drawArc(bounds, -90f, (360 * value.coerceIn(0.0, 1.0)).toFloat(), false, paint)
    }
    return bitmap
}

/**
 * A circle or square of [points], filled when [strokePoints] is null and else outlined that thick (a list's dot, a row's
 * checkbox). The outline is drawn inside the bounds, as SwiftUI's `strokeBorder` is.
 */
internal fun shapeBitmap(
    shape: Shape,
    points: Float,
    strokePoints: Float?,
    color: Color,
    density: Float,
): Bitmap {
    val size = (points * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() }
    val inset = if (strokePoints == null) 0f else strokePoints * density / 2
    if (strokePoints != null) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokePoints * density
    }
    val bounds = RectF(inset, inset, size - inset, size - inset)
    if (shape == Shape.CIRCLE) canvas.drawOval(bounds, paint) else canvas.drawRect(bounds, paint)
    return bitmap
}

// Medium and large: the header, the countdown, a divider, the rows.

@Composable
private fun Header(
    skin: WidgetSkin,
    emoji: String,
    name: String,
    count: String,
    points: Float,
    countPoints: Float,
    summary: String,
) {
    val context = LocalContext.current
    val p = skin.palette
    Row(
        modifier = GlanceModifier.fillMaxWidth().height((points * LINE_HEIGHT).dp).semantics { contentDescription = summary },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Marker(skin, context)
        Text(emoji, style = TextStyle(fontSize = fixed(points)))
        Spacer(GlanceModifier.width(5.dp))
        Text(
            name,
            style = TextStyle(color = p.text, fontSize = fixed(points), fontWeight = FontWeight.Bold),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(5.dp))
        Text(count, style = skin.countStyle(p.textSecondary, fixed(countPoints), FontWeight.Normal))
    }
}

/** The header's rule: iOS `Divider()` (a hairline) or Ledger's 1 pt rule; Tint and Soft draw none. */
@Composable
private fun HeaderRule(skin: WidgetSkin) {
    val color = skin.palette.headerRule ?: return
    val width = skin.metrics.headerRule
    if (width <= 0.dp) return
    Box(GlanceModifier.fillMaxWidth().height(width).background(color)) {}
}

/** A hairline between rows, where the style draws them (Ledger, Compact). */
@Composable
private fun RowSeparator(skin: WidgetSkin) {
    val color = skin.palette.rowSeparator ?: return
    if (!skin.metrics.rowSeparators) return
    Box(GlanceModifier.fillMaxWidth().height(0.5.dp).background(color)) {}
}

/** The rows' ground: Soft's `surface` panel, nesting in the widget's corner; the other styles draw none. */
@Composable
private fun RowsPanel(
    skin: WidgetSkin,
    content: @Composable () -> Unit,
) {
    val panel = skin.palette.panel
    val radius = skin.metrics.panelRadius
    if (panel == null || radius == null) {
        content()
        return
    }
    val rounded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceModifier.cornerRadius(radius) else GlanceModifier
    Box(modifier = rounded.fillMaxWidth().background(panel).padding(horizontal = 10.dp, vertical = 4.dp)) { content() }
}

/** Glance draws at most ten children in a column, and a row with its rule is two: the rows go in columns of [CHUNK] each. */
private const val CHUNK = 4

/** [rows] one under another, each drawn by [row] with its index. */
@Composable
private fun RowsColumn(
    rows: List<WidgetRow>,
    row: @Composable (index: Int, row: WidgetRow) -> Unit,
) {
    Column(GlanceModifier.fillMaxWidth()) {
        rows.withIndex().chunked(CHUNK).forEach { chunk ->
            Column(GlanceModifier.fillMaxWidth()) {
                chunk.forEach { (index, item) -> row(index, item) }
            }
        }
    }
}

@Composable
internal fun MediumWidget(
    skin: WidgetSkin,
    content: WidgetContent.Medium,
    now: Instant,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val p = skin.palette
    val m = skin.metrics
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(skin, s.emoji, s.name, content.countText, points = m.mediumName, countPoints = 12f, summary = context.spokenSummary(s))
        Spacer(GlanceModifier.height(6.dp))
        content.countdown?.let {
            Countdown(skin, it, now)
            Spacer(GlanceModifier.height(5.dp))
        }
        HeaderRule(skin)
        Spacer(GlanceModifier.height(5.dp))
        // In a column of their own: Glance draws at most ten children in one.
        RowsPanel(skin) {
            RowsColumn(content.rows) { index, row ->
                if (index > 0) RowSeparator(skin)
                Row(
                    modifier =
                        GlanceModifier.fillMaxWidth().height(m.mediumRowHeight).semantics {
                            contentDescription = spokenRow(context, row)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(row.item.emoji, style = TextStyle(fontSize = fixed(m.mediumEmoji)))
                    Spacer(GlanceModifier.width(6.dp))
                    Text(
                        row.item.name,
                        style = TextStyle(color = p.text, fontSize = fixed(m.mediumText)),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    if (row.quantityText.isNotEmpty()) {
                        Spacer(GlanceModifier.width(6.dp))
                        Text(row.quantityText, style = TextStyle(color = p.textSecondary, fontSize = fixed(11f)))
                    }
                    // A pending tick shows unticked, with a clock where the row has room (docs/groups/DESIGN.md D40).
                    if (row.item.isPending) {
                        Spacer(GlanceModifier.width(6.dp))
                        Symbol("clock", 11f, ColorProvider(skin.solid(context, p.pending)))
                    }
                }
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        // Native's accent line, at 65%.
        if (m.accentLine) {
            Box(
                GlanceModifier
                    .semantics { testTag = ACCENT_LINE_TAG }
                    .fillMaxWidth()
                    .height(3.dp)
                    .cornerRadius(1.5.dp)
                    .background(ColorProvider(skin.solid(context, p.accentLine, 0.65f))),
            ) {}
        }
    }
}

@Composable
internal fun LargeWidget(
    skin: WidgetSkin,
    content: WidgetContent.Large,
    now: Instant,
    width: Dp,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val m = skin.metrics
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(skin, s.emoji, s.name, content.countText, points = m.largeName, countPoints = 13f, summary = context.spokenSummary(s))
        Spacer(GlanceModifier.height(8.dp))
        content.countdown?.let {
            Countdown(skin, it, now)
            Spacer(GlanceModifier.height(6.dp))
        }
        HeaderRule(skin)
        Spacer(GlanceModifier.height(6.dp))
        // In a column of their own: Glance draws at most ten children in one.
        RowsPanel(skin) {
            RowsColumn(content.rows) { index, row ->
                if (index > 0) RowSeparator(skin)
                LargeRow(skin, row, content.interactive)
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        ProgressBar(skin, content.progress, width - CONTENT_MARGIN * 2)
    }
}

/**
 * One item to tick (iOS `Button(intent: ToggleItemIntent(…))`): the style's checkbox, the emoji, the name and the amount.
 * On a view-only copy it can't be pressed and is drawn as SwiftUI draws a disabled button.
 */
@Composable
private fun LargeRow(
    skin: WidgetSkin,
    row: WidgetRow,
    interactive: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    // A disabled button's label (measured from iOS's view-only reference).
    val dim = if (interactive) 1f else DISABLED_ALPHA
    val label = if (interactive) p.text else ColorProvider(p.text.resolve(context).faded(dim))
    val secondary = if (interactive) p.textSecondary else ColorProvider(p.textSecondary.resolve(context).faded(dim))
    val base =
        GlanceModifier.fillMaxWidth().height(m.largeRowHeight).semantics {
            testTag = rowTag(row.item.id)
            contentDescription = spokenRow(context, row)
        }
    val modifier =
        if (interactive) {
            base.clickable(
                actionRunCallback<ToggleItemAction>(
                    actionParametersOf(
                        ToggleItemAction.LIST_ID to row.listId,
                        ToggleItemAction.ITEM_ID to row.item.id,
                        ToggleItemAction.IS_CHECKED to row.item.isChecked,
                        ToggleItemAction.ACCOUNT_SCOPE to row.accountScope,
                    ),
                ),
            )
        } else {
            base
        }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        // A pending tick's circle is a clock: it shows unticked, waiting for an admin (docs/groups/DESIGN.md D40).
        if (row.item.isPending) {
            Symbol("clock", m.checkboxPoints, ColorProvider(skin.solid(context, p.pending, dim)))
        } else {
            val density = context.resources.displayMetrics.density
            val outline = p.checkboxOutline.resolve(context).faded(dim)
            val box =
                remember(outline, m, density) {
                    shapeBitmap(m.checkboxShape, m.checkboxPoints, m.checkboxStroke, outline, density)
                }
            Image(ImageProvider(box), contentDescription = null, modifier = GlanceModifier.size(m.checkboxPoints.dp))
        }
        Spacer(GlanceModifier.width(8.dp))
        val emoji = TextStyle(fontSize = fixed(m.largeEmoji))
        Text(row.item.emoji, style = if (interactive) emoji else emoji.copy(color = ColorProvider(Color.Black.faded(dim))))
        Spacer(GlanceModifier.width(8.dp))
        Text(
            row.item.name,
            style = TextStyle(color = label, fontSize = fixed(m.largeText)),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        if (row.quantityText.isNotEmpty()) {
            Spacer(GlanceModifier.width(8.dp))
            Text(row.quantityText, style = TextStyle(color = secondary, fontSize = fixed(12f)))
        }
    }
}

/** How SwiftUI draws a disabled button's label in a widget. */
internal const val DISABLED_ALPHA: Float = 0.5f

/** The large widget's progress: the style's bar (a capsule, or Ledger's 1 pt line), filled in its progress colour. */
@Composable
private fun ProgressBar(
    skin: WidgetSkin,
    progress: Double,
    width: Dp,
) {
    val m = skin.metrics
    val filled = (width.value * progress.coerceIn(0.0, 1.0)).toFloat().dp
    val radius = (m.barHeight.value / 2).dp

    fun GlanceModifier.shaped(): GlanceModifier = if (m.barRound) cornerRadius(radius) else this
    Box(
        GlanceModifier
            .semantics { testTag = PROGRESS_TAG }
            .fillMaxWidth()
            .height(m.barHeight)
            .shaped()
            .background(skin.palette.barTrack),
    ) {
        if (filled > 0.dp) {
            Box(
                GlanceModifier
                    .width(filled)
                    .height(m.barHeight)
                    .shaped()
                    .background(skin.palette.barFill),
            ) {}
        }
    }
}

/**
 * The countdown row (PR #3's `WidgetEventCountdown`): 12 pt semibold in the list's colour (white on Tint), `timer` with
 * the time to go, or `party.popper.fill` and "It's time!". In the final day the time ticks by itself: WidgetKit's timer
 * text there is a RemoteViews [android.widget.Chronometer] counting down here, as PLAN §6.3 decided.
 */
@Composable
private fun Countdown(
    skin: WidgetSkin,
    countdown: WidgetCountdown,
    now: Instant,
) {
    val context = LocalContext.current
    val accent = skin.palette.accentText
    val flat = ColorProvider(skin.solid(context, accent))
    val style = TextStyle(color = accent, fontSize = fixed(12f), fontWeight = FontWeight.Medium)
    Row(modifier = GlanceModifier.height(COUNTDOWN_ROW), verticalAlignment = Alignment.CenterVertically) {
        when (countdown) {
            is WidgetCountdown.Relative -> {
                Symbol("timer", 12f, flat)
                Spacer(GlanceModifier.width(4.dp))
                Text(countdown.text, style = style, maxLines = 1)
            }
            is WidgetCountdown.Timer -> {
                Symbol("timer", 12f, flat)
                Spacer(GlanceModifier.width(4.dp))
                AndroidRemoteViews(
                    timerViews(context, countdown.until, now, accent.resolve(context)),
                    GlanceModifier.semantics {
                        testTag =
                            COUNTDOWN_TIMER_TAG
                    },
                )
            }
            WidgetCountdown.ItsTime -> {
                Symbol("party.popper.fill", 12f, flat)
                Spacer(GlanceModifier.width(4.dp))
                Text(context.getString(R.string.widget_its_time), style = style, maxLines = 1)
            }
        }
    }
}

/** A Chronometer ([layout]) of [sizeDp] counting down to [until], ticking on the home screen without the app (iOS `Text(timerInterval:countsDown:)`). */
internal fun timerViews(
    context: Context,
    until: Instant,
    now: Instant,
    color: Color,
    sizeDp: Float = 12f,
    layout: Int = R.layout.widget_countdown_timer,
): RemoteViews {
    val left = Duration.between(now, until).toMillis()
    return RemoteViews(context.packageName, layout).apply {
        setChronometer(R.id.widget_countdown_timer, SystemClock.elapsedRealtime() + left, null, true)
        setChronometerCountDown(R.id.widget_countdown_timer, true)
        setTextColor(R.id.widget_countdown_timer, color.toArgb())
        setTextViewTextSize(R.id.widget_countdown_timer, android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp)
    }
}

/** No list yet (iOS `WidgetEmptyStateView`): `checklist` and "Open Clearlist\nto sync lists", opening the app. */
@Composable
internal fun EmptyWidget(skin: WidgetSkin) {
    val context = LocalContext.current
    val open = actionStartActivity(AppEntry.launchIntent(context) ?: Intent())
    Column(
        modifier = GlanceModifier.fillMaxSize().clickable(open),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("checklist", 30f, ColorProvider(skin.solid(context, skin.palette.textSecondary)))
        Spacer(GlanceModifier.height(8.dp))
        Text(
            context.getString(R.string.widget_empty),
            style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(12f), textAlign = TextAlign.Center),
        )
    }
}
