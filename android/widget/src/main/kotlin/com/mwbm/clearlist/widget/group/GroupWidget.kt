package com.mwbm.clearlist.widget.group

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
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
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.featureslogic.GroupWidgetModel
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.ClearlistWidget
import com.mwbm.clearlist.widget.EmptyLine
import com.mwbm.clearlist.widget.HeaderRule
import com.mwbm.clearlist.widget.ListLinkRow
import com.mwbm.clearlist.widget.Marker
import com.mwbm.clearlist.widget.R
import com.mwbm.clearlist.widget.RowSeparator
import com.mwbm.clearlist.widget.RowsColumn
import com.mwbm.clearlist.widget.RowsPanel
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
import com.mwbm.clearlist.widget.ringBitmap
import com.mwbm.clearlist.widget.sampleList
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.resolve
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first

/**
 * The Group widget (iOS `GroupWidget`, "Group", "A group's lists and what's left."; docs/widgets/DESIGN.md §5.3): one group, small,
 * medium or large by the space the launcher gives it. Small is a ring of the group's total progress with what's left; medium and
 * large list its lists, each with its marker, emoji, name, a mini ring and "5 left". A list's row opens the list, the rest the
 * group. The group is chosen in [com.mwbm.clearlist.widget.SelectListActivity]'s groups mode, else the first group.
 *
 * Privacy (W13): the groups, and the lists in them, come only from group roots the account can read
 * ([com.mwbm.clearlist.core.data.WidgetLists.groups]), so a list-only member of a shared list never sees its group's name here.
 */
public class GroupWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val lists = graph.widgetLists()
        val settings = graph.appSettings()
        val initialLists = lists.data.first()
        val initialGroups = lists.groups.first()
        provideContent {
            val data by lists.data.collectAsState(initialLists)
            val groups by lists.groups.collectAsState(initialGroups)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            state[ClearlistWidget.REDRAWN]
            val group = chosen(groups, state[WidgetStateKeys.GROUP_ID])
            GroupBody(group, data.lists, lookOf(state, appStyle.raw), hideLocked(state))
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        val sample = sampleList(ItemIcons.library(context))
        provideContent {
            val group = WidgetGroupSnapshot("preview-group", "Birthday weekend", "🎉", "#FF2D55", listOf(sample.id))
            GroupBody(group, listOf(sample), WidgetLook.NATIVE, false)
        }
    }

    public companion object {
        /** The group Select Group chose, else the first (iOS `GroupEntityQuery`'s default); null with no group. */
        internal fun chosen(
            groups: List<WidgetGroupSnapshot>,
            configuredId: String?,
        ): WidgetGroupSnapshot? =
            groups.firstOrNull { configuredId != null && it.id.equals(configuredId, ignoreCase = true) } ?: groups.firstOrNull()

        /** Rows in the medium and the large widget (4 and 8; Compact 5 and 12). */
        internal fun rowLimit(
            skin: WidgetSkin,
            large: Boolean,
        ): Int =
            when {
                large -> if (skin.look.style == LookStyle.COMPACT) 12 else 8
                else -> if (skin.look.style == LookStyle.COMPACT) 5 else 4
            }
    }
}

/** What the empty widget colours itself with: Indigo, the app's own colour. */
private const val EMPTY_HEX = "#5856D6"

/** The widget (a group's header, rows and ring), which opens the group. */
internal const val GROUP_TAG: String = "group-widget"
internal const val GROUP_HEADER_TAG: String = "group-header"
internal const val GROUP_RING_TAG: String = "group-ring"
internal const val GROUP_NO_LISTS_TAG: String = "group-no-lists"

/** `clearlist://group?id=` (W21). */
internal fun groupLink(group: WidgetGroupSnapshot): String = "clearlist://group?id=${group.id.lowercase()}"

/** The widget for [group], whose lists are among [lists]; null [group]: the account has none. */
@Composable
internal fun GroupBody(
    group: WidgetGroupSnapshot?,
    lists: List<WidgetListSnapshot>,
    look: WidgetLook = WidgetLook.NATIVE,
    hide: Boolean = false,
) {
    val size = LocalSize.current
    val skin = rememberSkin(look, group?.accentColorHex ?: EMPTY_HEX)
    WidgetFrame(skin) {
        if (group == null) {
            EmptyLine(skin, LocalContext.current.getString(R.string.widget_group_empty), "checklist")
        } else {
            val model = GroupWidgetModel.make(group, lists)
            when (ClearlistWidget.family(size)) {
                ClearlistWidget.Family.SMALL -> GroupSmall(skin, group, model, hide)
                ClearlistWidget.Family.MEDIUM -> GroupRows(skin, group, model, hide, large = false)
                ClearlistWidget.Family.LARGE -> GroupRows(skin, group, model, hide, large = true)
            }
        }
    }
}

