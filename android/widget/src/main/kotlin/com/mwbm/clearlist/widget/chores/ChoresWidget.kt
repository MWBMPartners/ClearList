package com.mwbm.clearlist.widget.chores

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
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
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetListedItem
import com.mwbm.clearlist.core.featureslogic.WidgetNotice
import com.mwbm.clearlist.widget.ApproveButton
import com.mwbm.clearlist.widget.ClearlistWidget
import com.mwbm.clearlist.widget.EmptyLine
import com.mwbm.clearlist.widget.HeaderRule
import com.mwbm.clearlist.widget.ListedItemRow
import com.mwbm.clearlist.widget.NoticeLine
import com.mwbm.clearlist.widget.PillButton
import com.mwbm.clearlist.widget.R
import com.mwbm.clearlist.widget.RowSeparator
import com.mwbm.clearlist.widget.RowsColumn
import com.mwbm.clearlist.widget.RowsPanel
import com.mwbm.clearlist.widget.SectionLabel
import com.mwbm.clearlist.widget.WidgetEntryPoint
import com.mwbm.clearlist.widget.WidgetFrame
import com.mwbm.clearlist.widget.WidgetSkin
import com.mwbm.clearlist.widget.WidgetUpdates
import com.mwbm.clearlist.widget.fixed
import com.mwbm.clearlist.widget.hidden
import com.mwbm.clearlist.widget.hideLocked
import com.mwbm.clearlist.widget.lookOf
import com.mwbm.clearlist.widget.openList
import com.mwbm.clearlist.widget.pt
import com.mwbm.clearlist.widget.rememberSkin
import com.mwbm.clearlist.widget.reviewLink
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.resolve
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/**
 * The Chores widget (iOS `ChoresWidget`, "Chores", "Approve ticks, or tick off your chores."; docs/widgets/DESIGN.md §5.4): for a
 * parent, an admin of a shared list that holds ticks for approval, the ticks to approve with an Approve button on each (and
 * "Approve All"); for a child, their chores with a two-segment ring and tick buttons. [ChoresModel] picks the pane, and the
 * widget's "Show" option can force one. Approve is [ApproveTicksAction], which runs in the app's process, where the session is:
 * the widget holds none. A failed approval shows as a one-line notice above the rows ([com.mwbm.clearlist.widget.WidgetNotices]),
 * a tick waiting for approval stays a clock with no tap target (W12), and the lists' rules decide what is offered.
 */
public class ChoresWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val notices = graph.widgetNotices()
        val clock = graph.clock()
        val settings = graph.appSettings()
        // The lists with the account's notices (a notice is the account's, W18).
        val feed = graph.widgetLists().scoped.flatMapLatest { scoped -> notices.flow(scoped.accountScope).map { scoped.data to it } }
        val initial = feed.first()
        provideContent {
            val read by feed.collectAsState(initial)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            state[ClearlistWidget.REDRAWN]
            val mode = state[WidgetStateKeys.CHORES_SHOW]?.let(ChoresModel.Mode::fromRaw) ?: ChoresModel.Mode.AUTOMATIC
            val model = ChoresModel.make(read.first.lists, mode)
            val notice = WidgetNotice.live(read.second, WidgetNotice.CHORES, clock.instant())?.text
            ChoresBody(model, notice, lookOf(state, appStyle.raw), hideLocked(state))
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        provideContent { ChoresBody(ChoresModel.make(emptyList(), ChoresModel.Mode.AUTOMATIC), null, WidgetLook.NATIVE, false) }
    }

    public companion object {
        /** Approval rows in the medium and the large widget (2 and 6; Compact 3 and 10), and a child's chores (3 and 7; Compact 4 and 11). */
        internal fun approvalRows(
            skin: WidgetSkin,
            large: Boolean,
        ): Int = if (large) skin.pick(6, 10) else skin.pick(2, 3)

        internal fun choreRows(
            skin: WidgetSkin,
            large: Boolean,
        ): Int = if (large) skin.pick(7, 11) else skin.pick(3, 4)

        private fun WidgetSkin.pick(
            normal: Int,
            compact: Int,
        ): Int = if (look.style == LookStyle.COMPACT) compact else normal
    }
}

/** What Tint washes the widget in: the first row's list, else the app's indigo (iOS `ChoresEntry.accentHex`). */
private const val EMPTY_HEX = "#5856D6"

internal fun ChoresModel.accentHex(): String = (approvals + mine).firstOrNull()?.list?.accentColorHex ?: EMPTY_HEX

