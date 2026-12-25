package com.mwbm.clearlist.widget.today

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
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
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextEntries
import com.mwbm.clearlist.core.featureslogic.NowNextEntry
import com.mwbm.clearlist.core.featureslogic.TodayModel
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListedItem
import com.mwbm.clearlist.widget.ClearlistWidget
import com.mwbm.clearlist.widget.EmptyLine
import com.mwbm.clearlist.widget.ListLinkRow
import com.mwbm.clearlist.widget.ListedItemRow
import com.mwbm.clearlist.widget.R
import com.mwbm.clearlist.widget.RowSeparator
import com.mwbm.clearlist.widget.RowsColumn
import com.mwbm.clearlist.widget.SectionLabel
import com.mwbm.clearlist.widget.WidgetEntryPoint
import com.mwbm.clearlist.widget.WidgetFrame
import com.mwbm.clearlist.widget.WidgetSkin
import com.mwbm.clearlist.widget.WidgetUpdates
import com.mwbm.clearlist.widget.fixed
import com.mwbm.clearlist.widget.hidden
import com.mwbm.clearlist.widget.lookOf
import com.mwbm.clearlist.widget.openApp
import com.mwbm.clearlist.widget.openList
import com.mwbm.clearlist.widget.pt
import com.mwbm.clearlist.widget.rememberSkin
import com.mwbm.clearlist.widget.sampleList
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.timerViews
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The Today widget (iOS `TodayWidget`, "Today", "What's due, yours and next, across lists."; docs/widgets/DESIGN.md §5.2): what is
 * due today, what is given to the person and the next plan, across lists, with the grocery lists with something left. Small, medium
 * or large by the space the launcher gives it, as the List widget is; it has no list to choose, only the Style row
 * ([TodayConfigActivity]). Due and Yours rows tick on the large widget by the List widget's rules (the tick, a clock while it
 * waits, a bullet where the person can't). A row opens its list, the Next row its day, a shopping row its list.
 *
 * iOS hands WidgetKit a timeline with an entry at each Now and Next boundary and at midnight ([com.mwbm.clearlist.core.featureslogic.WidgetTimelines.todayDates]),
 * and scores each entry's relevance; Android has neither. This widget reads the lists and the Now and Next feed live, counts down
 * with a Chronometer, and [WidgetUpdates] redraws it at the same moments (a boundary, midnight, and every 60 minutes), so "due
 * today" changes with no write.
 */
public class TodayWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val lists = graph.widgetLists().data
        val feed = graph.nowNextFeed()
        val clock = graph.clock()
        val settings = graph.appSettings()
        val initial = lists.first()
        val initialFeed = feed.current()
        provideContent {
            val data by lists.collectAsState(initial)
            val nowNext by feed.data.collectAsState(initialFeed)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            state[ClearlistWidget.REDRAWN]
            val now = clock.instant()
            val locale: Locale = LocalContext.current.resources.configuration.locales[0]
            val entries =
                NowNextEntries.of(
                    nowNext.plans,
                    nowNext.trips,
                    now.epochSecond,
                    locale,
                    DateFormat.is24HourFormat(LocalContext.current),
                )
            val model = TodayModel.make(data.lists, entries, data.groceryId.takeIf { it.isNotEmpty() }, now, ZoneId.systemDefault())
            val hide =
                state[com.mwbm.clearlist.widget.theme.WidgetStateKeys.HIDE_LOCKED] == true &&
                    ClearlistWidget.isKeyguardHost(androidx.glance.appwidget.LocalAppWidgetOptions.current)
            TodayBody(model, data.lists.isNotEmpty(), now, lookOf(state, appStyle.raw), hide)
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        // The picker's preview: the sample list's grocery shopping and a due item.
        val sample = sampleList(ItemIcons.library(context))
        provideContent {
            val now = Instant.now()
            TodayBody(
                TodayModel.make(listOf(sample), emptyList(), sample.id, now, ZoneId.systemDefault()),
                true,
                now,
                WidgetLook.NATIVE,
                false,
            )
        }
    }
}

