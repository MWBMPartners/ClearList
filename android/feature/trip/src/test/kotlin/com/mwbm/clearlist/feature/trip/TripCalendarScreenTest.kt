package com.mwbm.clearlist.feature.trip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.feature.analytics.ExportedFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Ports of iOS TripUITests' calendar cases (M9b T7b: `testExportToCalendarFromTheMoreMenuOpensTheShareSheet`,
 * `testExportDayOpensTheShareSheet`) and of the alerts the iOS UI tests can't reach (SwiftUI alerts carry no identifier; Android's carry
 * `ics-nothing` and `ics-failed`): the More menu's item for every role, the Day screen's button, and what a tap leads to. The file itself
 * is `TripCalendarShareTest`'s; no network.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripCalendarScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var context: Context? = null
    private val file = ExportedFile(Uri.parse("content://test.exports/exports/Spring%20tour.ics"), "text/calendar", "Spring tour.ics")

    private fun show(
        harness: TripHarness,
        routes: List<TripRoute> = emptyList(),
    ) {
        compose.setContent {
            context = LocalContext.current
            TripFrame { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
        }
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun label(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

    private fun sharedAs(role: ShareRole): TripHarness {
        val base = TripGallery.seed
        val lists = base.lists.map { if (it.parentListId == null) it.copy(isSharedRemotely = true, shareRole = role) else it }
        return TripHarness(TripSeed.Seeded(lists, base.items))
    }

    private fun startedChooser(): Intent? = shadowOf(context as Activity).nextStartedActivity

    private fun exportItem(harness: TripHarness): Boolean {
        show(harness)
        compose.onNodeWithTag("trip-more").performClick()
        return shown("trip-export-calendar")
    }

    @Test
    fun testThePersonalTripsMoreMenuOffersExport() {
        assertEquals(true, exportItem(TripHarness()))
    }

    @Test
    fun testAnEditorsMoreMenuOffersExport() {
        assertEquals(true, exportItem(sharedAs(ShareRole.EDITOR)))
        assertEquals("an editor can import a booking too", true, shown("trip-import-booking"))
    }

    @Test
    fun testAViewersMoreMenuOffersExportButNotImport() {
        assertEquals("export only reads, so every role has it", true, exportItem(sharedAs(ShareRole.VIEWER)))
        assertFalse(shown("trip-import-booking"))
    }

    @Test
    fun testTheOwnersMoreMenuOfASharedTripOffersExportAfterActivity() {
        assertEquals(true, exportItem(sharedAs(ShareRole.OWNER)))
        val tops =
            listOf("Activity", "Export to Calendar").map { text ->
                compose
                    .onNode(hasText(text))
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals("Export to Calendar comes after Activity", tops.sorted(), tops)
    }

    @Test
    fun testExportToCalendarFromTheMoreMenuOpensTheShareSheet() {
        val harness = TripHarness().apply { exportOutcome = TripCalendarShare.Outcome.File(file) }
        show(harness)
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-export-calendar").assertIsDisplayed()
        compose.onNode(hasText("Export to Calendar")).assertExists()
        compose.onNodeWithTag("trip-export-calendar").performClick()
        compose.waitForIdle()
        assertEquals(listOf<TripCalendar.Scope>(TripCalendar.Scope.Trip), harness.exports)
        val chooser = checkNotNull(startedChooser())
        val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/calendar", send.type)
        assertEquals(file.uri, IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertFalse("no alert for a file", shown("ics-nothing") || shown("ics-failed"))
    }

    @Test
    fun testNothingToExportSaysSoAndShareNothing() {
        val harness = TripHarness().apply { exportOutcome = TripCalendarShare.Outcome.Nothing }
        show(harness)
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-export-calendar").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ics-nothing", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("Nothing to Export")).assertExists()
        compose.onNode(hasText("Give plans a day first: plans in Ideas aren't exported.")).assertExists()
        assertNull("no share sheet", startedChooser())
        compose.onNode(hasText("OK")).performClick()
        compose.waitForIdle()
        assertFalse(shown("ics-nothing"))
    }

    @Test
    fun testAFileThatCouldNotBeWrittenSaysSo() {
        val harness = TripHarness().apply { exportOutcome = TripCalendarShare.Outcome.Failed }
        show(harness)
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-export-calendar").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ics-failed", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("Couldn't Export")).assertExists()
        compose.onNode(hasText("The calendar file couldn't be written.")).assertExists()
        assertNull(startedChooser())
        compose.onNode(hasText("OK")).performClick()
        compose.waitForIdle()
        assertFalse(shown("ics-failed"))
    }

    @Test
    fun testTheDayScreensToolbarExportsThatDay() {
        val harness = TripHarness().apply { exportOutcome = TripCalendarShare.Outcome.File(file) }
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        show(harness, listOf(TripRoute.Day(london.id, TripGallery.day(0))))
        compose.onNodeWithTag("trip-day").assertExists()
        // In the Day screen's More menu (`day-more`), as on iOS.
        assertEquals("More options", label("day-more"))
        compose.onNodeWithTag("day-more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-export-calendar").assertIsDisplayed()
        compose.onNode(hasText("Export Day to Calendar")).assertIsDisplayed()
        compose.onNodeWithTag("day-export-calendar").performClick()
        compose.waitForIdle()
        assertEquals(listOf<TripCalendar.Scope>(TripCalendar.Scope.Day(london.id, TripGallery.day(0))), harness.exports)
        assertNotNull(startedChooser())
        // The next day's menu exports the next day.
        compose.onNodeWithTag("day-next").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-export-calendar").performClick()
        compose.waitForIdle()
        assertEquals(TripCalendar.Scope.Day(london.id, TripGallery.day(1)), harness.exports.last())
    }

    @Test
    fun testAnArchivedTripHasNoExportButtonOnItsDay() {
        val harness = TripHarness().apply { readOnly = true }
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        show(harness, listOf(TripRoute.Day(london.id, TripGallery.day(0))))
        compose.onNodeWithTag("trip-day").assertExists()
        assertFalse("No More menu on an archived trip's day", shown("day-more"))
        assertFalse(shown("day-export-calendar"))
    }
}
