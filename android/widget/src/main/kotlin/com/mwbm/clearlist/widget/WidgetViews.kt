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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetCountdown
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetRow
import com.mwbm.clearlist.core.platform.AppEntry
import com.mwbm.clearlist.widget.WidgetColors.faded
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

/**
 * A medium widget's row and a large one's, as tall as iOS's (a 15 pt emoji with 2 pt above and below; a 15 pt circle
 * with 4): Android's emoji font is taller than its text, so the rows are given iOS's height rather than the font's.
 */
internal val MEDIUM_ROW: Dp = 22.dp
internal val LARGE_ROW: Dp = 25.dp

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

/** The background every size sits on (iOS `.containerBackground(.fill.tertiary, for: .widget)`), the system's corners. */
@Composable
internal fun WidgetFrame(
    modifier: GlanceModifier = GlanceModifier,
    content: @Composable () -> Unit,
) {
    val background = modifier.fillMaxSize().background(WidgetColors.background)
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

/** The ring's size and stroke (iOS `.frame(width: 82, height: 82)`, `lineWidth: 7`, round caps). */
private const val RING_POINTS = 82f
private const val RING_STROKE = 7f

@Composable
internal fun SmallWidget(content: WidgetContent.Small) {
    val context = LocalContext.current
    val s = content.snapshot
    val darkMode = context.isNight()
    val ringColor = WidgetColors.ring(content.ringColor, s.accentColorHex, darkMode)
    val density = context.resources.displayMetrics.density
    val ring = remember(content.ring, ringColor, density) { ringBitmap(content.ring, ringColor, density) }
    Column(
        // The ring, count, emoji and name are one sentence, not four fragments.
        modifier = GlanceModifier.fillMaxSize().opensList(context, content.link, context.spokenSummary(s)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = GlanceModifier.size(RING_POINTS.dp), contentAlignment = Alignment.Center) {
            Image(provider = ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(RING_POINTS.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val percent = content.budgetPercent
                if (percent != null) {
                    Text(percent, style = TextStyle(color = WidgetColors.label, fontSize = fixed(22f), fontWeight = FontWeight.Bold))
                    Text(
                        context.getString(R.string.widget_budget),
                        style = TextStyle(color = WidgetColors.secondary, fontSize = fixed(10f), fontWeight = FontWeight.Medium),
                    )
                } else {
                    Text(
                        content.checkedText,
                        style = TextStyle(color = WidgetColors.label, fontSize = fixed(24f), fontWeight = FontWeight.Bold),
                    )
                    Text(
                        content.totalText,
                        style = TextStyle(color = WidgetColors.secondary, fontSize = fixed(11f), fontWeight = FontWeight.Medium),
                    )
                }
            }
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.emoji, style = TextStyle(fontSize = fixed(13f)))
            Spacer(GlanceModifier.width(4.dp))
            Text(
                s.name,
                style = TextStyle(color = WidgetColors.label, fontSize = fixed(12f), fontWeight = weight(medium = true)),
                maxLines = 1,
            )
        }
    }
}

/** The ring: its track at 18% and the arc from the top, clockwise, with round ends. */
internal fun ringBitmap(
    value: Double,
    color: Color,
    density: Float,
): Bitmap {
    val size = (RING_POINTS * density).roundToInt()
    val stroke = RING_STROKE * density
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val bounds = RectF(stroke / 2, stroke / 2, size - stroke / 2, size - stroke / 2)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }
    paint.color = color.faded(0.18f).toArgb()
    canvas.drawOval(bounds, paint)
    if (value > 0) {
        paint.color = color.toArgb()
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(bounds, -90f, (360 * value.coerceIn(0.0, 1.0)).toFloat(), false, paint)
    }
    return bitmap
}

// Medium and large: the header, the countdown, a divider, the rows.

