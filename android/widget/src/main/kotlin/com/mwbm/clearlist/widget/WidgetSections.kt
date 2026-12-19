package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.LocalAppWidgetOptions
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
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetListedItem
import com.mwbm.clearlist.core.featureslogic.WidgetRowState
import com.mwbm.clearlist.core.platform.AppEntry
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.Shape
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import com.mwbm.clearlist.widget.theme.flatten
import com.mwbm.clearlist.widget.theme.resolve
import kotlin.math.roundToInt

/*
 * What the Today, Group, Chores and Smart Inbox widgets share (iOS `WidgetSections.swift` and `WidgetComponents.swift`): the small
 * section label, the empty line, the one-line notice, a list's row with its count, the Approve glyph and the pill buttons. Each is
 * drawn from the look's palette, so all six looks (the five styles and Material You) follow, as the List widget's do.
 */

/** [normal] points, or [compact] in Compact (iOS `look.pt(_:compact:)`). */
internal fun WidgetSkin.pt(
    normal: Float,
    compact: Float,
): Float = if (look.style == LookStyle.COMPACT) compact else normal

/** The look a widget's saved choices and the app's style give (the style resolver, W2, W4). */
internal fun lookOf(
    state: Preferences,
    appStyleRaw: String,
): WidgetLook = WidgetStyleResolver.look(WidgetStyleChoice.fromRaw(state[WidgetStateKeys.STYLE]), appStyleRaw)

/** Whether Hide on Lock Screen applies: it is on for this widget and the host is a lock screen (W25). */
@Composable
internal fun hideLocked(state: Preferences): Boolean =
    state[WidgetStateKeys.HIDE_LOCKED] == true && ClearlistWidget.isKeyguardHost(LocalAppWidgetOptions.current)

/** The app's own entry, which a widget with nothing to open (iOS `.widgetURL(clearlist://)`) starts. */
@Composable
internal fun openApp(): Action {
    val context = LocalContext.current
    return actionStartActivity(AppEntry.launchIntent(context) ?: Intent())
}

/** "Next", "Due", "Yours", "Shopping", "To Approve": the small label over a block of rows. Ledger sets it in capitals. */
@Composable
internal fun SectionLabel(
    skin: WidgetSkin,
    text: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    val ledger = skin.look.style == LookStyle.LEDGER
    Text(
        if (ledger) text.uppercase() else text,
        style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(skin.pt(11f, 10f)), fontWeight = FontWeight.Medium),
        maxLines = 1,
        modifier = modifier.semantics { testTag = SECTION_TAG },
    )
}

/** A section label. */
internal const val SECTION_TAG: String = "widget-section"

/** A centred line for a widget with nothing to show (iOS `WidgetEmptyLine`), with an optional glyph above it. */
@Composable
internal fun EmptyLine(
    skin: WidgetSkin,
    text: String,
    symbol: String? = null,
    modifier: GlanceModifier = GlanceModifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxSize().semantics { testTag = EMPTY_TAG },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) {
            Symbol(symbol, 24f, ColorProvider(skin.solid(context, skin.palette.textSecondary)))
            Spacer(GlanceModifier.height(6.dp))
        }
        Text(text, style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(12f), textAlign = TextAlign.Center))
    }
}

/** An empty widget's line. */
internal const val EMPTY_TAG: String = "widget-empty-line"

/** The failure line above the Chores rows, in one line (W18): the style's warning colour, white with a triangle on Tint. */
@Composable
internal fun NoticeLine(
    skin: WidgetSkin,
    text: String,
) {
    val context = LocalContext.current
    val tint = skin.look.style == LookStyle.TINT
    Row(
        modifier = GlanceModifier.fillMaxWidth().semantics { testTag = NOTICE_TAG },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tint) {
            Box(GlanceModifier.padding(end = 4.dp)) {
                Symbol("exclamationmark.triangle.fill", 10f, ColorProvider(skin.solid(context, skin.palette.notice)))
            }
        }
        Text(
            text,
            style = TextStyle(color = skin.palette.notice, fontSize = fixed(skin.pt(11f, 10f)), fontWeight = FontWeight.Medium),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
    }
}