/** What the empty Tint widget colours itself with: Indigo, the app's own colour. */
private const val EMPTY_HEX = "#5856D6"

/** Tint's colour: the next stop's, else the first row's list, else the app's indigo (iOS `TodayEntry.accentHex`). */
internal fun TodayModel.accentHex(): String =
    next?.accentColorHex ?: (due + yours).firstOrNull()?.list?.accentColorHex ?: shopping.firstOrNull()?.accentColorHex ?: EMPTY_HEX

/** The widget for [model] at [now]: [hasData] is whether the app has written any list yet. */
@Composable
internal fun TodayBody(
    model: TodayModel,
    hasData: Boolean,
    now: Instant,
    look: WidgetLook = WidgetLook.NATIVE,
    hide: Boolean = false,
) {
    val size = LocalSize.current
    val skin = rememberSkin(look, model.accentHex())
    WidgetFrame(skin) {
        if (!hasData && model.isEmpty) {
            EmptyLine(skin, LocalContext.current.getString(R.string.widget_empty), "checklist")
        } else {
            when (ClearlistWidget.family(size)) {
                ClearlistWidget.Family.SMALL -> TodaySmall(skin, model, now, hide)
                ClearlistWidget.Family.MEDIUM -> TodayMedium(skin, model, now, hide)
                ClearlistWidget.Family.LARGE -> TodayLarge(skin, model, now, hide)
            }
        }
    }
}

/** The widgets' small count, the Due and Yours rows' limits and the Shopping rows' limit (iOS `TodayWidget.swift`). */
internal object TodayRows {
    const val MEDIUM_ITEMS: Int = 3
    const val SHOPPING: Int = 3

    fun dueLimit(skin: WidgetSkin): Int = if (skin.look.style == LookStyle.COMPACT) 8 else 5

    fun yoursLimit(skin: WidgetSkin): Int = if (skin.look.style == LookStyle.COMPACT) 5 else 3
}

/** The whole small widget, which opens the app. */
internal const val TODAY_TAG: String = "today-widget"

/** Today's count, "3 due · 2 yours" and the next plan. */
internal const val TODAY_COUNT_TAG: String = "today-count"
internal const val TODAY_SUMMARY_TAG: String = "today-summary"
internal const val TODAY_NEXT_LINE_TAG: String = "today-next-line"
internal const val TODAY_NEXT_ROW_TAG: String = "today-next-row"

/** A Due or Yours row, by the item's id. */
internal fun todayRowTag(itemId: String): String = "today-row-$itemId"

@Composable
private fun TodaySmall(
    skin: WidgetSkin,
    model: TodayModel,
    now: Instant,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val count = model.due.size + model.yours.size
    Column(
        modifier = GlanceModifier.fillMaxSize().semantics { testTag = TODAY_TAG }.clickable(openApp()),
    ) {
        SectionLabel(skin, context.getString(R.string.widget_today))
        if (count == 0 && model.next == null) {
            Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                Text(
                    context.getString(R.string.widget_today_nothing),
                    style = TextStyle(color = p.text, fontSize = fixed(15f), fontWeight = FontWeight.Medium),
                )
            }
        } else {
            Spacer(GlanceModifier.height(3.dp))
            Text(
                "$count",
                style = skin.countStyle(p.text, fixed(26f)),
                modifier = GlanceModifier.semantics { testTag = TODAY_COUNT_TAG },
            )
            Text(
                summary(context, model.due.size, model.yours.size),
                style = TextStyle(color = p.textSecondary, fontSize = fixed(12f)),
                maxLines = 1,
                modifier = GlanceModifier.semantics { testTag = TODAY_SUMMARY_TAG },
            )
            Spacer(GlanceModifier.defaultWeight())
            model.next?.let { next ->
                val line = context.getString(R.string.widget_today_next_line, next.planName, next.startText)
                Text(
                    hidden(line, hide),
                    style = TextStyle(color = p.textSecondary, fontSize = fixed(11f)),
                    maxLines = 2,
                    modifier = GlanceModifier.semantics { testTag = TODAY_NEXT_LINE_TAG },
                )
            }
        }
    }
}

