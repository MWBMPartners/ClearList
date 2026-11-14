package com.mwbm.clearlist.feature.trip

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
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
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * The "Know when to leave" card (holiday plan M9a §2.6; iOS `LeavePromptCard`, ViewsLeavePromptCard.swift): its words and identifiers, its
 * two buttons, and when the page shows it (`LeavePrompt.shows` with Android's "not asked yet": Android 13 and later, never before the app
 * has asked). Turn On asks for the notification permission, then Now and next looks again.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", sdk = [35])
class LeavePromptCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = InMemoryAppSettings()
    private val prefs = InMemoryPreferenceStore()
    private val prompt = NotificationPrompt(prefs)
    private var refreshes = 0
    private var upcoming = mutableStateOf(true)

    private val nowNext =
        NowNextNotices(
            feed =
                flow {
                    refreshes++
                    emit(NowNextData())
                },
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
        )

    private val model by lazy { LeavePromptViewModel(settings, prompt, nowNext) }

    private fun showHost() {
        compose.setContent { TripFrame { LeavePromptHost(upcoming.value, model) } }
    }

    private fun tag(id: String) = compose.onAllNodesWithTag(id).fetchSemanticsNodes()

    // The card

    @Test
    fun `the card says what iOS says, with Turn On and Not Now`() {
        compose.setContent { TripFrame { LeavePromptCard(onTurnOn = {}, onNotNow = {}) } }
        compose.onNodeWithTag("leave-prompt").assertIsDisplayed()
        compose.onNode(hasText("Know when to leave")).assertIsDisplayed()
        compose.onNode(hasText("Get a reminder 10 minutes before you need to set off for your next plan.")).assertIsDisplayed()
        compose.onNodeWithTag("leave-prompt-on").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("leave-prompt-dismiss").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNode(hasText("Turn On")).assertIsDisplayed()
        compose.onNode(hasText("Not Now")).assertIsDisplayed()
    }

    @Test
    fun `the buttons call back, and Turn On is off while the question is up`() {
        var turnedOn = 0
        var notNow = 0
        val asking = mutableStateOf(false)
        compose.setContent {
            TripFrame { LeavePromptCard(onTurnOn = { turnedOn++ }, onNotNow = { notNow++ }, asking = asking.value) }
        }
        compose.onNodeWithTag("leave-prompt-on").performClick()
        compose.onNodeWithTag("leave-prompt-dismiss").performClick()
        assertEquals(1 to 1, turnedOn to notNow)
        asking.value = true
        compose.waitForIdle()
        compose.onNodeWithTag("leave-prompt-on").performClick()
        assertEquals("Not while asking", 1, turnedOn)
    }

    // The rule's inputs

    @Test
    fun `a timed plan to come is one that has not started and is open`() {
        val now = Instant.parse("2026-11-12T10:00:00Z")

        fun plan(
            minutes: Long?,
            done: Boolean = false,
            crossed: Boolean = false,
        ) = ListItem(
            name = "p",
            startAt = minutes?.let { now.plusSeconds(it * 60) },
            isChecked = done,
            crossedOutAt = if (crossed) now else null,
        )
        assertFalse(
            LeavePromptRule.hasUpcomingTimedPlan(listOf(plan(-60), plan(60, done = true), plan(100, crossed = true), plan(null)), now),
        )
        assertTrue(LeavePromptRule.hasUpcomingTimedPlan(listOf(plan(-60), plan(120)), now))
        assertFalse("A plan starting this second is now, not next", LeavePromptRule.hasUpcomingTimedPlan(listOf(plan(0)), now))
    }

    // The host

    @Test
    fun `the card asks when notifications were never asked`() {
        showHost()
        compose.onNodeWithTag("leave-prompt").assertIsDisplayed()
    }

    @Test
    fun `allowed notifications leave nothing to ask`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        showHost()
        assertTrue(tag("leave-prompt").isEmpty())
    }

    @Test
    fun `asked and refused is not not-asked`() {
        prompt.asking()
        showHost()
        assertTrue(tag("leave-prompt").isEmpty())
    }

    @Test
    fun `it shows only with a plan to come, the setting on and the card not dismissed`() {
        showHost()
        compose.onNodeWithTag("leave-prompt").assertIsDisplayed()
        upcoming.value = false
        compose.waitForIdle()
        assertTrue("No timed plan still to come", tag("leave-prompt").isEmpty())
        upcoming.value = true
        runBlocking { settings.set(AppSetting.LEAVE_REMINDERS, false) }
        compose.waitForIdle()
        assertTrue("Leave Reminders off", tag("leave-prompt").isEmpty())
        runBlocking { settings.set(AppSetting.LEAVE_REMINDERS, true) }
        compose.waitForIdle()
        compose.onNodeWithTag("leave-prompt").assertIsDisplayed()
    }

    @Test
    fun `Not Now puts the card away for good on this device`() {
        showHost()
        compose.onNodeWithTag("leave-prompt-dismiss").performClick()
        compose.waitForIdle()
        assertTrue(tag("leave-prompt").isEmpty())
        assertEquals(true, settings[AppSetting.LEAVE_PROMPT_DISMISSED])
        assertFalse("It is not a setting that moves to a new phone", AppSetting.LEAVE_PROMPT_DISMISSED.backedUp)
    }

    @Test
    fun `Turn On launches the permission and then Now and next looks again`() {
        showHost()
        compose.onNodeWithTag("leave-prompt-on").performClick()
        MainLooper.idle()
        val request = checkNotNull(shadowOf(compose.activity).lastRequestedPermission) { "the permission wasn't asked for" }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())
        assertTrue("The app has asked: it does not ask again", prompt.hasAsked)
        val before = refreshes
        // Answered yes: the permission is granted, the card goes and Now and next recomputes.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )
        }
        MainLooper.idle()
        compose.waitForIdle()
        assertTrue(tag("leave-prompt").isEmpty())
        assertTrue("Now and next looked again", refreshes > before)
    }
}