/** The Chores failure line. */
internal const val NOTICE_TAG: String = "widget-notice"

/** A list's row in Today's Shopping and the Group widget: its marker, emoji, name, an optional mini ring and "5 left" (iOS `WidgetListLinkRow`). */
@Composable
internal fun ListLinkRow(
    skin: WidgetSkin,
    emoji: String,
    name: String,
    accentColorHex: String,
    left: Int,
    link: String,
    height: Dp,
    hide: Boolean,
    /** A mini ring (Group) of this progress, before the count. */
    progress: Double? = null,
    tag: String? = null,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    val density = context.resources.displayMetrics.density
    val text = ListWidgetModel.leftText(left)
    // The marker is the row's own list's colour, on the styles that draw one (Native, Material You and Compact).
    val markerPoints = m.markerPoints.takeIf { p.marker != null }
    val own = ListColors.of(accentColorHex, skin.look.style.style, context.isNightMode()).base
    val dot =
        markerPoints?.let { points ->
            points to
                remember(points, own, density) { shapeBitmap(Shape.CIRCLE, points, null, own, density) }
        }
    val ledger = skin.look.style == LookStyle.LEDGER
    val ring =
        progress?.let {
            val track = p.ringTrack.resolve(context)
            val fill = p.ringProgress.resolve(context)
            remember(it, track, fill, density, ledger) { ringBitmap(it, fill, track, 14f, if (ledger) 1f else 2f, m.roundCaps, density) }
        }
    Row(
        modifier =
            GlanceModifier
                .fillMaxWidth()
                .height(height)
                .semantics {
                    testTag = tag ?: listRowTag(link)
                    contentDescription = if (hide) context.getString(R.string.widget_hidden) else "$emoji $name, $text"
                }.clickable(openList(context, link)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(GlanceModifier.padding(end = 5.dp)) {
                Image(ImageProvider(dot.second), contentDescription = null, modifier = GlanceModifier.size(dot.first.dp))
            }
        }
        Text(hidden(emoji, hide), style = TextStyle(fontSize = fixed(skin.pt(14f, 12f))), modifier = GlanceModifier.padding(end = 6.dp))
        Text(
            hidden(name, hide),
            style = TextStyle(color = p.text, fontSize = fixed(skin.pt(13f, 12f))),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        if (ring != null) {
            Box(GlanceModifier.padding(horizontal = 5.dp)) {
                Image(ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(14.dp))
            }
        }
        Text(text, style = skin.countStyle(p.textSecondary, fixed(skin.pt(12f, 11f)), FontWeight.Normal), maxLines = 1)
    }
}

/** A list row of Today's Shopping or the Group widget, by the list's link. */
internal fun listRowTag(link: String): String = "widget-list-row-${link.substringAfter("id=", link)}"

/** The Approve glyph: a check in the style's shape (iOS `WidgetApproveGlyph`), the shapes of the "+" button's. */
internal fun approveBitmap(
    shape: PlusShape,
    points: Float,
    fill: Color?,
    border: Color?,
    glyph: Color,
    density: Float,
): Bitmap {
    val size = (points * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val bounds = RectF(0f, 0f, size.toFloat(), size.toFloat())
    val radius = 6f * density

    fun draw(rect: RectF) =
        when (shape) {
            PlusShape.CIRCLE -> canvas.drawOval(rect, paint)
            PlusShape.SQUARE -> canvas.drawRect(rect, paint)
            PlusShape.ROUNDED -> canvas.drawRoundRect(rect, radius, radius, paint)
        }
    if (fill != null) {
        paint.color = fill.toArgb()
        draw(bounds)
    }
    if (border != null) {
        paint.color = border.toArgb()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        draw(RectF(density / 2, density / 2, size - density / 2, size - density / 2))
    }
    paint.style = Paint.Style.STROKE
    paint.color = glyph.toArgb()
    paint.strokeWidth = size * 0.1f
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    val check = Path()
    check.moveTo(size * 0.28f, size * 0.52f)
    check.lineTo(size * 0.43f, size * 0.67f)
    check.lineTo(size * 0.73f, size * 0.34f)
    canvas.drawPath(check, paint)
    return bitmap
}

/**
 * The Approve glyph of [points], [touch] wide and [height] tall to tap (iOS 44 × 36 around a 26 pt glyph). Native and Material You
 * fill it with the list's colour or `primary` as the "+" is, Tint white, Soft pastel, Compact the accent; Ledger draws a rule
 * square around the text's check. [action] is what a tap does.
 */
@Composable
internal fun ApproveButton(
    skin: WidgetSkin,
    points: Float,
    height: Dp,
    description: String,
    action: Action,
    tag: String,
    touch: Dp = 44.dp,
) {
    val context = LocalContext.current
    val p = skin.palette
    val density = context.resources.displayMetrics.density
    val fill = (p.approveFill ?: p.plusFill)?.resolve(context)
    val glyph = (if (p.approveFill != null || p.plusFill == null) p.approveGlyph else p.plusGlyph).resolve(context)
    val border = if (fill == null) p.plusBorder?.resolve(context) else null
    val shape = plusShape(skin.look.style)
    val bitmap = remember(shape, fill, border, glyph, points, density) { approveBitmap(shape, points, fill, border, glyph, density) }
    Box(
        modifier =
            GlanceModifier
                .width(touch)
                .height(height)
                .semantics {
                    testTag = tag
                    contentDescription = description
                }.clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(bitmap), contentDescription = null, modifier = GlanceModifier.size(points.dp))
    }
}

/** A small pill button's label (iOS "Review" and "Approve All"): the style's fill and text. [action] is what a tap does. */
@Composable
internal fun PillButton(
    skin: WidgetSkin,
    text: String,
    action: Action,
    tag: String,
    points: Float = 12f,
    modifier: GlanceModifier = GlanceModifier,
) {
    val p = skin.palette
    val compact = skin.look.style == LookStyle.COMPACT
    val fill = p.approveFill ?: p.chipFill
    val color = if (p.approveFill != null) p.approveGlyph else p.text
    val outline = if (fill == null) p.chipBorder else null
    val rounded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && skin.look.style != LookStyle.LEDGER
    val radius = if (compact) 6.dp else 100.dp

    fun GlanceModifier.shaped(): GlanceModifier = if (rounded) cornerRadius(radius) else this
    val label = TextStyle(color = color, fontSize = fixed(points), fontWeight = FontWeight.Medium)
    val inner = GlanceModifier.padding(horizontal = 12.dp, vertical = 5.dp)
    val semantic = modifier.semantics { testTag = tag }
    Box(semantic.clickable(action)) {
        when {
            outline != null ->
                Box(GlanceModifier.background(outline).padding(1.dp)) {
                    Box(GlanceModifier.background(p.container).then(inner)) { Text(text, style = label, maxLines = 1) }
                }
            fill != null -> Box(GlanceModifier.shaped().background(fill).then(inner)) { Text(text, style = label, maxLines = 1) }
            else -> Box(inner) { Text(text, style = label, maxLines = 1) }
        }
    }
}

/**
 * A Due, Yours or chore item (iOS `TodayItemRow`, `ChoreRow`): the glyph, which ticks the item where [tick] is set and a tap does
 * something, then the emoji, name and the assignee's chip (or, with [listEmoji], the list's emoji); the text opens the item's list.
 */
@Composable
internal fun ListedItemRow(
    skin: WidgetSkin,
    row: WidgetListedItem,
    hide: Boolean,
    tick: Boolean,
    height: Dp,
    tag: String,
    listEmoji: Boolean = true,
) {
    val context = LocalContext.current
    val p = skin.palette
    val item = row.item
    val state = row.rowState()
    val action = if (tick) row.tickAction() else null
    val spoken =
        if (item.isPending) {
            "${item.emoji} ${item.name}, ${context.getString(
                R.string.widget_pending,
            )}"
        } else {
            "${item.emoji} ${item.name}"
        }
    Row(
        modifier =
            GlanceModifier.fillMaxWidth().height(height).semantics {
                testTag = tag
                contentDescription = if (hide) context.getString(R.string.widget_hidden) else spoken
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val glyph = GlanceModifier.padding(end = 8.dp).semantics { testTag = tickTag(tag) }
        Box(if (action != null) glyph.clickable(action) else glyph) { RowGlyph(skin, state, skin.pt(15f, 13f)) }
        Row(
            modifier = GlanceModifier.defaultWeight().clickable(openList(context, row.listLink())),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                hidden(item.emoji, hide),
                style = TextStyle(fontSize = fixed(skin.pt(14f, 12f))),
                modifier = GlanceModifier.padding(end = 6.dp),
            )
            Text(
                hidden(item.name, hide),
                style =
                    TextStyle(
                        color =
                            if (state ==
                                WidgetRowState.TICKED
                            ) {
                                p.textTicked
                            } else {
                                p.text
                            },
                        fontSize = fixed(skin.pt(13f, 12f)),
                    ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            val chip = ListWidgetModel.assigneeChip(item)
            if (chip != null) {
                Chip(skin, hidden(chip, hide), gap = 6.dp)
            } else if (listEmoji) {
                Text(
                    hidden(row.list.emoji, hide),
                    style = TextStyle(fontSize = fixed(11f)),
                    modifier = GlanceModifier.padding(start = 6.dp),
                )
            }
        }
    }
}

/** A row's glyph, the part a tick taps, by the row's own tag. */
internal fun tickTag(rowTag: String): String = "$rowTag-tick"

/** What a [WidgetListedItem]'s glyph shows (iOS: pending, offered, else refused), for a row that isn't ticked. */
internal fun WidgetListedItem.rowState(): WidgetRowState =
    when {
        item.isPending -> WidgetRowState.PENDING
        item.isChecked -> WidgetRowState.TICKED
        list.allowsChanges && ListWidgetModel.tapIsOffered(item) -> WidgetRowState.UNTICKED
        else -> WidgetRowState.REFUSED
    }

/** The tick a row offers: the List widget's own action, only where [rowState] is a circle to tick. */
internal fun WidgetListedItem.tickAction(): Action? =
    if (rowState() != WidgetRowState.UNTICKED) {
        null
    } else {
        actionRunCallback<ToggleItemAction>(
            actionParametersOf(
                ToggleItemAction.LIST_ID to list.id,
                ToggleItemAction.ITEM_ID to item.id,
                ToggleItemAction.IS_CHECKED to item.isChecked,
                ToggleItemAction.ACCOUNT_SCOPE to (list.accountScope ?: ""),
            ),
        )
    }

/** `clearlist://list?id=` for a list in a Today or Chores row. */
internal fun WidgetListedItem.listLink(): String = "clearlist://list?id=${list.id}"

/** `clearlist://review?list=` (W21): the list's Ticks to Approve sheet, for an admin. */
internal fun reviewLink(listId: String?): String = if (listId == null) "clearlist://" else "clearlist://review?list=${listId.lowercase()}"

/** [context]'s night mode, for the bitmaps that pick a day or night colour themselves. */
internal fun Context.isNightMode(): Boolean =
    resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

/** [color] flattened over the widget's container, for an image's tint, which can't be translucent. */
internal fun WidgetSkin.flat(
    context: Context,
    color: Color,
    alpha: Float,
): Color = flatten(color, alpha, palette.container.resolve(context))