/** "3 due · 2 yours"; a part with none is left out. */
internal fun summary(
    context: Context,
    due: Int,
    yours: Int,
): String {
    val dueText = if (due > 0) context.getString(R.string.widget_today_due_count, due) else null
    val yoursText = if (yours > 0) context.getString(R.string.widget_today_yours_count, yours) else null
    return when {
        dueText != null && yoursText != null -> context.getString(R.string.widget_today_summary, dueText, yoursText)
        else -> dueText ?: yoursText ?: ""
    }
}

@Composable
private fun TodayMedium(
    skin: WidgetSkin,
    model: TodayModel,
    now: Instant,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val rows = (model.due + model.yours).take(TodayRows.MEDIUM_ITEMS)
    val height = skin.metrics.mediumRowHeight
    Row(modifier = GlanceModifier.fillMaxSize().semantics { testTag = TODAY_TAG }.clickable(openApp())) {
        Column(modifier = GlanceModifier.defaultWeight().padding(end = if (model.shopping.isEmpty()) 0.dp else 6.dp)) {
            val next = model.next
            if (next != null) {
                SectionLabel(skin, context.getString(R.string.widget_today_next))
                TodayNextRow(skin, next, now, hide, height)
            } else {
                SectionLabel(skin, context.getString(R.string.widget_today))
            }
            if (rows.isEmpty()) {
                if (next == null) {
                    Text(
                        context.getString(R.string.widget_today_nothing),
                        style = TextStyle(color = p.textSecondary, fontSize = fixed(13f)),
                        modifier = GlanceModifier.padding(top = 4.dp),
                    )
                }
            } else {
                RowsColumn(rows) { index, row ->
                    if (index > 0) RowSeparator(skin)
                    ListedItemRow(skin, row, hide, tick = false, height = height, tag = todayRowTag(row.item.id))
                }
            }
        }
        if (model.shopping.isNotEmpty()) {
            Column(modifier = GlanceModifier.defaultWeight().padding(start = 6.dp)) {
                SectionLabel(skin, context.getString(R.string.widget_today_shopping))
                RowsColumn(model.shopping.take(TodayRows.SHOPPING)) { _, list -> ShoppingRow(skin, list, hide, height) }
            }
        }
    }
}

@Composable
private fun TodayLarge(
    skin: WidgetSkin,
    model: TodayModel,
    now: Instant,
    hide: Boolean,
) {
    val context = LocalContext.current
    val height = skin.metrics.largeRowHeight
    Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = TODAY_TAG }.clickable(openApp())) {
        if (model.isEmpty) {
            EmptyLine(skin, context.getString(R.string.widget_today_nothing), "checkmark.circle")
        } else {
            model.next?.let { next ->
                Column {
                    SectionLabel(skin, context.getString(R.string.widget_today_next))
                    TodayNextRow(skin, next, now, hide, height)
                }
            }
            TodaySection(skin, context.getString(R.string.widget_today_due), model.due.take(TodayRows.dueLimit(skin)), hide, height)
            TodaySection(skin, context.getString(R.string.widget_today_yours), model.yours.take(TodayRows.yoursLimit(skin)), hide, height)
            if (model.shopping.isNotEmpty()) {
                Column(modifier = GlanceModifier.padding(top = 2.dp)) {
                    SectionLabel(skin, context.getString(R.string.widget_today_shopping))
                    RowsColumn(model.shopping.take(TodayRows.SHOPPING)) { _, list -> ShoppingRow(skin, list, hide, height) }
                }
            }
        }
    }
}

