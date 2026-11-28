package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextTrip
import com.mwbm.clearlist.core.featureslogic.NowNextWidgetContent
import com.mwbm.clearlist.core.featureslogic.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * What the Now and Next widget draws (iOS TripNowNextWidgetTests, `TripNowNextWidgetView`): the phase's words, the countdown, the
 * journey, the "Then" line, the empty state and the tap, as Glance composes them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class TripNowNextWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val trip = "0a1b2c3d-0000-4000-8000-0000000000aa"
    private val stop = "0a1b2c3d-0000-4000-8000-0000000000bb"

    /** 13:00 in London. */
    private val start = Instant.parse("2026-06-02T12:00:00Z").epochSecond

    private fun plan(
        id: String,
        name: String,
        at: Long,
        travel: Long? = null,
    ) = NowNextPlan(
        id = id,
        tripId = trip,
        stopId = stop,
        day = "2026-06-02",
        name = name,
        start = at,
        zoneId = "Europe/London",
        travelSeconds = travel,
        travelMode = if (travel == null) null else TravelMode.WALK,
    )

    private val data =
        NowNextData(
            plans = listOf(plan("a", "Tower of London", start, travel = 840), plan("b", "Dinner", start + 7_200)),
            trips = mapOf(trip to NowNextTrip("Spring tour", "🧭", "#2DD4BF")),
        )

    private fun at(now: Long) = Instant.ofEpochSecond(now)

    private fun link() = "clearlist://list?id=$trip&stop=$stop&day=2026-06-02"

    private fun openDay() = Intent(Intent.ACTION_VIEW, link().toUri()).setPackage(context.packageName)

    private fun body(
        size: DpSize,
        data: NowNextData,
        now: Long,
        test: androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest.() -> Unit,
    ) = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(size)
        provideComposable { NowNextBody(nowNextContent(data, at(now)), at(now)) }
        test()
    }

    @Test
    fun `before the leave-by time the big line says Leave in and counts down to it`() =
        body(small, data, start - 3_600) {
            onNode(hasText("Leave in ")).assertExists()
            onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertExists()
            onNode(hasText("Time to leave")).assertDoesNotExist()
            onNode(hasText("🧭 Next · Tower of London · 13:00")).assertExists()
            onNode(hasText("14 min walking")).assertExists()
        }

    @Test
    fun `from the leave-by time until the start it says Time to leave with no timer`() {
        for (now in listOf(start - 840, start - 100, start - 1)) {
            body(small, data, now) {
                onNode(hasText("Time to leave")).assertExists()
                onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertDoesNotExist()
                onNode(hasText("Leave in ")).assertDoesNotExist()
                onNode(hasText("14 min walking")).assertExists()
            }
        }
    }

    @Test
    fun `one second before the leave-by time it still says Leave in`() =
        body(small, data, start - 841) {
            onNode(hasText("Leave in ")).assertExists()
            onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertExists()
        }

    @Test
    fun `a plan with no travel time says Starts in and counts down to its start`() {
        val bare = data.copy(plans = listOf(plan("a", "Tower of London", start)))
        // Up to its last second it still counts down.
        body(small, bare, start - 1) {
            onNode(hasText("Starts in ")).assertExists()
        }
        body(small, bare, start - 1_800) {
            onNode(hasText("Starts in ")).assertExists()
            onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertExists()
            onNode(hasTestTag(NOW_NEXT_JOURNEY_TAG)).assertDoesNotExist()
        }
    }

    @Test
    fun `a plan that is starting says Starting now with no timer`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            val starting =
                TripNowNextWidget
                    .sample(at(start))
                    .copy(phase = NowNext.Phase.StartingNow, countdownTo = null, headline = "Starting now", journey = null)
            provideComposable { NowNextBody(starting, at(start)) }
            onNode(hasText("Starting now")).assertExists()
            onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertDoesNotExist()
        }

    @Test
    fun `once a plan has started the widget moves on to the next one`() =
        body(small, data, start) {
            onNode(hasText("🧭 Next · Dinner · 15:00")).assertExists()
            onNode(hasText("Starts in ")).assertExists()
            onNode(hasText("Tower of London")).assertDoesNotExist()
        }

    @Test
    fun `the medium widget adds a Then line for the plan after and the small one does not`() {
        body(medium, data, start - 3_600) {
            onNode(hasText("Then · Dinner · 15:00")).assertExists()
        }
        body(small, data, start - 3_600) {
            onNode(hasTestTag(NOW_NEXT_THEN_TAG)).assertDoesNotExist()
        }
        // The last plan has none after it.
        body(medium, data, start + 60) {
            onNode(hasTestTag(NOW_NEXT_THEN_TAG)).assertDoesNotExist()
        }
    }

    @Test
    fun `a tap opens the plan's day through the day link`() =
        body(small, data, start - 3_600) {
            onNode(hasTestTag(NOW_NEXT_TAG)).assertHasStartActivityClickAction(openDay())
        }

    @Test
    fun `the link has the id, stop and day in that order with lowercase ids`() {
        val upper = data.copy(plans = data.plans.map { it.copy(tripId = trip.uppercase(), stopId = stop.uppercase()) })
        val content = NowNextWidgetContent.of(upper.plans, mapOf(trip.uppercase() to data.trips.getValue(trip)), start - 3_600)
        assertEquals(link(), content?.link)
    }

    @Test
    fun `with nothing coming up it says No plans coming up and During a trip, and opens the app`() {
        for (size in listOf(small, medium)) {
            body(size, NowNextData(), start) {
                onNode(hasText("No plans coming up")).assertExists()
                onNode(hasText("During a trip, your next plan shows here.")).assertExists()
                onNode(hasTestTag(NOW_NEXT_TIMER_TAG)).assertDoesNotExist()
            }
        }
    }

    @Test
    fun `plans that are all past leave the empty state`() =
        body(small, data, start + 86_400) {
            onNode(hasText("No plans coming up")).assertExists()
        }

    @Test
    fun `the widget's colour is the trip's, mixed toward black or white until it reads`() {
        // Amber on white is about 1.6:1: it darkens; on black it stands as it is.
        val light = readableAccent("#FFCC00", dark = false)
        assert(
            light !=
                androidx.compose.ui.graphics
                    .Color(0xFFFFCC00),
        ) { "amber on white must darken" }
        assertEquals(
            androidx.compose.ui.graphics
                .Color(0xFFFFCC00),
            readableAccent("#FFCC00", dark = true),
        )
    }
}
