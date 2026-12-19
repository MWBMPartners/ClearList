package com.mwbm.clearlist.widget.inbox

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.featureslogic.InboxWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.widget.ClearlistWidget
import com.mwbm.clearlist.widget.PillButton
import com.mwbm.clearlist.widget.R
import com.mwbm.clearlist.widget.SectionLabel
import com.mwbm.clearlist.widget.WidgetEntryPoint
import com.mwbm.clearlist.widget.WidgetFrame
import com.mwbm.clearlist.widget.WidgetUpdates
import com.mwbm.clearlist.widget.fixed
import com.mwbm.clearlist.widget.lookOf
import com.mwbm.clearlist.widget.openList
import com.mwbm.clearlist.widget.rememberSkin
import com.mwbm.clearlist.widget.theme.WidgetLook
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first

/**
 * The Smart Inbox widget (iOS `InboxWidget`, "Smart Inbox", "How many items need you."; docs/widgets/DESIGN.md §5.5, W26): how many
 * items need the person, as a count and one sentence, with a "Review" button that opens the inbox (`clearlist://inbox`). Counts only:
 * it holds no sender, subject, merchant or item, so it has nothing to hide on a lock screen and nothing a lock screen could leak.
 * The count is the badge the inbox's toolbar icon shows ([com.mwbm.clearlist.core.data.WidgetLists.inbox]). Small only: the
 * lock-screen families have no Android equivalent (§3.6).
 */
public class InboxWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val inbox = graph.widgetLists().inbox
        val settings = graph.appSettings()
        val initial = inbox.first()
        provideContent {
            val snapshot by inbox.collectAsState(initial)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            state[ClearlistWidget.REDRAWN]
            InboxBody(snapshot, lookOf(state, appStyle.raw))
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        provideContent { InboxBody(WidgetInboxSnapshot(count = 3, enabled = true), WidgetLook.NATIVE) }
    }
}

/** The Indigo the widget is coloured with: it has no list. */
private const val INBOX_HEX = "#5856D6"

/** The widget, the count and the sentence. */
internal const val INBOX_TAG: String = "inbox-widget"
internal const val INBOX_COUNT_TAG: String = "inbox-count"
internal const val INBOX_SENTENCE_TAG: String = "inbox-sentence"

/** The "Review" button. */
internal const val INBOX_REVIEW_TAG: String = "inbox-review"

/** The widget for [snapshot] (null: nothing has been read yet, the same as an inbox with nothing in it). */
@Composable
internal fun InboxBody(
    snapshot: WidgetInboxSnapshot?,
    look: WidgetLook = WidgetLook.NATIVE,
) {
    val context = LocalContext.current
    val skin = rememberSkin(look, INBOX_HEX)
    val p = skin.palette
    val count = if (snapshot?.enabled == true) maxOf(snapshot.count, 0) else 0
    val sentence = InboxWidgetModel.text(snapshot)
    val open = openList(context, "clearlist://inbox")
    WidgetFrame(skin) {
        Column(
            modifier =
                GlanceModifier
                    .fillMaxSize()
                    .semantics {
                        testTag = INBOX_TAG
                        contentDescription = sentence
                    }.clickable(open),
        ) {
            SectionLabel(skin, context.getString(R.string.widget_inbox_name))
            Spacer(GlanceModifier.height(4.dp))
            Text("$count", style = skin.countStyle(p.text, fixed(34f)), modifier = GlanceModifier.semantics { testTag = INBOX_COUNT_TAG })
            Text(
                sentence,
                style = TextStyle(color = p.textSecondary, fontSize = fixed(12f)),
                maxLines = 2,
                modifier = GlanceModifier.semantics { testTag = INBOX_SENTENCE_TAG },
            )
            Spacer(GlanceModifier.defaultWeight())
            if (count > 0) PillButton(skin, context.getString(R.string.widget_inbox_review), open, INBOX_REVIEW_TAG)
        }
    }
}

/** The widget's receiver: Android delivers its updates here. */
public class InboxWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = InboxWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdates.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdates.cancelIfNonePlaced(context)
    }
}