/** A titled block of tick rows, shown only when it isn't empty. */
@Composable
private fun TodaySection(
    skin: WidgetSkin,
    title: String,
    rows: List<WidgetListedItem>,
    hide: Boolean,
    height: androidx.compose.ui.unit.Dp,
) {
    if (rows.isEmpty()) return
    Column(modifier = GlanceModifier.padding(top = 2.dp)) {
        SectionLabel(skin, title)
        RowsColumn(rows) { index, row ->
            if (index > 0) RowSeparator(skin)
            ListedItemRow(skin, row, hide, tick = true, height = height, tag = todayRowTag(row.item.id))
        }
    }
}

@Composable
private fun ShoppingRow(
    skin: WidgetSkin,
    list: WidgetListSnapshot,
    hide: Boolean,
    height: androidx.compose.ui.unit.Dp,
) {
    ListLinkRow(
        skin,
        list.emoji,
        list.name,
        list.accentColorHex,
        ListWidgetModel.left(list),
        "clearlist://list?id=${list.id}",
        height,
        hide,
    )
}

/** The next plan: its trip's emoji, the plan's name and its words with the time ticking; a tap opens the plan's day. */
@Composable
private fun TodayNextRow(
    skin: WidgetSkin,
    plan: NowNextEntry,
    now: Instant,
    hide: Boolean,
    height: androidx.compose.ui.unit.Dp,
) {
    val context = LocalContext.current
    val p = skin.palette
    Row(
        modifier =
            GlanceModifier
                .fillMaxWidth()
                .height(height)
                .semantics { testTag = TODAY_NEXT_ROW_TAG }
                .clickable(openList(context, NowNextEntries.link(plan))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            hidden(plan.tripEmoji, hide),
            style = TextStyle(fontSize = fixed(skin.pt(14f, 12f))),
            modifier = GlanceModifier.padding(end = 6.dp),
        )
        Text(
            hidden(plan.planName, hide),
            style = TextStyle(color = p.text, fontSize = fixed(skin.pt(13f, 12f)), fontWeight = FontWeight.Medium),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        PhaseText(skin, plan, now)
    }
}

/** "Leave in 12:00" or "Starts in 1:05:00" with the time ticking, or "Time to leave" or "Starting now" alone (iOS `WidgetPhaseText`). */
@Composable
internal fun PhaseText(
    skin: WidgetSkin,
    plan: NowNextEntry,
    now: Instant,
) {
    val context = LocalContext.current
    val accent = skin.palette.accentText
    val style = TextStyle(color = accent, fontSize = fixed(skin.pt(11f, 10f)))
    val phase = NowNextEntries.phase(plan, now)
    val words =
        when (phase) {
            is NowNext.Phase.LeaveIn -> context.getString(R.string.now_next_leave_in) + " "
            is NowNext.Phase.StartsIn -> context.getString(R.string.now_next_starts_in) + " "
            is NowNext.Phase.TimeToLeave -> context.getString(R.string.widget_phase_time_to_leave)
            NowNext.Phase.StartingNow -> context.getString(R.string.widget_phase_starting_now)
        }
    val until =
        when (phase) {
            is NowNext.Phase.LeaveIn -> Instant.ofEpochSecond(phase.until)
            is NowNext.Phase.StartsIn -> Instant.ofEpochSecond(phase.until)
            else -> null
        }
    if (until == null) {
        Text(words, style = style, maxLines = 1)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(words, style = style, maxLines = 1)
            AndroidRemoteViews(
                timerViews(context, until, now, skin.solid(context, accent), sizeDp = skin.pt(11f, 10f)),
                GlanceModifier.semantics { testTag = TODAY_TIMER_TAG },
            )
        }
    }
}

/** The next plan's ticking time. */
internal const val TODAY_TIMER_TAG: String = "today-timer"

/** The widget's receiver: Android delivers its updates here. */
public class TodayWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TodayWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdates.schedulePeriodic(context)
        WidgetUpdates.redrawSoon(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdates.cancelIfNonePlaced(context)
    }
}