/** What the header and the ring say of the group: "🎉 Birthday weekend, 12 left". */
private fun spoken(
    context: Context,
    group: WidgetGroupSnapshot,
    model: GroupWidgetModel,
    hide: Boolean,
): String =
    if (hide) context.getString(R.string.widget_hidden) else "${group.emoji} ${group.name}, ${ListWidgetModel.leftText(model.totalLeft)}"

@Composable
private fun GroupSmall(
    skin: WidgetSkin,
    group: WidgetGroupSnapshot,
    model: GroupWidgetModel,
    hide: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    val density = context.resources.displayMetrics.density
    val total = model.total
    val progress = if (total > 0) (total - model.totalLeft).toDouble() / total else 0.0
    val ringColor = p.ringProgress.resolve(context)
    val track = p.ringTrack.resolve(context)
    val ring =
        remember(progress, ringColor, track, density, m) {
            ringBitmap(progress, ringColor, track, m.ringPoints, m.ringStroke, m.roundCaps, density)
        }
    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .semantics {
                    testTag = GROUP_TAG
                    contentDescription = spoken(context, group, model, hide)
                }.clickable(openList(context, groupLink(group))),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = GlanceModifier.size(m.ringPoints.dp).semantics { testTag = GROUP_RING_TAG }, contentAlignment = Alignment.Center) {
            Image(provider = ImageProvider(ring), contentDescription = null, modifier = GlanceModifier.size(m.ringPoints.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${model.totalLeft}", style = skin.countStyle(p.text, fixed(skin.pt(22f, 20f))))
                Text(
                    context.getString(R.string.widget_left),
                    style = TextStyle(color = p.textSecondary, fontSize = fixed(10f), fontWeight = FontWeight.Medium),
                )
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Marker(skin, context)
            Text(hidden(group.emoji, hide), style = TextStyle(fontSize = fixed(13f)), modifier = GlanceModifier.padding(end = 4.dp))
            Text(
                hidden(group.name, hide),
                style = TextStyle(color = p.text, fontSize = fixed(12f), fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun GroupRows(
    skin: WidgetSkin,
    group: WidgetGroupSnapshot,
    model: GroupWidgetModel,
    hide: Boolean,
    large: Boolean,
) {
    val context = LocalContext.current
    val p = skin.palette
    val m = skin.metrics
    val rows = model.rows.take(GroupWidget.rowLimit(skin, large))
    val points = if (large) m.largeName else m.mediumName
    val rowHeight = if (large) m.largeRowHeight else m.mediumRowHeight
    Column(
        modifier =
            GlanceModifier.fillMaxSize().semantics { testTag = GROUP_TAG }.clickable(openList(context, groupLink(group))),
    ) {
        Row(
            modifier =
                GlanceModifier
                    .fillMaxWidth()
                    .height(if (large) 26.dp else 22.dp)
                    .semantics {
                        testTag = GROUP_HEADER_TAG
                        contentDescription = spoken(context, group, model, hide)
                    },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Marker(skin, context)
            Text(hidden(group.emoji, hide), style = TextStyle(fontSize = fixed(points)), modifier = GlanceModifier.padding(end = 5.dp))
            Text(
                hidden(group.name, hide),
                style = TextStyle(color = p.text, fontSize = fixed(points), fontWeight = FontWeight.Bold),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Text(
                ListWidgetModel.leftText(model.totalLeft),
                style = skin.countStyle(p.textSecondary, fixed(if (large) 13f else 12f), FontWeight.Normal),
                maxLines = 1,
                modifier = GlanceModifier.padding(start = 5.dp),
            )
        }
        Spacer(GlanceModifier.height(5.dp))
        HeaderRule(skin)
        Spacer(GlanceModifier.height(5.dp))
        if (rows.isEmpty()) {
            Box(
                GlanceModifier.fillMaxWidth().height(60.dp).semantics { testTag = GROUP_NO_LISTS_TAG },
                contentAlignment = Alignment.Center,
            ) {
                Text(context.getString(R.string.widget_group_no_lists), style = TextStyle(color = p.textSecondary, fontSize = fixed(13f)))
            }
        } else {
            RowsPanel(skin) {
                RowsColumn(rows) { index, row ->
                    if (index > 0) RowSeparator(skin)
                    ListLinkRow(
                        skin,
                        row.emoji,
                        row.name,
                        row.accentColorHex,
                        row.left,
                        "clearlist://list?id=${row.listID}",
                        rowHeight,
                        hide,
                        progress = if (row.total > 0) (row.total - row.left).toDouble() / row.total else 0.0,
                    )
                }
            }
        }
    }
}

/** The widget's receiver: Android delivers its updates here. */
public class GroupWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GroupWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdates.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdates.cancelIfNonePlaced(context)
    }
}
