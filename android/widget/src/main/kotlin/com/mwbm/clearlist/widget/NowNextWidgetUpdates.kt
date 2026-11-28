package com.mwbm.clearlist.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.featureslogic.NowNext
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Keeps the Now and Next widget in step. iOS gives WidgetKit a timeline (a slot now, one at every leave-by and start, a reload
 * after the last, `NowNextTimeline.slots`); Android has no timeline, so the same moments are met two ways:
 * - the countdown is a Chronometer that ticks on the home screen without the app, so no redraw is needed for it to move;
 * - [follow] redraws when the feed changes (a plan edited, a travel time arriving), and a one-off WorkManager job ([REDRAW_WORK],
 *   replaced each time) redraws at [nextRedraw]: the next leave-by or start, where the words and the next plan change (a
 *   plan starting is "now", and the widget moves on), or the moment a later plan comes inside the 36 hours it shows.
 *
 * iOS's "reload in an hour when no boundary" and "in 6 hours with no entries" aren't needed: nothing is polled, and a plan
 * appearing is a feed change or the horizon above. Nothing runs while no plan is coming up, and the network is never asked.
 * WorkManager may run the job a little late (as [WidgetUpdates]'s do).
 */
public class NowNextWidgetUpdates(
    private val context: Context,
    private val data: Flow<NowNextData>,
    private val clock: Clock,
    /** The widgets on the home screen now (a test gives its own). */
    private val widgets: suspend () -> List<GlanceId> = { placed(context) },
    /** Draws the placed widgets again now (a test gives its own). */
    private val redraw: suspend () -> Unit = { TripNowNextWidget().updateAll(context) },
) {
    /** Follows the feed from now on, redrawing the widget on each change and planning the next boundary. */
    @OptIn(FlowPreview::class)
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            data.debounce(WidgetUpdates.SETTLE).collect { feed ->
                if (widgets().isEmpty()) return@collect
                redraw()
                schedule(context, nextRedraw(feed, clock.instant().epochSecond), clock.instant())
            }
        }

    public companion object {
        internal const val REDRAW_WORK = "clearlist.nownext.redraw"

        /** The widgets on the home screen now. */
        public suspend fun placed(context: Context): List<GlanceId> =
            GlanceAppWidgetManager(context).getGlanceIds(TripNowNextWidget::class.java)

        /**
         * When the widget next needs drawing for time alone, in epoch seconds: the first [NowNext.boundaries] (a leave-by or a
         * start after [now]) or, if sooner, the moment a plan comes within [NowNext.SNAPSHOT_HORIZON]; null when neither.
         */
        public fun nextRedraw(
            data: NowNextData,
            now: Long,
        ): Long? {
            val boundary = NowNext.boundaries(data.plans, now).firstOrNull()
            val entering =
                data.plans
                    .filter { NowNext.eligible(it) }
                    .map { it.start - NowNext.SNAPSHOT_HORIZON }
                    .filter { it > now }
                    .minOrNull()
            return listOfNotNull(boundary, entering).minOrNull()
        }

        /** A one-off redraw at [nextRedraw], replacing any planned before; none when there is none or no widget is placed. */
        public suspend fun scheduleNextRedraw(
            context: Context,
            data: NowNextData,
            now: Instant,
        ) {
            schedule(context, if (placed(context).isEmpty()) null else nextRedraw(data, now.epochSecond), now)
        }

        /** A one-off redraw at [next] (epoch seconds), replacing any planned before; none when [next] is null. */
        internal fun schedule(
            context: Context,
            next: Long?,
            now: Instant,
        ) {
            val work = WorkManager.getInstance(context)
            if (next == null) {
                work.cancelUniqueWork(REDRAW_WORK)
                return
            }
            enqueue(work, Duration.between(now, Instant.ofEpochSecond(next)).toMillis().coerceAtLeast(0))
        }

        /** The first widget was placed: draw it and plan the next boundary now. */
        public fun redrawSoon(context: Context) {
            enqueue(WorkManager.getInstance(context), 0)
        }

        /** The last widget went: nothing more to redraw. */
        public fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(REDRAW_WORK)
        }

        private fun enqueue(
            work: WorkManager,
            delayMillis: Long,
        ) {
            val request = OneTimeWorkRequestBuilder<NowNextRedrawWorker>().setInitialDelay(delayMillis, TimeUnit.MILLISECONDS).build()
            work.enqueueUniqueWork(REDRAW_WORK, ExistingWorkPolicy.REPLACE, request)
        }

        /** Redraws every placed widget now (the time has moved on) and plans the next. */
        public suspend fun redrawAll(
            context: Context,
            data: NowNextData,
            clock: Clock,
        ) {
            val now = clock.instant()
            for (id in placed(context)) {
                updateAppWidgetState(context, id) { it[ClearlistWidget.REDRAWN] = now.toEpochMilli() }
                TripNowNextWidget().update(context, id)
            }
            scheduleNextRedraw(context, data, now)
        }
    }
}

/** The redraw at a leave-by or start ([NowNextWidgetUpdates.redrawAll]). */
public class NowNextRedrawWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
        NowNextWidgetUpdates.redrawAll(applicationContext, graph.nowNextFeed().data.first(), graph.clock())
        return Result.success()
    }
}