/** The widget's content, by pane. */
internal const val CHORES_TAG: String = "chores-widget"
internal const val CHORES_COUNT_TAG: String = "chores-count"
internal const val CHORES_REVIEW_TAG: String = "chores-review"
internal const val CHORES_APPROVE_ALL_TAG: String = "chores-approve-all"
internal const val CHORES_RING_TAG: String = "chores-ring"
internal const val CHORES_EMPTY_TAG: String = "chores-empty"

/** An approval row, by the item's id. */
internal fun approvalTag(itemId: String): String = "chores-approval-$itemId"

/** An item's Approve button, by its id. */
internal fun approveTag(itemId: String): String = "chores-approve-$itemId"

/** A chore row, by the item's id. */
internal fun choreTag(itemId: String): String = "chores-chore-$itemId"

/** The widget for [model], with [notice] (the newest live failure line, if any) above its rows. */
@Composable
internal fun ChoresBody(
    model: ChoresModel,
    notice: String?,
    look: WidgetLook = WidgetLook.NATIVE,
    hide: Boolean = false,
) {
    val context = LocalContext.current
    val skin = rememberSkin(look, model.accentHex())
    WidgetFrame(skin) {
        when (model.pane) {
            ChoresModel.Pane.APPROVALS -> ChoresApprovals(skin, model, notice, hide)
            ChoresModel.Pane.MINE -> ChoresMine(skin, model, notice, hide)
            ChoresModel.Pane.NOTHING_TO_APPROVE -> ChoresEmpty(skin, notice, context.getString(R.string.widget_chores_nothing_to_approve))
            ChoresModel.Pane.NO_CHORES -> ChoresEmpty(skin, notice, context.getString(R.string.widget_chores_no_chores))
        }
    }
}

@Composable
private fun ChoresEmpty(
    skin: WidgetSkin,
    notice: String?,
    text: String,
) {
    Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = CHORES_EMPTY_TAG }) {
        notice?.let { NoticeLine(skin, it) }
        Box(GlanceModifier.defaultWeight().fillMaxWidth()) { EmptyLine(skin, text, "checkmark.circle") }
    }
}

/** Whether "Approve All" shows: every waiting tick on one list, two or more of them (iOS `sameList`, `approvals.count >= 2`). */
internal fun showsApproveAll(approvals: List<WidgetListedItem>): Boolean =
    approvals.size >= 2 && approvals.map { it.list.id }.distinct().size == 1

/** The approve action for [rows] (by list): what the Approve button sends, and what "Approve All" sends for all of them (on one list, at most 50 items). */
@Composable
private fun approveAction(rows: List<WidgetListedItem>): Action {
    val requests = rows.groupBy({ it.list.id }, { it.item.id })
    return actionRunCallback<ApproveTicksAction>(
        actionParametersOf(
            ApproveTicksAction.REQUESTS to ApproveTicksAction.encode(requests),
            ApproveTicksAction.ACCOUNT_SCOPE to (rows.firstOrNull()?.list?.accountScope ?: ""),
        ),
    )
}

// The parent's view

@Composable
private fun ChoresApprovals(
    skin: WidgetSkin,
    model: ChoresModel,
    notice: String?,
    hide: Boolean,
) {
    val approvals = model.approvals
    when (ClearlistWidget.family(LocalSize.current)) {
        ClearlistWidget.Family.SMALL -> ApprovalsSmall(skin, approvals, notice)
        ClearlistWidget.Family.MEDIUM -> ApprovalRows(skin, approvals, notice, hide, large = false)
        ClearlistWidget.Family.LARGE -> ApprovalRows(skin, approvals, notice, hide, large = true)
    }
}

@Composable
private fun ticksToApprove(count: Int): String =
    LocalContext.current.resources.getQuantityString(R.plurals.widget_chores_ticks_to_approve, count, count)

@Composable
private fun ApprovalsSmall(
    skin: WidgetSkin,
    approvals: List<WidgetListedItem>,
    notice: String?,
) {
    val context = LocalContext.current
    val p = skin.palette
    val review = openList(context, reviewLink(approvals.firstOrNull()?.list?.id))
    Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = CHORES_TAG }.clickable(review)) {
        SectionLabel(skin, context.getString(R.string.widget_chores_to_approve))
        notice?.let {
            Spacer(GlanceModifier.height(3.dp))
            NoticeLine(skin, it)
        }
        Spacer(GlanceModifier.height(3.dp))
        Text(
            "${approvals.size}",
            style = skin.countStyle(p.text, fixed(34f)),
            modifier =
                GlanceModifier.semantics {
                    testTag =
                        CHORES_COUNT_TAG
                },
        )
        Text(ticksToApprove(approvals.size), style = TextStyle(color = p.textSecondary, fontSize = fixed(12f)), maxLines = 2)
        Spacer(GlanceModifier.defaultWeight())
        PillButton(skin, context.getString(R.string.widget_chores_review), review, CHORES_REVIEW_TAG)
    }
}

