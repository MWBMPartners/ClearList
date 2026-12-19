package com.mwbm.clearlist.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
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
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.featureslogic.NowNextEntries
import com.mwbm.clearlist.core.featureslogic.WidgetContent
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetTimelines
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.widget.chores.ChoresWidget
import com.mwbm.clearlist.widget.chores.ChoresWidgetReceiver
import com.mwbm.clearlist.widget.group.GroupWidget
import com.mwbm.clearlist.widget.group.GroupWidgetReceiver
import com.mwbm.clearlist.widget.inbox.InboxWidget
import com.mwbm.clearlist.widget.inbox.InboxWidgetReceiver
import com.mwbm.clearlist.widget.today.TodayWidget
import com.mwbm.clearlist.widget.today.TodayWidgetReceiver
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps placed widgets in step (iOS reloads its widget timelines when the app writes a changed snapshot,
 * ContentView.swift:437-439, and asks to be reloaded after 60 minutes and at the countdown's changes,
 * ClearlistWidget.swift; docs/widgets/DESIGN.md W14): every widget redraws when what it shows changes (the lists for List, Today,
 * Group and Chores, the Now and Next feed for Today, the groups, the inbox count, the Chores notices), again when its countdown
 * changes shape or its relative time moves on or Today's day turns over (a one-off WorkManager job, which Android may run a little
 * late), and every 60 minutes while any widget is placed.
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
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            // The Now and Next widget follows its own feed (M9a); it is started here so one call keeps every widget in step.
            val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
            NowNextWidgetUpdates(context, graph.nowNextFeed().data, clock).follow(this)
            // A new app style redraws every widget (DESIGN W2): the ones set to Match App take it.
            followStyle(this, graph.appSettings().flow(AppSetting.APP_STYLE)) {
                redrawStyled(context)
                // ...and the ongoing shopping notice, which is used from the main thread.
                withContext(Dispatchers.Main) { graph.shoppingActivities().restyle() }
            }
            publishPreview()
            // The Now and Next feed moves Today (W14: writeNowNext reloads Now and Next and Today).
            launch {
                graph.nowNextFeed().data.debounce(SETTLE).collect { feed ->
                    if (placed(context, TodayWidget::class.java).isEmpty()) return@collect
                    TodayWidget().updateAll(context)
                    scheduleNextRedraw(context, lists.data.first(), clock.instant(), feed)
                }
            }
            // The groups move the Group widget, the inbox count the Smart Inbox, and a Chores notice or its running out the Chores
            // widget (W14).
            launch { lists.groups.debounce(SETTLE).collect { GroupWidget().updateAll(context) } }
            launch { lists.inbox.debounce(SETTLE).collect { InboxWidget().updateAll(context) } }
            launch {
                lists.scoped.flatMapLatest { graph.widgetNotices().flow(it.accountScope) }.debounce(SETTLE).collect {
                    ChoresWidget().updateAll(context)
                }
            }
            // Approvals the person made that couldn't be sent are sent as soon as the app can (W19): at launch, and again whenever the
            // lists change, which a sync does on foreground and on reconnect; ReviewDrainWorker waits for the network after a failure.
            val reviews = graph.companionReviews()
            reviews.restore()
            lists.data.debounce(SETTLE).collect { data ->
                if (reviews.hasQueued()) runCatching { reviews.drain() }
                if (!anyPlaced(context)) return@collect
                // writeWidgetData changed: List, Today, Group and Chores reload (an updateAll with nothing placed does nothing).
                ClearlistWidget().updateAll(context)
                TodayWidget().updateAll(context)
                GroupWidget().updateAll(context)
                ChoresWidget().updateAll(context)
                scheduleNextRedraw(context, data, clock.instant(), graph.nowNextFeed().current())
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
        val manager = GlanceAppWidgetManager(context)
        val results = RECEIVERS.map { manager.setWidgetPreviews(it.kotlin) }
        if (results.all { it == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS }) prefs.putString(PREVIEW_KEY, installed)
    }

    public companion object {
        /** When the install whose preview the widget picker has was made (this device only). */
        public const val PREVIEW_KEY: String = "clearlist.widget.previewInstall"

        /** How long the lists settle before widgets redraw (a pull writes many rows at once). */
        public val SETTLE: kotlin.time.Duration = 500.milliseconds

        /** iOS's timeline policy: reload after 60 minutes (W14; it was 15). */
        public val PERIOD: Duration = Duration.ofMinutes(60)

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

        /** Redraws every placed widget, whatever changed about their look. */
        internal suspend fun redrawStyled(context: Context) {
            ClearlistWidget().updateAll(context)
            TripNowNextWidget().updateAll(context)
            TodayWidget().updateAll(context)
            GroupWidget().updateAll(context)
            ChoresWidget().updateAll(context)
            InboxWidget().updateAll(context)
        }

        /** The List widgets on the home screen now. */
        public suspend fun placed(context: Context): List<GlanceId> = placed(context, ClearlistWidget::class.java)

        /** The widgets of [kind] on the home screen now. */
        public suspend fun placed(
            context: Context,
            kind: Class<out GlanceAppWidget>,
        ): List<GlanceId> = GlanceAppWidgetManager(context).getGlanceIds(kind)

        /** Whether any widget of ours is placed (the 60-minute refresh runs while one is). */
        public fun anyPlaced(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return RECEIVERS.any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
        }

        /** The receivers whose widgets the refresh keeps drawn. */
        internal val RECEIVERS: List<Class<out GlanceAppWidgetReceiver>> =
            listOf(
                ClearlistWidgetReceiver::class.java,
                TodayWidgetReceiver::class.java,
                GroupWidgetReceiver::class.java,
                ChoresWidgetReceiver::class.java,
                InboxWidgetReceiver::class.java,
            )

        /** Every kind of widget this follows, except Now and Next, which follows its own feed. */
        internal val KINDS: List<Class<out GlanceAppWidget>> =
            listOf(
                ClearlistWidget::class.java,
                TodayWidget::class.java,
                GroupWidget::class.java,
                ChoresWidget::class.java,
                InboxWidget::class.java,
            )

        /** A widget was placed: draw it, and plan the next redraw, now. */
        public fun redrawSoon(context: Context) {
            val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(REDRAW_WORK, ExistingWorkPolicy.REPLACE, request)
        }

        /** A widget went: nothing more to refresh once none of ours is left. */
        public fun cancelIfNonePlaced(context: Context) {
            if (!anyPlaced(context)) cancel(context)
        }

        /** Starts the 60-minute refresh, if it isn't running. */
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
         * shows, and for Today the earliest of the next midnight, its last Now and Next boundary and an hour on: W14), a one-off
         * redraw then, replacing any planned before; none when no widget needs one.
         */
        public suspend fun scheduleNextRedraw(
            context: Context,
            data: WidgetData,
            now: Instant,
            nowNext: NowNextData? = null,
        ) {
            val list =
                placed(context)
                    .mapNotNull { id -> WidgetContent.nextRedraw(data.resolve(configuredList(context, id)), now) }
                    .minOrNull()
            val today =
                if (placed(context, TodayWidget::class.java).isEmpty()) {
                    null
                } else {
                    val entries = nowNext?.let { NowNextEntries.of(it.plans, it.trips, now.epochSecond) }.orEmpty()
                    WidgetTimelines.todayReloadAt(entries, now, ZoneId.systemDefault())
                }
            val next = listOfNotNull(list, today).minOrNull()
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
            nowNext: NowNextData? = null,
        ) {
            val now = clock.instant()
            var any = false
            for (kind in KINDS) {
                for (id in placed(context, kind)) {
                    any = true
                    updateAppWidgetState(context, id) { it[ClearlistWidget.REDRAWN] = now.toEpochMilli() }
                    widget(kind).update(context, id)
                }
            }
            if (any) scheduleNextRedraw(context, lists.data.first(), now, nowNext)
        }

        private fun widget(kind: Class<out GlanceAppWidget>): GlanceAppWidget =
            when (kind) {
                TodayWidget::class.java -> TodayWidget()
                GroupWidget::class.java -> GroupWidget()
                ChoresWidget::class.java -> ChoresWidget()
                InboxWidget::class.java -> InboxWidget()
                else -> ClearlistWidget()
            }
    }
}

/** The 60-minute refresh and the countdown's redraws ([WidgetUpdates.redrawAll]). */
public class WidgetRefreshWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
        WidgetUpdates.redrawAll(applicationContext, graph.widgetLists(), graph.clock(), graph.nowNextFeed().current())
        return Result.success()
    }
}
