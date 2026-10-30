package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CalendarEvent
import com.mwbm.clearlist.core.data.FakeCalendarEvents
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.DetectedTripDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.ListType
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * Travel detection on the app's Hilt graph (M12j), with the calendar faked ([com.mwbm.clearlist.di.TestCalendarModule])
 * and Android's READ_CALENDAR prompt answered on Robolectric: turning Calendar Scanning on asks for the calendar as iOS
 * does; Scan Calendar Now keeps the new trip and says how many; Home's card offers it, and Create Packing List makes and
 * opens the list. Home also scans as it shows. The calendar provider itself is checked on the emulator (STATUS M12j).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class TravelFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var trips: DetectedTripDao

    @Inject lateinit var calendar: FakeCalendarEvents

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** A flight a fortnight away, as the calendar has it. */
    private val flight =
        Instant.now().truncatedTo(ChronoUnit.HOURS).plus(14, ChronoUnit.DAYS).let { start ->
            CalendarEvent("7", "Flight to Lisbon", null, null, start, start.plus(4, ChronoUnit.DAYS), false)
        }

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
        }
        calendar.events += flight
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun calendarSwitch() =
        compose.onNode(hasText("Calendar Scanning") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

    @Test
    fun `turning Calendar Scanning on asks for the calendar, Scan Calendar Now finds the trip, and Home makes its packing list`() {
        launch()
        assertTrue(runBlocking { trips.all() }.isEmpty())
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { heading("Settings") }
        val scan = compose.onNode(hasText("Scan Calendar Now") and hasClickAction())
        scan.performScrollTo().assertIsNotEnabled()

        // On by default, so it's turned off and on again, as on iOS, which asks only when it's turned on.
        calendarSwitch().performScrollTo().performClick()
        waitFor { !settings[AppSetting.TRAVEL_DETECTION_ENABLED] }
        calendarSwitch().performClick()
        waitFor { settings[AppSetting.TRAVEL_DETECTION_ENABLED] }
        scenario!!.onActivity { activity ->
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission) { "the calendar wasn't asked for" }
            assertEquals(listOf(Manifest.permission.READ_CALENDAR), request.requestedPermissions.toList())
            shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)
            calendar.access = true
            @Suppress("DEPRECATION")
            activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()

        scan.performScrollTo().assertIsEnabled().performClick()
        waitFor { shows("Calendar Scan Complete") }
        compose.onNodeWithText("Found 1 new upcoming trip.").assertExists()
        val trip = runBlocking { trips.all() }.single().toDomain()
        assertEquals("Lisbon", trip.destination)
        assertEquals("7", trip.calendarEventId)
        compose.onNodeWithText("OK").performClick()
        waitFor { !shows("Calendar Scan Complete") }

        // Home's card, and its packing list.
        compose.onNodeWithText("Done").performClick()
        waitFor { shows("Trip to Lisbon detected!") }
        compose.onNodeWithText("Create Packing List").performClick()
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        val packing = runBlocking { lists.allLists() }.map { it.toDomain() }.single { it.name == "Trip to Lisbon" }
        assertEquals(ListType.PACKING, packing.listType)
        assertEquals(packing.id, runBlocking { trips.all() }.single().convertedListID)
    }

    @Test
    fun `Home scans the calendar as it shows, once per event`() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)
        calendar.access = true
        launch()
        waitFor { shows("Trip to Lisbon detected!") }
        assertEquals(1, calendar.windows.size)
        assertEquals(listOf("7"), runBlocking { trips.all() }.map { it.calendarEventID })

        // Dismissed, the next scan as Home shows again doesn't bring it back.
        compose.onNodeWithContentDescription("Dismiss trip suggestion").performClick()
        waitFor { !shows("Trip to Lisbon detected!") }
        scenario!!.recreate()
        waitFor { calendar.windows.size >= 2 }
        assertTrue(!shows("Trip to Lisbon detected!"))
        assertEquals(1, runBlocking { trips.all() }.size)
    }
}