@Composable
private fun ApprovalRows(
    skin: WidgetSkin,
    approvals: List<WidgetListedItem>,
    notice: String?,
    hide: Boolean,
    large: Boolean,
) {
    val context = LocalContext.current
    val shown = approvals.take(ChoresWidget.approvalRows(skin, large))
    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .semantics { testTag = CHORES_TAG }
                .clickable(openList(context, reviewLink(approvals.firstOrNull()?.list?.id))),
    ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(skin, ticksToApprove(approvals.size), GlanceModifier.defaultWeight())
            // Approve All (iOS `ChoresWidget.rows`): shown only when every waiting tick is on one list and there are two or more;
            // with ticks on several lists each row has its own Approve. Up to 50 items go in the one review.
            if (large && showsApproveAll(approvals)) {
                PillButton(
                    skin,
                    context.getString(R.string.widget_chores_approve_all),
                    approveAction(approvals),
                    CHORES_APPROVE_ALL_TAG,
                    points = 11f,
                )
            }
        }
        notice?.let {
            Spacer(GlanceModifier.height(3.dp))
            NoticeLine(skin, it)
        }
        Spacer(GlanceModifier.height(3.dp))
        HeaderRule(skin)
        Spacer(GlanceModifier.height(3.dp))
        RowsPanel(skin) {
            RowsColumn(shown) { index, row ->
                if (index > 0) RowSeparator(skin)
                ApprovalRow(skin, row, hide)
            }
        }
    }
}

/** An approval row: emoji, name, "by {who}" and the list's name; the text opens the review, the glyph approves (admins only). */
@Composable
private fun ApprovalRow(
    skin: WidgetSkin,
    row: WidgetListedItem,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val item = row.item
    val by = item.pendingBy?.let { ListWidgetModel.firstWord(it) ?: it }
    val height = skin.pt(38f, 29f).dp
    val spoken =
        if (hide) {
            context.getString(R.string.widget_hidden)
        } else {
            "${item.emoji} ${item.name}, ${by?.let {
                context.getString(
                    R.string.widget_chores_by,
                    it,
                )
            }.orEmpty()} ${row.list.name}".replace(" , ", ", ").trim()
        }
    Row(
        modifier =
            GlanceModifier.fillMaxWidth().height(height).semantics {
                testTag = approvalTag(item.id)
                contentDescription = spoken
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.defaultWeight().clickable(openList(context, reviewLink(row.list.id))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                hidden(item.emoji, hide),
                style = TextStyle(fontSize = fixed(skin.pt(16f, 14f))),
                modifier = GlanceModifier.padding(end = 6.dp),
            )
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    hidden(item.name, hide),
                    style = TextStyle(color = p.text, fontSize = fixed(skin.pt(13f, 12f)), fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                Row {
                    if (by != null) {
                        Text(
                            hidden(context.getString(R.string.widget_chores_by, by), hide),
                            style = TextStyle(color = p.textSecondary, fontSize = fixed(11f)),
                            maxLines = 1,
                            modifier = GlanceModifier.padding(end = 4.dp),
                        )
                    }
                    Text(hidden(row.list.name, hide), style = TextStyle(color = p.textSecondary, fontSize = fixed(11f)), maxLines = 1)
                }
            }
        }
        if (row.list.isAdmin == true) {
            ApproveButton(
                skin,
                points = skin.pt(26f, 22f),
                height = height,
                description = context.getString(R.string.widget_chores_approve_item, item.name),
                action = approveAction(listOf(row)),
                tag = approveTag(item.id),
            )
        }
    }
}

// The child's view

