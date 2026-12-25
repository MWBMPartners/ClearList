package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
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
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.featureslogic.ItemIconLibrary
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetCountdown
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetRingColor
import com.mwbm.clearlist.core.featureslogic.WidgetRow
import com.mwbm.clearlist.core.featureslogic.WidgetRowState
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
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

internal fun weight(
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
internal fun Symbol(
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

/** What a hidden name is drawn as (docs/widgets/DESIGN.md W25): RemoteViews can't react to the lock state, so it is always this. */
internal const val HIDDEN_NAME: String = "•••"

/** [text], or [HIDDEN_NAME] when the widget hides names (the keyguard's Hide on Lock Screen). */
internal fun hidden(
    text: String,
    hide: Boolean,
): String = if (hide) HIDDEN_NAME else text

/** What a screen reader says for a whole widget: its summary, or no names at all when they are hidden. */
internal fun Context.spoken(
    snapshot: WidgetListSnapshot,
    hide: Boolean,
): String = if (hide) getString(R.string.widget_hidden) else spokenSummary(snapshot)

/** An item's emoji at [points], or its drawing, a little larger as in the app (iOS `WidgetItemPicture`), and the [gap] after it. */
@Composable
internal fun ItemPicture(
    skin: WidgetSkin,
    item: WidgetItemSnapshot,
    hide: Boolean,
    points: Float,
    gap: Dp,
) {
    val drawing = item.drawing
    // Neither: Pictures Next to Items is off.
    if (item.emoji.isEmpty() && drawing == null) return
    if (hide || drawing == null) {
        Text(hidden(item.emoji, hide), style = TextStyle(fontSize = fixed(points)), modifier = GlanceModifier.padding(end = gap))
        return
    }
    val context = LocalContext.current
    val side = (points * 1.3f).dp
    Image(
        ImageProvider(ItemIcons.bitmap(drawing, (side.value * context.resources.displayMetrics.density).roundToInt())),
        contentDescription = null,
        // A view's padding is inside its size.
        modifier = GlanceModifier.width(side + gap).height(side).padding(end = gap),
        colorFilter = ColorFilter.tint(if (item.isChecked) skin.palette.textTicked else skin.palette.text),
    )
}

/** The picker's sample, its items with the pictures the app gives them (iOS `sampleData`). */
internal fun sampleList(library: ItemIconLibrary): WidgetListSnapshot =
    WidgetListSnapshot.SAMPLE.let { list ->
        val pictured =
            list.items.map { item ->
                val aisle = AisleCategory.fromRaw(item.category) ?: AisleCategory.OTHER
                item.copy(drawing = library.drawing(item.name, aisle, ListType.GROCERY))
            }
        list.copy(items = pictured)
    }

/** A row's one phrase for a screen reader: "🥛 Milk, 2 L" (iOS combines the emoji, name and quantity). */
private fun spokenRow(
    context: Context,
    row: WidgetRow,
    hide: Boolean = false,
): String {
    if (hide) return context.getString(R.string.widget_hidden)
    val spoken =
        "${row.item.emoji} ${row.item.name}".trim() + if (row.quantityText.isEmpty()) "" else ", ${row.quantityText}"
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
    val system = WidgetPalette.ring(p, color, context.isNightMode()).resolve(context)
    // A budget ring's track follows it on Native, as iOS's does; the other styles keep their own track.
    val track =
        if (skin.look.style == LookStyle.NATIVE) system.faded(0.18f) else p.ringTrack.resolve(context)
    return system to track
}

@Composable
internal fun SmallWidget(
    skin: WidgetSkin,
    content: WidgetContent.Small,
    hide: Boolean = false,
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
        modifier = GlanceModifier.fillMaxSize().opensList(context, content.link, context.spoken(s, hide)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = GlanceModifier.size(m.ringPoints.dp), contentAlignment = Alignment.Center) {
            Image(provider = ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(m.ringPoints.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val percent = content.budgetPercent
                val caption = TextStyle(color = p.textSecondary, fontSize = fixed(m.captionPoints), fontWeight = FontWeight.Medium)
                when {
                    percent != null -> {
                        Text(percent, style = skin.countStyle(p.text, fixed(m.countPoints - 2f)))
                        Text(
                            context.getString(R.string.widget_budget),
                            style = TextStyle(color = p.textSecondary, fontSize = fixed(10f), fontWeight = FontWeight.Medium),
                        )
                    }
                    // OWNER REVIEW: "Add items in ClearList", inside the ring at 0.
                    content.isEmpty ->
                        Text(
                            context.getString(R.string.widget_no_items),
                            style =
                                TextStyle(
                                    color = p.textSecondary,
                                    fontSize = fixed(9f),
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                ),
                            maxLines = 3,
                            modifier = GlanceModifier.width((m.ringPoints - 2 * m.ringStroke - 8f).dp),
                        )
                    content.isDone -> {
                        Symbol("checkmark", 19f, ColorProvider(skin.solid(context, p.ringProgress)))
                        Text(context.getString(R.string.widget_done), style = caption)
                    }
                    else -> {
                        Text("${content.left}", style = skin.countStyle(p.text, fixed(m.countPoints)))
                        Text(context.getString(R.string.widget_left), style = caption)
                    }
                }
            }
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Marker(skin, context)
            Text(hidden(s.emoji, hide), style = TextStyle(fontSize = fixed(13f)))
            Spacer(GlanceModifier.width(4.dp))
            Text(
                hidden(s.name, hide),
                style = TextStyle(color = p.text, fontSize = fixed(12f), fontWeight = weight(medium = true)),
                maxLines = 1,
            )
        }
    }
}

/** The list's colour as a dot before its name (Native and Compact; "the list colour as a dot"). */
@Composable
internal fun Marker(
    skin: WidgetSkin,
    context: Context,
) {
    val points = skin.metrics.markerPoints ?: return
    val color = skin.palette.marker?.resolve(context) ?: return
    val density = context.resources.displayMetrics.density
    val dot = remember(color, points, density) { shapeBitmap(Shape.CIRCLE, points, null, color, density) }
    // One child, with its gap as padding: Glance draws at most ten children in a row.
    Box(GlanceModifier.padding(end = 5.dp)) {
        Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(points.dp))
    }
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

/** The shape of a style's "+" button (§3.1): a circle, Ledger's square, Compact's rounded square. */
internal enum class PlusShape { CIRCLE, SQUARE, ROUNDED }

internal fun plusShape(style: LookStyle): PlusShape =
    when (style) {
        LookStyle.LEDGER -> PlusShape.SQUARE
        LookStyle.COMPACT -> PlusShape.ROUNDED
        else -> PlusShape.CIRCLE
    }

/** The "+" button of [points]: [fill] (or none), a 1 dp [border] (Ledger) and a bold plus in [glyph] (iOS `WidgetPlus`). */
internal fun plusBitmap(
    shape: PlusShape,
    points: Float,
    fill: Color?,
    border: Color?,
    glyph: Color,
    density: Float,
): Bitmap =
    buttonBitmap(shape, points, fill, border, glyph, density) { canvas, paint, size ->
        // The glyph: a font of half the button's size, bold.
        val centre = size / 2f
        val arm = size * 0.2f
        canvas.drawLine(centre - arm, centre, centre + arm, centre, paint)
        canvas.drawLine(centre, centre - arm, centre, centre + arm, paint)
    }

/** A round or square button of [points] with [draw]'s stroked [glyph] on it, [size] pixels across. */
internal fun buttonBitmap(
    shape: PlusShape,
    points: Float,
    fill: Color?,
    border: Color?,
    glyph: Color,
    density: Float,
    draw: (canvas: Canvas, paint: Paint, size: Int) -> Unit,
): Bitmap {
    val size = (points * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val bounds = RectF(0f, 0f, size.toFloat(), size.toFloat())
    val radius = 6f * density

    fun background(rect: RectF) =
        when (shape) {
            PlusShape.CIRCLE -> canvas.drawOval(rect, paint)
            PlusShape.SQUARE -> canvas.drawRect(rect, paint)
            PlusShape.ROUNDED -> canvas.drawRoundRect(rect, radius, radius, paint)
        }
    if (fill != null) {
        paint.color = fill.toArgb()
        background(bounds)
    }
    if (border != null) {
        paint.color = border.toArgb()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        background(RectF(density / 2, density / 2, size - density / 2, size - density / 2))
    }
    paint.style = Paint.Style.STROKE
    paint.color = glyph.toArgb()
    paint.strokeWidth = size * 0.1f
    paint.strokeCap = Paint.Cap.ROUND
    draw(canvas, paint, size)
    return bitmap
}

/**
 * A ticked checkbox of [points] (§3.1): a filled circle (Ledger's a filled square) with the check knocked out of it in
 * [knockout], the colour behind it, as `checkmark.circle.fill` and Ledger's check in `onCTA` read.
 */
internal fun tickedBitmap(
    shape: Shape,
    points: Float,
    fill: Color,
    knockout: Color,
    density: Float,
): Bitmap {
    val size = (points * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill.toArgb() }
    val bounds = RectF(0f, 0f, size.toFloat(), size.toFloat())
    if (shape == Shape.CIRCLE) canvas.drawOval(bounds, paint) else canvas.drawRect(bounds, paint)
    paint.style = Paint.Style.STROKE
    paint.color = knockout.toArgb()
    paint.strokeWidth = size * 0.12f
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    val check = android.graphics.Path()
    check.moveTo(size * 0.27f, size * 0.53f)
    check.lineTo(size * 0.44f, size * 0.69f)
    check.lineTo(size * 0.74f, size * 0.33f)
    canvas.drawPath(check, paint)
    return bitmap
}

// Medium and large: the header, the countdown, a divider, the rows.

/** The mini ring and "5 left" at the header's right, then "+" where the person can add (iOS `ListWidgetHeader`). */
@Composable
private fun Header(
    skin: WidgetSkin,
    content: WidgetContent,
    hide: Boolean,
    points: Float,
    ringPoints: Float,
    ringStroke: Float,
    countPoints: Float,
    plusPoints: Float,
) {
    val context = LocalContext.current
    val p = skin.palette
    val s = content.snapshot
    val density = context.resources.displayMetrics.density
    val ledger = skin.look.style == LookStyle.LEDGER
    val progress = p.ringProgress.resolve(context)
    val track = p.ringTrack.resolve(context)
    val ring =
        remember(s.progress, progress, track, density, skin.metrics, ringPoints, ringStroke) {
            ringBitmap(s.progress, progress, track, ringPoints, if (ledger) 1f else ringStroke, skin.metrics.roundCaps, density)
        }
    // Tall enough for the "+" button's visual size (iOS lets it overflow its 22 pt header; a RemoteViews child can't).
    val height = maxOf(points * LINE_HEIGHT, plusPoints).dp
    Row(
        modifier = GlanceModifier.fillMaxWidth().height(height).semantics { contentDescription = context.spoken(s, hide) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Marker(skin, context)
        Text(hidden(s.emoji, hide), style = TextStyle(fontSize = fixed(points)), modifier = GlanceModifier.padding(end = 5.dp))
        Text(
            hidden(s.name, hide),
            style = TextStyle(color = p.text, fontSize = fixed(points), fontWeight = FontWeight.Bold),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Box(GlanceModifier.padding(horizontal = 5.dp)) {
            Image(ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(ringPoints.dp))
        }
        Text(content.leftText, style = skin.countStyle(p.textSecondary, fixed(countPoints), FontWeight.Normal), maxLines = 1)
        if (content.offersAdd) PlusButton(skin, content.addLink, plusPoints, height)
    }
}

/** The "+" button: its style's shape and colours, a link to Quick Add (W20, W21), 44 wide to touch and as tall as the header. */
@Composable
private fun PlusButton(
    skin: WidgetSkin,
    link: String,
    points: Float,
    height: Dp,
) {
    val context = LocalContext.current
    val p = skin.palette
    val density = context.resources.displayMetrics.density
    val fill = p.plusFill?.resolve(context)
    val border = p.plusBorder?.resolve(context)
    val glyph = p.plusGlyph.resolve(context)
    val shape = plusShape(skin.look.style)
    val button = remember(shape, fill, border, glyph, points, density) { plusBitmap(shape, points, fill, border, glyph, density) }
    Box(
        modifier =
            GlanceModifier
                .width(PLUS_TOUCH_WIDTH)
                .height(height)
                .semantics {
                    testTag = PLUS_TAG
                    contentDescription = context.getString(R.string.widget_add_item)
                }.clickable(openList(context, link)),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Image(ImageProvider(button), contentDescription = null, modifier = GlanceModifier.size(points.dp))
    }
}

/** The "+" button's tap width (44 pt on iOS). */
private val PLUS_TOUCH_WIDTH: Dp = 44.dp

/** The "+" button. */
internal const val PLUS_TAG: String = "widget-plus"

/** A name chip: the style's shape, a short name in `chipText` (iOS `WidgetChip`). */
@Composable
internal fun Chip(
    skin: WidgetSkin,
    text: String,
    /** The gap before it, as padding on a box of its own, so it takes no background and the row's children stay few. */
    gap: Dp = 0.dp,
) {
    val p = skin.palette
    val compact = skin.look.style == LookStyle.COMPACT
    val label = TextStyle(color = p.chipText, fontSize = fixed(if (compact) 10f else 11f))
    val border = p.chipBorder
    val fill = p.chipFill
    val round = skin.look.style != LookStyle.LEDGER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val radius = if (compact) 8.dp else 9.dp

    fun GlanceModifier.shaped(): GlanceModifier = if (round) cornerRadius(radius) else this
    val inner = GlanceModifier.padding(horizontal = 6.dp, vertical = 2.dp)
    Box(GlanceModifier.padding(start = gap)) {
        when {
            // Ledger: a square outline and no fill.
            border != null ->
                Box(GlanceModifier.background(border).padding(1.dp)) {
                    Box(GlanceModifier.background(p.container).then(inner)) { Text(text, style = label, maxLines = 1) }
                }
            fill != null -> Box(GlanceModifier.shaped().background(fill).then(inner)) { Text(text, style = label, maxLines = 1) }
            else -> Box(inner) { Text(text, style = label, maxLines = 1) }
        }
    }
}

/** The header's rule: iOS `Divider()` (a hairline) or Ledger's 1 pt rule; Tint and Soft draw none. */
@Composable
internal fun HeaderRule(skin: WidgetSkin) {
    val color = skin.palette.headerRule ?: return
    val width = skin.metrics.headerRule
    if (width <= 0.dp) return
    Box(GlanceModifier.fillMaxWidth().height(width).background(color)) {}
}

/** A hairline between rows, where the style draws them (Ledger, Compact). */
@Composable
internal fun RowSeparator(skin: WidgetSkin) {
    val color = skin.palette.rowSeparator ?: return
    if (!skin.metrics.rowSeparators) return
    Box(GlanceModifier.fillMaxWidth().height(0.5.dp).background(color)) {}
}

/** The rows' ground: Soft's `surface` panel, nesting in the widget's corner; the other styles draw none. */
@Composable
internal fun RowsPanel(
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

/** The line a list with no items shows where the rows would be (OWNER REVIEW: "Add items in ClearList"). */
@Composable
private fun NoItemsLine(skin: WidgetSkin) {
    val context = LocalContext.current
    Box(modifier = GlanceModifier.fillMaxWidth().height(NO_ITEMS_HEIGHT), contentAlignment = Alignment.Center) {
        Text(
            context.getString(R.string.widget_no_items),
            style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(13f), textAlign = TextAlign.Center),
        )
    }
}

private val NO_ITEMS_HEIGHT: Dp = 60.dp

/** The line of an empty list's rows. */
internal const val NO_ITEMS_TAG: String = "widget-no-items"

/** Glance draws at most ten children in a column, and a row with its rule is two: the rows go in columns of [CHUNK] each. */
private const val CHUNK = 4

/** [rows] one under another, each drawn by [row] with its index. */
@Composable
internal fun <T> RowsColumn(
    rows: List<T>,
    row: @Composable (index: Int, row: T) -> Unit,
) {
    Column(GlanceModifier.fillMaxWidth()) {
        rows.withIndex().chunked(CHUNK).forEach { chunk ->
            Column(GlanceModifier.fillMaxWidth()) {
                chunk.forEach { (index, item) -> row(index, item) }
            }
        }
    }
}

/** A row's name: struck through and in the ticked colour once it is ticked (iOS `tickedText`). */
@Composable
private fun RowName(
    skin: WidgetSkin,
    row: WidgetRow,
    hide: Boolean,
    points: Float,
    modifier: GlanceModifier,
) {
    val ticked = row.item.isChecked
    Text(
        hidden(row.item.name, hide),
        style =
            TextStyle(
                color = if (ticked) skin.palette.textTicked else skin.palette.text,
                fontSize = fixed(points),
                textDecoration = if (ticked) TextDecoration.LineThrough else TextDecoration.None,
            ),
        maxLines = 1,
        modifier = modifier,
    )
}

@Composable
internal fun MediumWidget(
    skin: WidgetSkin,
    content: WidgetContent.Medium,
    now: Instant,
    hide: Boolean = false,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val p = skin.palette
    val m = skin.metrics
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(skin, content, hide, m.mediumName, ringPoints = 18f, ringStroke = 2.5f, countPoints = 12f, plusPoints = 26f)
        Spacer(GlanceModifier.height(5.dp))
        content.countdown?.let {
            Countdown(skin, it, now)
            Spacer(GlanceModifier.height(5.dp))
        }
        HeaderRule(skin)
        Spacer(GlanceModifier.height(5.dp))
        if (s.items.isEmpty()) {
            Box(GlanceModifier.semantics { testTag = NO_ITEMS_TAG }) { NoItemsLine(skin) }
        } else {
            // In a column of their own: Glance draws at most ten children in one.
            RowsPanel(skin) {
                RowsColumn(content.rows) { index, row ->
                    if (index > 0) RowSeparator(skin)
                    Row(
                        modifier =
                            GlanceModifier.fillMaxWidth().height(m.mediumRowHeight).semantics {
                                testTag = rowTag(row.item.id)
                                contentDescription = spokenRow(context, row, hide)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Medium rows aren't tappable: only the clock and the bullet say anything.
                        when (row.state) {
                            WidgetRowState.PENDING -> {
                                Symbol("clock", 11f, ColorProvider(skin.solid(context, p.pending)))
                                Spacer(GlanceModifier.width(6.dp))
                            }
                            WidgetRowState.REFUSED -> {
                                Bullet(skin, 11f)
                                Spacer(GlanceModifier.width(6.dp))
                            }
                            else -> Unit
                        }
                        ItemPicture(skin, row.item, hide, m.mediumEmoji, gap = 6.dp)
                        RowName(skin, row, hide, m.mediumText, GlanceModifier.defaultWeight())
                        ListWidgetModel.assigneeChip(row.item)?.let {
                            Spacer(GlanceModifier.width(6.dp))
                            Chip(skin, hidden(it, hide))
                        }
                        if (row.quantityText.isNotEmpty()) {
                            Spacer(GlanceModifier.width(6.dp))
                            Text(
                                row.quantityText,
                                style =
                                    TextStyle(
                                        color = p.textSecondary,
                                        fontSize =
                                            fixed(
                                                if (skin.look.style ==
                                                    LookStyle.COMPACT
                                                ) {
                                                    10f
                                                } else {
                                                    11f
                                                },
                                            ),
                                    ),
                            )
                        }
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
    hide: Boolean = false,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val m = skin.metrics
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(skin, content, hide, m.largeName, ringPoints = 22f, ringStroke = 3f, countPoints = 13f, plusPoints = 28f)
        Spacer(GlanceModifier.height(6.dp))
        content.countdown?.let {
            Countdown(skin, it, now)
            Spacer(GlanceModifier.height(6.dp))
        }
        HeaderRule(skin)
        Spacer(GlanceModifier.height(6.dp))
        if (s.items.isEmpty()) {
            Box(GlanceModifier.semantics { testTag = NO_ITEMS_TAG }) { NoItemsLine(skin) }
        } else {
            // In a column of their own: Glance draws at most ten children in one.
            RowsPanel(skin) {
                RowsColumn(content.rows) { index, row ->
                    if (index > 0) RowSeparator(skin)
                    LargeRow(skin, row, hide)
                }
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        ProgressBar(skin, content.progress, width - CONTENT_MARGIN * 2)
    }
}

/** The 4 pt bullet of a row the person can't change (S18), in a slot of [slot] points. */
@Composable
internal fun Bullet(
    skin: WidgetSkin,
    slot: Float,
) {
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val color = skin.palette.textTicked.resolve(context)
    val dot = remember(color, density) { shapeBitmap(Shape.CIRCLE, BULLET_POINTS, null, color, density) }
    Box(GlanceModifier.size(slot.dp).semantics { testTag = BULLET_TAG }, contentAlignment = Alignment.Center) {
        Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(BULLET_POINTS.dp))
    }
}

private const val BULLET_POINTS: Float = 4f

/** A refused row's bullet. */
internal const val BULLET_TAG: String = "widget-bullet"

/**
 * A row's leading glyph (iOS `WidgetCheckbox`) of [points]: a circle to tick, a tick, a clock while it waits for approval, or a
 * bullet where the person can't change it (S18). The List, Today and Chores widgets draw it the same way.
 */
@Composable
internal fun RowGlyph(
    skin: WidgetSkin,
    state: WidgetRowState,
    points: Float,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    val density = context.resources.displayMetrics.density
    when (state) {
        WidgetRowState.PENDING -> Symbol("clock", points, ColorProvider(skin.solid(context, p.pending)))
        WidgetRowState.REFUSED -> Bullet(skin, points)
        WidgetRowState.UNTICKED -> {
            val outline = p.checkboxOutline.resolve(context)
            val box = remember(outline, m, density, points) { shapeBitmap(m.checkboxShape, points, m.checkboxStroke, outline, density) }
            Image(ImageProvider(box), contentDescription = null, modifier = GlanceModifier.size(points.dp))
        }
        WidgetRowState.TICKED -> {
            val fill = p.checkboxTicked.resolve(context)
            val knockout = p.container.resolve(context)
            val ticked = remember(fill, knockout, m, density, points) { tickedBitmap(m.checkboxShape, points, fill, knockout, density) }
            Image(ImageProvider(ticked), contentDescription = null, modifier = GlanceModifier.size(points.dp))
        }
    }
}

/**
 * One item (iOS `Button(intent: ToggleItemIntent(…))` where a tap does something): its glyph (a circle to tick, a tick, a clock
 * while it waits for approval, or a bullet where the person can't change it), the emoji, the name, the chips and the amount.
 */
@Composable
private fun LargeRow(
    skin: WidgetSkin,
    row: WidgetRow,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    val base =
        GlanceModifier.fillMaxWidth().height(m.largeRowHeight).semantics {
            testTag = rowTag(row.item.id)
            contentDescription = spokenRow(context, row, hide)
        }
    // A button only where the snapshot says a tap does something (W10, W16); a waiting or refused row has no tap target.
    val modifier =
        if (row.tapIsOffered && row.state != WidgetRowState.PENDING) {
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
        // The glyph and the gaps are one child each (padding, not spacers): Glance draws at most ten children in a row.
        Box(GlanceModifier.padding(end = 8.dp)) { RowGlyph(skin, row.state, m.checkboxPoints) }
        ItemPicture(skin, row.item, hide, m.largeEmoji, gap = 8.dp)
        RowName(skin, row, hide, m.largeText, GlanceModifier.defaultWeight())
        // The assignee, then who added it; Compact shows only the assignee.
        val chips = if (skin.look.style == LookStyle.COMPACT) listOfNotNull(ListWidgetModel.assigneeChip(row.item)) else row.chips
        for (chip in chips) Chip(skin, hidden(chip, hide), gap = 6.dp)
        if (row.quantityText.isNotEmpty()) {
            Text(
                row.quantityText,
                style = TextStyle(color = p.textSecondary, fontSize = fixed(if (skin.look.style == LookStyle.COMPACT) 11f else 12f)),
                modifier = GlanceModifier.padding(start = 6.dp),
            )
        }
    }
}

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
