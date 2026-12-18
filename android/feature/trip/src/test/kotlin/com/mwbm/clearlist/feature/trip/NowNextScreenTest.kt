package com.mwbm.clearlist.feature.trip

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.LeaveAlarm
import com.mwbm.clearlist.core.data.LeaveAlarms
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.data.NowNextPost
import com.mwbm.clearlist.core.data.NowNextSurface
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

/**
 * Ports of iOS `NowNextUITests` (ClearlistUITests/NowNextUITests.swift, same names) on the seeded "Spring tour", whose first day is today
 * for the first three (iOS `-clearlist.uiTestSeedTripToday YES`, the clock at 05:21 here as iOS's is at 08:00): today's Day screen asks
 * "Know when to leave" and Not Now puts the card away; another day and a trip that hasn't started don't ask; and the day a link or a
 * reminder named is pushed once. The permission is "not asked yet", as `-clearlist.uiTestLeavePrompt show` forces on iOS.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", sdk = [35])
class NowNextScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = InMemoryAppSettings()
    private val prefs = InMemoryPreferenceStore()
    private val inProgress = TripHarness(TripSeed.build(TripGallery.TODAY, TripGallery.NOW, firstDayOffset = TripSeed.TODAY_OFFSET))
    private val notStarted = TripHarness()

    private val model by lazy {
        LeavePromptViewModel(
            settings,
            NotificationPrompt(prefs),
            NowNextNotices(
                feed = flowOf(NowNextData()),
                surface =
                    object : NowNextSurface {
                        override fun post(post: NowNextPost) = Unit

                        override fun cancel() = Unit

                        override fun arm(
                            name: String,
                            at: Instant,
                        ) = Unit

                        override fun disarm(name: String) = Unit
                    },
                leaveAlarms =
                    object : LeaveAlarms {
                        override fun arm(alarm: LeaveAlarm) = Unit

                        override fun cancel(id: String) = Unit
                    },
                prefs = prefs,
                leaveReminders = flowOf(true),
                canPostOngoing = { false },
                canPostLeave = { false },
                isForeground = { false },
                travel = TravelStub.store(TravelStub.Clock()),
            ),
        )
    }

    private var request by mutableStateOf<Pair<UUID, String>?>(null)
    private var taken = 0

    private fun day(
        offset: Int,
        firstOffset: Long,
    ) = TripSeed.day(TripGallery.TODAY, offset, firstOffset)

    private fun show(
        harness: TripHarness,
        routes: List<TripRoute> = emptyList(),
    ) {
        compose.setContent {
            TripFrame {
                CompositionLocalProvider(LocalLeavePrompt provides { upcoming -> LeavePromptHost(upcoming, model) }) {
                    TripScreen(
                        harness.state,
                        harness.actions,
                        onBack = {},
                        initialRoutes = routes,
                        openTripDay = request,
                        onOpenTripDayTaken = {
                            taken++
                            request = null
                        },
                    )
                }
            }
        }
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /**
     * The seeded trip's London stop, then its day (iOS `openLondonDay`). During the trip the trip opens on today's stop, London, by
     * itself (F2 §2.2); before it, the overview's London card is tapped.
     */
    private fun openLondonDay(
        harness: TripHarness,
        day: String,
        duringTrip: Boolean,
    ) {
        if (duringTrip) {
            compose.onNodeWithTag("stop-agenda").assertExists()
        } else {
            val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
            compose.onNodeWithTag("trip-overview").assertExists()
            compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        }
        compose.onNodeWithTag("day-open-$day").performClick()
        compose.onNodeWithTag("trip-day").assertExists()
    }

    /** Today's Day screen asks; "Not Now" puts the card away. */
    @Test
    fun testTodaysDayAsksToKnowWhenToLeaveAndNotNowPutsItAway() {
        show(inProgress)
        openLondonDay(inProgress, day(0, TripSeed.TODAY_OFFSET), duringTrip = true)
        compose.onNodeWithTag("leave-prompt").assertIsDisplayed()
        compose.onNode(hasText("Know when to leave")).assertIsDisplayed()
        compose.onNode(hasText("Get a reminder 10 minutes before you need to set off for your next plan.")).assertIsDisplayed()
        compose.onNode(hasText("Turn On")).assertIsDisplayed()
        compose.onNode(hasText("Not Now")).assertIsDisplayed()
        compose.onNodeWithTag("leave-prompt-on").assertHeightIsAtLeast(48.dp)
        // Above Now and next: the card is the page's first row.
        compose.onNodeWithTag("day-now-next").assertExists()

        compose.onNodeWithTag("leave-prompt-dismiss").performClick()
        compose.waitForIdle()
        assertFalse(has("leave-prompt"))
        compose.onNodeWithTag("trip-day").assertExists()
        assertEquals(true, settings[AppSetting.LEAVE_PROMPT_DISMISSED])
    }

    /** Only today's page asks: a day later in the trip does not. */
    @Test
    fun testAnotherDayDoesNotAsk() {
        // Straight to the second day (its header sits below the fold of the agenda).
        val london = inProgress.lists.first { it.name == TripSeed.LONDON_NAME }
        show(inProgress, listOf(TripRoute.Day(london.id, day(1, TripSeed.TODAY_OFFSET))))
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNodeWithTag("day-page-${day(1, TripSeed.TODAY_OFFSET)}").assertExists()
        assertFalse("Tomorrow's page doesn't ask", has("leave-prompt"))
    }

    /** A trip that hasn't started doesn't ask either. */
    @Test
    fun testATripThatHasNotStartedDoesNotAsk() {
        show(notStarted)
        openLondonDay(notStarted, day(0, TripSeed.FIRST_DAY_OFFSET), duringTrip = false)
        compose.onNodeWithTag("day-page-${day(0, TripSeed.FIRST_DAY_OFFSET)}").assertExists()
        assertFalse(has("leave-prompt"))
    }

    /** The key a link or a reminder tap writes opens the trip and pushes the named day once. */
    @Test
    fun testADayLinkOpensTheDayItNames() {
        show(notStarted)
        val london = notStarted.lists.first { it.name == TripSeed.LONDON_NAME }
        compose.onNodeWithTag("trip-overview").assertExists()
        request = london.id to day(1, TripSeed.FIRST_DAY_OFFSET)
        compose.waitForIdle()
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNode(hasText("Day 2 · ", substring = true)).assertExists()
        assertEquals("Taken once", 1, taken)
        // Back is the stop (its agenda), and the day is not pushed again.
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        assertFalse(has("trip-day"))
        assertTrue(has("stop-agenda") || has("trip-overview"))
        assertEquals(1, taken)
    }

    @Test
    fun `a day link names a day of a stop on top of whatever is shown`() {
        val london = notStarted.lists.first { it.name == TripSeed.LONDON_NAME }
        // The trip is already on the stop's agenda: the Day screen goes on top of it.
        show(notStarted, listOf(TripRoute.Node(notStarted.root.id), TripRoute.Node(london.id)))
        compose.onNodeWithTag("stop-agenda").assertExists()
        request = london.id to day(2, TripSeed.FIRST_DAY_OFFSET)
        compose.waitForIdle()
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNode(hasText("Day 3 · ", substring = true)).assertExists()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
        // The same day asked again while that day is showing is not stacked.
        request = london.id to day(2, TripSeed.FIRST_DAY_OFFSET)
        compose.waitForIdle()
        compose.onNodeWithTag("trip-day").assertExists()
        request = london.id to day(2, TripSeed.FIRST_DAY_OFFSET)
        compose.waitForIdle()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
    }
}
