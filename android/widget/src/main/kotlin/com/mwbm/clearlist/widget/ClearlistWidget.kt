package com.mwbm.clearlist.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import java.time.Instant

/**
 * The home-screen widget (iOS `ClearlistWidget`, "Clearlist", "See your shopping list at a glance."): one list, small,
 * medium or large by the space the launcher gives it, the list chosen in Select List or else the primary list.
 *
 * iOS's widget extension reads a snapshot the app writes to its App Group; this widget runs in the app's process and
 * reads the lists from Room through [com.mwbm.clearlist.core.data.WidgetLists] (PLAN §6.3). It follows them while
 * Glance keeps it composed, and [WidgetUpdates] redraws it when they change after that, when the countdown changes
 * shape, and every 15 minutes, as iOS's timeline asks to be reloaded.
 */
public class ClearlistWidget : GlanceAppWidget() {
    /** Each size the launcher reports, exactly: the large widget's progress bar is measured from it. */
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val lists = graph.widgetLists().data
        val clock = graph.clock()
        // The lists as they are now, so the first frame is never a placeholder.
        val initial = lists.first()
        provideContent {
            val data by lists.collectAsState(initial)
            val state = currentState<Preferences>()
            // Read on every redraw ([REDRAWN] changes for redraws that are only about time).
            state[REDRAWN]
            WidgetBody(data, state[LIST_ID], clock.instant())
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        // The widget picker's preview: iOS's placeholder, the widget's own sample.
        provideContent { WidgetBody(WidgetData(listOf(WidgetListSnapshot.SAMPLE), groceryId = ""), null, Instant.now()) }
    }

    public companion object {
        /** The list Select List chose for this widget (iOS `SelectListIntent.list`); none: the primary list. */
        public val LIST_ID: Preferences.Key<String> = stringPreferencesKey("clearlist.widget.listID")

        /** When the widget was last asked to redraw for time alone. */
        public val REDRAWN: Preferences.Key<Long> = longPreferencesKey("clearlist.widget.redrawn")

        /** From this width the widget is medium or large (iOS's medium and large families are as wide). */
        public val WIDE: Dp = 250.dp

        /** From this height, as wide, it is large. */
        public val TALL: Dp = 250.dp

        /** Which of iOS's families the launcher's [size] is. */
        public fun family(size: DpSize): Family =
            when {
                size.width < WIDE -> Family.SMALL
                size.height < TALL -> Family.MEDIUM
                else -> Family.LARGE
            }
    }

    /** iOS's `.systemSmall`, `.systemMedium`, `.systemLarge`. */
    public enum class Family { SMALL, MEDIUM, LARGE }
}

/** The widget for [data]: the list [configuredId] names, else the primary list, in the size the launcher gives it. */
@Composable
internal fun WidgetBody(
    data: WidgetData,
    configuredId: String?,
    now: Instant,
) {
    val size = LocalSize.current
    // The amounts' numbers in the widget's own locale, as the launcher composes it.
    val locale = LocalContext.current.resources.configuration.locales[0]
    val snapshot = data.resolve(configuredId)
    WidgetFrame {
        if (snapshot == null) {
            EmptyWidget()
        } else {
            when (ClearlistWidget.family(size)) {
                ClearlistWidget.Family.SMALL -> SmallWidget(WidgetContent.small(snapshot))
                ClearlistWidget.Family.MEDIUM -> MediumWidget(WidgetContent.medium(snapshot, now, locale), now)
                ClearlistWidget.Family.LARGE -> LargeWidget(WidgetContent.large(snapshot, now, locale), now, size.width)
            }
        }
    }
}

/** The widget's receiver: Android delivers the widget's updates and deletions here. */
public class ClearlistWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ClearlistWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        // The first widget placed: the 15-minute refresh starts (iOS's timeline policy `.after(15 minutes)`).
        WidgetUpdates.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdates.cancel(context)
    }
}
