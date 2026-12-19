package com.mwbm.clearlist.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.AppStyle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * When placed widgets are drawn again for time alone (iOS's timeline: reload after 60 minutes, W14, and entries at the
 * countdown's changes): the 60-minute refresh while a widget is placed, and a one-off redraw at the next change of
 * the list each widget shows, replaced as the lists change and dropped when nothing counts down.
 */
@RunWith(AndroidJUnit4::class)
class WidgetUpdatesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val sample = WidgetListSnapshot.SAMPLE.copy(isReadOnly = false)
    private val party = sample.copy(id = "party", name = "Party", isPinned = false)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    /** Nothing planned here runs on into the next test, whose WorkManager is a new one. */
    @After
    fun tearDown() {
        work.cancelAllWork().result.get(10, TimeUnit.SECONDS)
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private val work get() = WorkManager.getInstance(context)

    private fun infos(name: String): List<WorkInfo> = work.getWorkInfosForUniqueWork(name).get()

    private fun place(widgetId: Int) {
        val provider = ComponentName(context, ClearlistWidgetReceiver::class.java)
        val info = AppWidgetProviderInfo().apply { this.provider = provider }
        shadowOf(AppWidgetManager.getInstance(context)).apply {
            addInstalledProvider(info)
            addBoundWidget(widgetId, info)
        }
    }

    @Test
    fun `the 60-minute refresh runs while a widget is placed`() {
        WidgetUpdates.schedulePeriodic(context)
        WidgetUpdates.schedulePeriodic(context)
        val periodic = infos(WidgetUpdates.PERIODIC_WORK).single()
        assertEquals(WorkInfo.State.ENQUEUED, periodic.state)
        assertEquals(TimeUnit.MINUTES.toMillis(60), periodic.periodicityInfo?.repeatIntervalMillis)
        WidgetUpdates.cancel(context)
        assertTrue(infos(WidgetUpdates.PERIODIC_WORK).all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun `a widget counting down is drawn again at its next change, and not once nothing counts down`() =
        runBlocking {
            place(3)
            val event = now.plus(Duration.ofHours(5))
            WidgetUpdates.scheduleNextRedraw(context, WidgetData(listOf(sample.copy(eventDate = event)), ""), now)
            val redraw = infos(WidgetUpdates.REDRAW_WORK).single()
            assertEquals(WorkInfo.State.ENQUEUED, redraw.state)
            assertEquals(Duration.ofHours(5).toMillis(), redraw.initialDelayMillis)

            // The event is gone: nothing to plan.
            WidgetUpdates.scheduleNextRedraw(context, WidgetData(listOf(sample), ""), now)
            assertTrue(infos(WidgetUpdates.REDRAW_WORK).all { it.state == WorkInfo.State.CANCELLED })
        }

    @Test
    fun `each widget counts down to the event of the list it shows, and the soonest is planned`() =
        runBlocking {
            place(4)
            place(5)
            val ids = GlanceAppWidgetManager(context).getGlanceIds(ClearlistWidget::class.java)
            assertEquals(2, ids.size)
            // The second widget shows Party, whose event is sooner than the primary list's.
            updateAppWidgetState(context, ids[1]) { it[ClearlistWidget.LIST_ID] = "PARTY" }
            val data =
                WidgetData(
                    listOf(sample.copy(eventDate = now.plus(Duration.ofHours(9))), party.copy(eventDate = now.plus(Duration.ofHours(2)))),
                    "",
                )
            WidgetUpdates.scheduleNextRedraw(context, data, now)
            assertEquals(
                Duration.ofHours(2).toMillis(),
                infos(WidgetUpdates.REDRAW_WORK)
                    .single {
                        it.state == WorkInfo.State.ENQUEUED
                    }.initialDelayMillis,
            )
        }

    @Test
    fun `with no widget placed nothing is planned`() =
        runBlocking {
            WidgetUpdates.scheduleNextRedraw(context, WidgetData(listOf(sample.copy(eventDate = now.plusSeconds(60))), ""), now)
            assertTrue(infos(WidgetUpdates.REDRAW_WORK).none { it.state == WorkInfo.State.ENQUEUED })
        }

    @Test
    fun `a change of the app's style redraws the widgets, and the style it starts with does not`() =
        runBlocking {
            val style = kotlinx.coroutines.flow.MutableStateFlow(AppStyle.NATIVE)
            var drawn = 0
            val job = WidgetUpdates.followStyle(this, style) { drawn++ }
            kotlinx.coroutines.yield()
            assertEquals(0, drawn)
            style.value = AppStyle.LEDGER
            kotlinx.coroutines.yield()
            assertEquals(1, drawn)
            // The same style again is no change.
            style.value = AppStyle.LEDGER
            style.value = AppStyle.SOFT
            kotlinx.coroutines.yield()
            assertEquals(2, drawn)
            job.cancel()
        }
}
