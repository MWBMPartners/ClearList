package com.mwbm.clearlist.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Bundle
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
import androidx.glance.appwidget.LocalAppWidgetOptions
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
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
        val settings = graph.appSettings()
        // The lists as they are now, so the first frame is never a placeholder.
        val initial = lists.first()
        provideContent {
            val data by lists.collectAsState(initial)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            // Read on every redraw ([REDRAWN] changes for redraws that are only about time).
            state[REDRAWN]
            val look = WidgetStyleResolver.look(WidgetStyleChoice.fromRaw(state[WidgetStateKeys.STYLE]), appStyle.raw)
            // Hide on Lock Screen applies on a keyguard host only (W25): names are then always drawn as dots.
            val hide = state[WidgetStateKeys.HIDE_LOCKED] == true && isKeyguardHost(LocalAppWidgetOptions.current)
            WidgetBody(data, state[LIST_ID], clock.instant(), look, hide)
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        // The widget picker's preview: iOS's placeholder, the widget's own sample.
        val sample = sampleList(ItemIcons.library(context))
        provideContent { WidgetBody(WidgetData(listOf(sample), groceryId = ""), null, Instant.now(), WidgetLook.NATIVE) }
    }

    public companion object {
        /** Whether the host that placed this widget is a lock screen (`OPTION_APPWIDGET_HOST_CATEGORY`, docs/widgets/DESIGN.md W25). */
        internal fun isKeyguardHost(options: Bundle): Boolean =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, -1) == AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD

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

/**
 * The widget for [data]: the list [configuredId] names, else the primary list, in the size the launcher gives it and the
 * [look] its style (Native unless asked, as before styles).
 */
@Composable
internal fun WidgetBody(
    data: WidgetData,
    configuredId: String?,
    now: Instant,
    look: WidgetLook = WidgetLook.NATIVE,
    hide: Boolean = false,
) {
    val size = LocalSize.current
    // The amounts' numbers in the widget's own locale, as the launcher composes it.
    val locale = LocalContext.current.resources.configuration.locales[0]
    val snapshot = data.resolve(configuredId)
    val skin = rememberSkin(look, snapshot?.accentColorHex ?: EMPTY_LIST_HEX)
    val metrics = skin.metrics
    WidgetFrame(skin) {
        if (snapshot == null) {
            EmptyWidget(skin)
        } else {
            when (ClearlistWidget.family(size)) {
                ClearlistWidget.Family.SMALL -> SmallWidget(skin, WidgetContent.small(snapshot), hide)
                ClearlistWidget.Family.MEDIUM ->
                    MediumWidget(skin, WidgetContent.medium(snapshot, now, locale, rowLimit = metrics.mediumRows), now, hide)
                ClearlistWidget.Family.LARGE ->
                    LargeWidget(skin, WidgetContent.large(snapshot, now, locale, rowLimit = metrics.largeRows), now, size.width, hide)
            }
        }
    }
}

/** What the empty widget colours its list with: Indigo, the app's own colour. */
private const val EMPTY_LIST_HEX = "#5856D6"

/** The widget's receiver: Android delivers the widget's updates and deletions here. */
public class ClearlistWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ClearlistWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        // The first widget placed: the 60-minute refresh starts (iOS's timeline policy `.after(60 minutes)`, W14).
        WidgetUpdates.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        // The refresh stays while another of our widgets is placed.
        WidgetUpdates.cancelIfNonePlaced(context)
    }
}