@Composable
private fun ChoresMine(
    skin: WidgetSkin,
    model: ChoresModel,
    notice: String?,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    when (val family = ClearlistWidget.family(LocalSize.current)) {
        ClearlistWidget.Family.SMALL ->
            Column(
                modifier = GlanceModifier.fillMaxSize().semantics { testTag = CHORES_TAG },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                notice?.let {
                    NoticeLine(skin, it)
                    Spacer(GlanceModifier.height(6.dp))
                }
                ChoresRing(skin, model, skin.pt(70f, 64f))
                Spacer(GlanceModifier.height(6.dp))
                Text(
                    choresLeft(model.left),
                    style = TextStyle(color = p.text, fontSize = fixed(12f), fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                    maxLines = 2,
                )
            }
        else -> {
            val large = family == ClearlistWidget.Family.LARGE
            val rows = model.mine.take(ChoresWidget.choreRows(skin, large))
            Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = CHORES_TAG }) {
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(GlanceModifier.padding(end = 8.dp)) { ChoresRing(skin, model, if (large) 34f else 28f) }
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        SectionLabel(skin, context.getString(R.string.widget_chores_my_chores))
                        Text(
                            choresLeft(model.left),
                            style = TextStyle(color = p.text, fontSize = fixed(skin.pt(14f, 13f)), fontWeight = FontWeight.Medium),
                            maxLines = 1,
                        )
                    }
                }
                notice?.let {
                    Spacer(GlanceModifier.height(3.dp))
                    NoticeLine(skin, it)
                }
                Spacer(GlanceModifier.height(3.dp))
                HeaderRule(skin)
                Spacer(GlanceModifier.height(3.dp))
                RowsPanel(skin) {
                    RowsColumn(rows) { index, row ->
                        if (index > 0) RowSeparator(skin)
                        ListedItemRow(
                            skin,
                            row,
                            hide,
                            tick = true,
                            height = skin.pt(30f, 24f).dp,
                            tag = choreTag(row.item.id),
                            listEmoji = false,
                        )
                    }
                }
            }
        }
    }
}

/** "5 chores left", "1 chore left" or "All chores done". */
@Composable
private fun choresLeft(left: Int): String {
    val resources = LocalContext.current.resources
    return if (left <
        1
    ) {
        resources.getString(R.string.widget_chores_all_done)
    } else {
        resources.getQuantityString(R.plurals.widget_chores_left, left, left)
    }
}

/** The two-segment ring (W12): ticked chores, then the ones waiting for approval in a lighter stroke, and "done/total" in it. */
@Composable
private fun ChoresRing(
    skin: WidgetSkin,
    model: ChoresModel,
    points: Float,
) {
    val context = LocalContext.current
    val p = skin.palette
    val density = context.resources.displayMetrics.density
    val ledger = skin.look.style == LookStyle.LEDGER
    val fill = p.ringProgress.resolve(context)
    val track = p.ringTrack.resolve(context)
    val stroke = maxOf(3f, points * if (ledger) 0.05f else 0.11f)
    val ring =
        remember(model.done, model.waiting, model.total, fill, track, density, points, ledger) {
            choresRingBitmap(model.done, model.waiting, model.total, fill, track, points, stroke, !ledger, density)
        }
    val spoken =
        context.getString(R.string.widget_chores_done_of, model.done, model.total) +
            if (model.waiting > 0) ", " + context.getString(R.string.widget_chores_waiting, model.waiting) else ""
    Box(
        modifier =
            GlanceModifier.size(points.dp).semantics {
                testTag = CHORES_RING_TAG
                contentDescription = spoken
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(points.dp))
        Text("${model.done}/${model.total}", style = skin.countStyle(p.text, fixed(maxOf(8f, points * 0.19f))), maxLines = 1)
    }
}

internal fun choresRingBitmap(
    done: Int,
    waiting: Int,
    total: Int,
    color: Color,
    track: Color,
    points: Float,
    strokePoints: Float,
    round: Boolean,
    density: Float,
): Bitmap {
    val size = (points * density).roundToInt().coerceAtLeast(1)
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
    val doneShare = if (total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
    val waitShare = if (total > 0) (waiting.toDouble() / total).coerceIn(0.0, 1.0 - doneShare) else 0.0
    if (waitShare > 0) {
        paint.color = color.copy(alpha = color.alpha * 0.4f).toArgb()
        paint.strokeCap = Paint.Cap.BUTT
        canvas.drawArc(bounds, (-90 + 360 * doneShare).toFloat(), (360 * waitShare).toFloat(), false, paint)
    }
    if (doneShare > 0) {
        paint.color = color.toArgb()
        paint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        canvas.drawArc(bounds, -90f, (360 * doneShare).toFloat(), false, paint)
    }
    return bitmap
}

/** The widget's receiver: Android delivers its updates here. */
public class ChoresWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChoresWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdates.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdates.cancelIfNonePlaced(context)
    }
}
