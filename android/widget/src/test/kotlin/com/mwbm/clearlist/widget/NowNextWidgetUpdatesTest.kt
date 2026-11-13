package com.mwbm.clearlist.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.TravelMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/**
 * When the Now and Next widget is drawn again for time alone (iOS `NowNextTimeline.slots`: a slot at every leave-by and start,
 * a reload after the last): the next boundary, planned as a one-off job that replaces the one before, dropped when there is
 * none or nothing is placed, and the feed's own changes.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalCoroutinesApi::class)
class NowNextWidgetUpdatesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = Instant.parse("2026-06-02T09:00:00Z")
    private val at = now.epochSecond

    private fun plan(
        id: String,
        start: Long,
        travel: Long? = null,
    ) = NowNextPlan(
        id = id,
        tripId = "t",
        stopId = "s",
        day = "2026-06-02",
        name = id,
        start = start,
        zoneId = "Europe/London",
        travelSeconds = travel,
        travelMode = if (travel == null) null else TravelMode.WALK,
    )

    private fun data(vararg plans: NowNextPlan) = NowNextData(plans = plans.toList())

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    @After
    fun tearDown() {
        work.cancelAllWork().result.get(10, TimeUnit.SECONDS)
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private val work get() = WorkManager.getInstance(context)

    private var drawn = 0

    private fun infos(): List<WorkInfo> = work.getWorkInfosForUniqueWork(NowNextWidgetUpdates.REDRAW_WORK).get()

    @Test
    fun `the next redraw is the first leave-by or start after now`() {
        // Leave-by 10:46 (start 11:00, 14 minutes), start 11:00, the next plan's 13:00.
        val d = data(plan("a", at + 7_200, travel = 840), plan("b", at + 14_400))
        assertEquals(at + 7_200 - 840, NowNextWidgetUpdates.nextRedraw(d, at))
        assertEquals(at + 7_200, NowNextWidgetUpdates.nextRedraw(d, at + 7_200 - 840))
        assertEquals(at + 14_400, NowNextWidgetUpdates.nextRedraw(d, at + 7_200))
        assertNull(NowNextWidgetUpdates.nextRedraw(d, at + 14_400))
    }

    @Test
    fun `a plan not yet inside the 36 hours the widget shows is redrawn for as it comes in`() {
        val far = data(plan("a", at + 40 * 3_600))
        assertEquals(at + 4 * 3_600, NowNextWidgetUpdates.nextRedraw(far, at))
        // Beyond the horizon there is no boundary in it, so the entry moment is the redraw; a sooner boundary wins.
        val both = data(plan("a", at + 600), plan("b", at + 40 * 3_600))
        assertEquals(at + 600, NowNextWidgetUpdates.nextRedraw(both, at))
        assertNull(NowNextWidgetUpdates.nextRedraw(NowNextData(), at))
    }

    @Test
    fun `a plan checked off or crossed out is no boundary`() {
        val d = NowNextData(plans = listOf(plan("a", at + 600).copy(checked = true), plan("b", at + 900).copy(crossedOut = true)))
        assertNull(NowNextWidgetUpdates.nextRedraw(d, at))
    }

    @Test
    fun `the redraw is one job at the next boundary that replaces the last and goes when there is none`() {
        NowNextWidgetUpdates.schedule(context, NowNextWidgetUpdates.nextRedraw(data(plan("a", at + 7_200, travel = 840)), at), now)
        assertEquals(Duration.ofSeconds(7_200 - 840).toMillis(), infos().single { it.state == WorkInfo.State.ENQUEUED }.initialDelayMillis)
        NowNextWidgetUpdates.schedule(context, NowNextWidgetUpdates.nextRedraw(data(plan("a", at + 1_800)), at), now)
        assertEquals(Duration.ofMinutes(30).toMillis(), infos().single { it.state == WorkInfo.State.ENQUEUED }.initialDelayMillis)
        NowNextWidgetUpdates.schedule(context, NowNextWidgetUpdates.nextRedraw(NowNextData(), at), now)
        assertTrue(infos().none { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun `removing the last widget stops the redraws`() {
        NowNextWidgetUpdates.schedule(context, at + 600, now)
        assertEquals(1, infos().count { it.state == WorkInfo.State.ENQUEUED })
        NowNextWidgetUpdates.cancel(context)
        assertTrue(infos().all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun `the feed's changes plan the next boundary once they settle`() =
        runTest {
            val feed = MutableStateFlow(NowNextData())
            val clock = Clock.fixed(now, ZoneOffset.UTC)
            val job =
                NowNextWidgetUpdates(
                    context,
                    feed,
                    clock,
                    widgets = { listOf(object : GlanceId {}) },
                    redraw = { drawn++ },
                ).follow(this)
            advanceUntilIdle()
            assertTrue(infos().none { it.state == WorkInfo.State.ENQUEUED })
            feed.value = data(plan("a", at + 3_600))
            advanceUntilIdle()
            assertEquals(Duration.ofHours(1).toMillis(), infos().single { it.state == WorkInfo.State.ENQUEUED }.initialDelayMillis)
            assertEquals(2, drawn)
            job.cancel()
        }

    @Test
    fun `with no widget placed the feed plans nothing`() =
        runTest {
            val feed = MutableStateFlow(data(plan("a", at + 600)))
            val clock = Clock.fixed(now, ZoneOffset.UTC)
            val job = NowNextWidgetUpdates(context, feed, clock, widgets = { emptyList() }, redraw = { drawn++ }).follow(this)
            advanceUntilIdle()
            assertTrue(infos().none { it.state == WorkInfo.State.ENQUEUED })
            job.cancel()
        }

    @Test
    fun `it never asks for a timer update of its own`() {
        val info = File("src/main/res/xml/trip_now_next_widget_info.xml").readText()
        assertTrue(info.contains("""android:updatePeriodMillis="0""""))
    }
}