@Composable
private fun Header(
    emoji: String,
    name: String,
    count: String,
    points: Float,
    countPoints: Float,
    summary: String,
) {
    Row(
        modifier = GlanceModifier.fillMaxWidth().height((points * LINE_HEIGHT).dp).semantics { contentDescription = summary },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(emoji, style = TextStyle(fontSize = fixed(points)))
        Spacer(GlanceModifier.width(5.dp))
        Text(
            name,
            style = TextStyle(color = WidgetColors.label, fontSize = fixed(points), fontWeight = FontWeight.Bold),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(5.dp))
        Text(count, style = TextStyle(color = WidgetColors.secondary, fontSize = fixed(countPoints)))
    }
}

/** iOS `Divider()`: one pixel across. */
@Composable
private fun Divider() {
    val pixel = (1f / LocalContext.current.resources.displayMetrics.density).dp
    Box(GlanceModifier.fillMaxWidth().height(pixel).background(WidgetColors.separator)) {}
}

@Composable
internal fun MediumWidget(
    content: WidgetContent.Medium,
    now: Instant,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val accent = WidgetColors.accent(s.accentColorHex)
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(s.emoji, s.name, content.countText, points = 15f, countPoints = 12f, summary = context.spokenSummary(s))
        Spacer(GlanceModifier.height(6.dp))
        content.countdown?.let {
            Countdown(it, accent, now)
            Spacer(GlanceModifier.height(5.dp))
        }
        Divider()
        Spacer(GlanceModifier.height(5.dp))
        // In a column of their own: Glance draws at most ten children in one.
        Column(GlanceModifier.fillMaxWidth()) {
            for (row in content.rows) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth().height(MEDIUM_ROW).semantics { contentDescription = spokenRow(context, row) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(row.item.emoji, style = TextStyle(fontSize = fixed(15f)))
                    Spacer(GlanceModifier.width(6.dp))
                    Text(
                        row.item.name,
                        style = TextStyle(color = WidgetColors.label, fontSize = fixed(13f)),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    if (row.quantityText.isNotEmpty()) {
                        Spacer(GlanceModifier.width(6.dp))
                        Text(row.quantityText, style = TextStyle(color = WidgetColors.secondary, fontSize = fixed(11f)))
                    }
                    // A pending tick shows unticked, with a clock where the row has room (docs/groups/DESIGN.md D40).
                    if (row.item.isPending) {
                        Spacer(GlanceModifier.width(6.dp))
                        Symbol("clock", 11f, WidgetColors.secondaryImage)
                    }
                }
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        // The accent line, at 65%.
        Box(
            GlanceModifier
                .semantics { testTag = ACCENT_LINE_TAG }
                .fillMaxWidth()
                .height(3.dp)
                .cornerRadius(1.5.dp)
                .background(WidgetColors.over(accent, 0.65f)),
        ) {}
    }
}

@Composable
internal fun LargeWidget(
    content: WidgetContent.Large,
    now: Instant,
    width: Dp,
) {
    val context = LocalContext.current
    val s = content.snapshot
    val accent = WidgetColors.accent(s.accentColorHex)
    Column(modifier = GlanceModifier.fillMaxSize().opensList(context, content.link)) {
        Header(s.emoji, s.name, content.countText, points = 17f, countPoints = 13f, summary = context.spokenSummary(s))
        Spacer(GlanceModifier.height(8.dp))
        content.countdown?.let {
            Countdown(it, accent, now)
            Spacer(GlanceModifier.height(6.dp))
        }
        Divider()
        Spacer(GlanceModifier.height(6.dp))
        // In a column of their own: Glance draws at most ten children in one.
        Column(GlanceModifier.fillMaxWidth()) {
            for (row in content.rows) LargeRow(row, accent, content.interactive)
        }
        Spacer(GlanceModifier.defaultWeight())
        ProgressBar(content.progress, accent, width - CONTENT_MARGIN * 2)
    }
}

/**
 * One item to tick (iOS `Button(intent: ToggleItemIntent(…))`): the circle in the list's colour at 60%, the emoji, the
 * name and the amount. On a view-only copy it can't be pressed and is drawn as SwiftUI draws a disabled button.
 */
@Composable
private fun LargeRow(
    row: WidgetRow,
    accent: Color,
    interactive: Boolean,
) {
    val context = LocalContext.current
    // A disabled button's label (measured from iOS's view-only reference).
    val dim = if (interactive) 1f else DISABLED_ALPHA
    val label = if (interactive) WidgetColors.label else WidgetColors.disabledLabel
    val secondary = if (interactive) WidgetColors.secondary else WidgetColors.disabledSecondary
    val base =
        GlanceModifier.fillMaxWidth().height(LARGE_ROW).semantics {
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
        Symbol(if (row.item.isPending) "clock" else "circle", 15f, WidgetColors.over(accent, 0.6f * dim))
        Spacer(GlanceModifier.width(8.dp))
        val emoji = TextStyle(fontSize = fixed(14f))
        Text(row.item.emoji, style = if (interactive) emoji else emoji.copy(color = WidgetColors.fixed(Color.Black.faded(dim))))
        Spacer(GlanceModifier.width(8.dp))
        Text(
            row.item.name,
            style = TextStyle(color = label, fontSize = fixed(14f)),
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

/** The large widget's progress: a 5 pt capsule, `.quaternary`, filled in the list's colour. */
@Composable
private fun ProgressBar(
    progress: Double,
    accent: Color,
    width: Dp,
) {
    val filled = (width.value * progress.coerceIn(0.0, 1.0)).toFloat().dp
    Box(
        GlanceModifier
            .semantics { testTag = PROGRESS_TAG }
            .fillMaxWidth()
            .height(5.dp)
            .cornerRadius(2.5.dp)
            .background(WidgetColors.track),
    ) {
        if (filled > 0.dp) {
            Box(
                GlanceModifier
                    .width(filled)
                    .height(5.dp)
                    .cornerRadius(2.5.dp)
                    .background(WidgetColors.fixed(accent)),
            ) {}
        }
    }
}

/**
 * The countdown row (PR #3's `WidgetEventCountdown`): 12 pt semibold in the list's colour, `timer` with the time to go,
 * or `party.popper.fill` and "It's time!". In the final day the time ticks by itself: WidgetKit's timer text there is a
 * RemoteViews [android.widget.Chronometer] counting down here, as PLAN §6.3 decided.
 */
@Composable
private fun Countdown(
    countdown: WidgetCountdown,
    accent: Color,
    now: Instant,
) {
    val context = LocalContext.current
    val style = TextStyle(color = WidgetColors.fixed(accent), fontSize = fixed(12f), fontWeight = FontWeight.Medium)
    Row(modifier = GlanceModifier.height(COUNTDOWN_ROW), verticalAlignment = Alignment.CenterVertically) {
        when (countdown) {
            is WidgetCountdown.Relative -> {
                Symbol("timer", 12f, WidgetColors.fixed(accent))
                Spacer(GlanceModifier.width(4.dp))
                Text(countdown.text, style = style, maxLines = 1)
            }
            is WidgetCountdown.Timer -> {
                Symbol("timer", 12f, WidgetColors.fixed(accent))
                Spacer(GlanceModifier.width(4.dp))
                AndroidRemoteViews(
                    timerViews(context, countdown.until, now, accent),
                    GlanceModifier.semantics {
                        testTag =
                            COUNTDOWN_TIMER_TAG
                    },
                )
            }
            WidgetCountdown.ItsTime -> {
                Symbol("party.popper.fill", 12f, WidgetColors.fixed(accent))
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
internal fun EmptyWidget() {
    val context = LocalContext.current
    val open = actionStartActivity(AppEntry.launchIntent(context) ?: Intent())
    Column(
        modifier = GlanceModifier.fillMaxSize().clickable(open),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("checklist", 30f, WidgetColors.secondaryImage)
        Spacer(GlanceModifier.height(8.dp))
        Text(
            context.getString(R.string.widget_empty),
            style = TextStyle(color = WidgetColors.secondary, fontSize = fixed(12f), textAlign = TextAlign.Center),
        )
    }
}
