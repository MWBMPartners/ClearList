package com.mwbm.clearlist.widget

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps placed widgets in step (iOS reloads its widget timelines when the app writes a changed snapshot,
 * ContentView.swift:437-439, and asks to be reloaded after 15 minutes and at the countdown's changes,
 * ClearlistWidget.swift): every widget redraws when the lists it can show change, again when its countdown changes
 * shape or its relative time moves on (a one-off WorkManager job, which Android may run a little late), and every
 * 15 minutes while any widget is placed.
 */
public class WidgetUpdates(
    private val context: Context,
    private val lists: WidgetLists,
    private val prefs: PreferenceStore,
    private val clock: Clock,
) {
    /**
     * Follows the lists from now on, redrawing placed widgets on each change. From Android 15 it also gives the widget
     * picker the widget's preview once per install or update (iOS's gallery shows its placeholder, the widget's
     * sample); Android allows only a few a day, so a refusal is tried again at the next launch.
     */
    @OptIn(FlowPreview::class)
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            // The Now and Next widget follows its own feed (M9a); it is started here so one call keeps every widget in step.
            val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
            NowNextWidgetUpdates(context, graph.nowNextFeed().data, clock).follow(this)
            // A new app style redraws every widget (DESIGN W2): the ones set to Match App take it.
            followStyle(this, graph.appSettings().flow(AppSetting.APP_STYLE)) { redrawStyled(context) }
            publishPreview()
            lists.data.debounce(SETTLE).collect { data ->
                if (placed(context).isEmpty()) return@collect
                ClearlistWidget().updateAll(context)
                scheduleNextRedraw(context, data, clock.instant())
            }
        }

    private suspend fun publishPreview() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val installed =
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .lastUpdateTime
                .toString()
        if (prefs.getString(PREVIEW_KEY) == installed) return
        val result = GlanceAppWidgetManager(context).setWidgetPreviews(ClearlistWidgetReceiver::class)
        if (result == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) prefs.putString(PREVIEW_KEY, installed)
    }

    public companion object {
        /** When the install whose preview the widget picker has was made (this device only). */
        public const val PREVIEW_KEY: String = "clearlist.widget.previewInstall"

        /** How long the lists settle before widgets redraw (a pull writes many rows at once). */
        public val SETTLE: kotlin.time.Duration = 500.milliseconds

        /** iOS's timeline policy: reload after 15 minutes. */
        public val PERIOD: Duration = Duration.ofMinutes(15)

        internal const val PERIODIC_WORK = "clearlist.widget.refresh"
        internal const val REDRAW_WORK = "clearlist.widget.redraw"

        /** Calls [redraw] on each change of the app's style [style] after the one it starts with. */
        internal fun followStyle(
            scope: CoroutineScope,
            style: Flow<AppStyle>,
            redraw: suspend () -> Unit,
        ): Job =
            scope.launch {
                style.distinctUntilChanged().drop(1).collect { redraw() }
            }

        /** Redraws every placed List and Now and Next widget, whatever changed about their look. */
        internal suspend fun redrawStyled(context: Context) {
            ClearlistWidget().updateAll(context)
            TripNowNextWidget().updateAll(context)
        }

        /** The widgets on the home screen now. */
        public suspend fun placed(context: Context): List<GlanceId> =
            GlanceAppWidgetManager(context).getGlanceIds(ClearlistWidget::class.java)

        /** Starts the 15-minute refresh, if it isn't running. */
        public fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(PERIOD.toMinutes(), TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** The last widget went: nothing more to refresh. */
        public fun cancel(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(PERIODIC_WORK)
                cancelUniqueWork(REDRAW_WORK)
            }
        }

        /**
         * When any placed widget next needs drawing for time alone ([WidgetContent.nextRedraw] of the list each one
         * shows), a one-off redraw then, replacing any planned before; none when no widget counts down.
         */
        public suspend fun scheduleNextRedraw(
            context: Context,
            data: WidgetData,
            now: Instant,
        ) {
            val next =
                placed(context)
                    .mapNotNull { id -> WidgetContent.nextRedraw(data.resolve(configuredList(context, id)), now) }
                    .minOrNull()
            val work = WorkManager.getInstance(context)
            if (next == null) {
                work.cancelUniqueWork(REDRAW_WORK)
                return
            }
            val delay = Duration.between(now, next).toMillis().coerceAtLeast(0)
            val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
            work.enqueueUniqueWork(REDRAW_WORK, ExistingWorkPolicy.REPLACE, request)
        }

        /** The list Select List chose for widget [id], if any. */
        public suspend fun configuredList(
            context: Context,
            id: GlanceId,
        ): String? = getAppWidgetState<Preferences>(context, PreferencesGlanceStateDefinition, id)[ClearlistWidget.LIST_ID]

        /** Redraws every placed widget now, also one whose lists haven't changed (the time has), and plans the next. */
        public suspend fun redrawAll(
            context: Context,
            lists: WidgetLists,
            clock: Clock,
        ) {
            val ids = placed(context)
            val now = clock.instant()
            for (id in ids) {
                updateAppWidgetState(context, id) { it[ClearlistWidget.REDRAWN] = now.toEpochMilli() }
                ClearlistWidget().update(context, id)
            }
            if (ids.isNotEmpty()) scheduleNextRedraw(context, lists.data.first(), now)
        }
    }
}

/** The 15-minute refresh and the countdown's redraws ([WidgetUpdates.redrawAll]). */
public class WidgetRefreshWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
        WidgetUpdates.redrawAll(applicationContext, graph.widgetLists(), graph.clock())
        return Result.success()
    }
}
