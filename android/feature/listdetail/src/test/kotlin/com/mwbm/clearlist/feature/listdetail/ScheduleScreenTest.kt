package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Schedule & Reminders under touch and TalkBack (iOS `ListScheduleSheet`, ViewsListScheduleSheet.swift; More,
 * ViewsListDetailView.swift:1004-1011): More's entry with ✓ once set; the sheet's sections in iOS's words; Repeat's
 * menu (Off, Daily, Weekly, Monthly) and On / Day of Month as they apply; the switch read as a switch; each change
 * handed to the list as it's made; a member of a shared list sees no Recurring Reset.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ScheduleScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var list by mutableStateOf(Gallery.loml)
    private val now = Gallery.NOW

    /** The schedule's changes, applied to [list] as the view model would write them. */
    private val actions =
        ListDetailActions(
            editSchedule = { change -> list = change(list, now) },
        )

    private fun show(
        schedule: Boolean = true,
        menu: Boolean = false,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) {
                    ListDetailScreen(
                        Gallery.state(list, Gallery.lomlItems),
                        actions,
                        initialSchedule = schedule,
                        initialMenuOpen = menu,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun pick(
        row: String,
        choice: String,
    ) {
        compose
            .onNode(
                hasText(row) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList),
            ).performScrollTo()
            .performClick()
        compose.onNodeWithText(choice).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun `More offers Schedule & Reminders, which opens the sheet`() {
        show(schedule = false, menu = true)
        compose.onNodeWithText("Schedule & Reminders…").assertIsDisplayed()
        compose.onNode(hasText("Schedule & Reminders…") and hasText("On")).assertDoesNotExist()
        compose.onNodeWithText("Schedule & Reminders…").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Repeat")).assertIsDisplayed()
    }

    @Test
    fun `More shows On under Schedule & Reminders once something's set`() {
        list = list.copy(reminderEnabled = true)
        show(schedule = false, menu = true)
        compose.onNode(hasText("Schedule & Reminders…") and hasText("On")).assertIsDisplayed()
    }

    @Test
    fun `with nothing set, Repeat Off, the switch off, and where alerts are delivered`() {
        show()
        compose.onNode(hasText("Recurring Reset") and isHeading()).assertIsDisplayed()
        compose.onNode(hasText("Completion Reminder") and isHeading()).assertIsDisplayed()
        compose
            .onNode(
                hasText("Repeat") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList),
            ).assert(hasText("Off"))
        compose.onNode(hasText("Remind Me to Finish")).assertIsOff()
        compose
            .onNodeWithText(
                "Reset alerts and reminders are delivered on this device. A recurring list un-ticks its items the next time you open " +
                    "ClearList after the scheduled time.",
            ).assertIsDisplayed()
        assertTrue(!shows("Time") && !shows("Remind At"))
    }

    @Test
    fun `a weekly repeat offers its day and time, and says what a reset does`() {
        show()
        pick("Repeat", "Weekly")
        assertEquals(RecurrenceFrequency.WEEKLY, list.recurrence)
        assertEquals(now, list.lastResetAt)
        compose.onNode(hasText("On") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)).assert(hasText("Sun"))
        compose.onNodeWithText("Time").assertIsDisplayed()
        compose.onNodeWithText("20:00").assertIsDisplayed()
        compose
            .onNodeWithText("The list un-ticks everything (keeping the same items) and alerts you — perfect for weekly packing or trips.")
            .assertIsDisplayed()
        pick("On", "Mon")
        assertEquals(2, list.recurrenceWeekday)

        pick("Repeat", "Monthly")
        compose
            .onNode(
                hasText("Day of Month") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList),
            ).assert(hasText("1"))
        assertTrue(!shows("On"))
        pick("Day of Month", "28")
        assertEquals(28, list.recurrenceDay)
    }

    @Test
    fun `the completion reminder takes a time on a recurring list, a date and time otherwise, and says when it alerts`() {
        show()
        compose.onNode(hasText("Remind Me to Finish")).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(list.reminderEnabled)
        compose.onNode(hasText("Remind Me to Finish")).assertIsOn()
        compose.onNodeWithText("Remind At").assertIsDisplayed()
        // An hour from the gallery's 09:41: 10:41 on 28 Oct 2026, in London (GMT).
        compose.onNodeWithText("28 Oct 2026").assertIsDisplayed()
        compose.onNodeWithText("10:41").assertIsDisplayed()
        compose
            .onNodeWithText(
                "You'll only be alerted if items are still to collect — e.g. a nudge before you leave to check you've packed everything.",
            ).assertIsDisplayed()

        list = list.copy(recurrence = RecurrenceFrequency.DAILY, lastResetAt = now)
        compose.waitForIdle()
        // The repeating reminder takes the time the one-time one was left at (iOS `reminderDate`'s setter, F3 §7), not 17:00.
        compose.onNodeWithText("10:41").assertIsDisplayed()
        assertTrue(!shows("28 Oct 2026"))
    }

    @Test
    fun `a member of a shared list sets only the reminder, and is told why`() {
        list = list.copy(isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.EDITOR)
        show()
        assertTrue(!shows("Recurring Reset") && !shows("Repeat"))
        compose
            .onNodeWithText(
                "Reminders are delivered on this device. Only the list's owner can make a shared list repeat.",
            ).assertIsDisplayed()
    }

    @Test
    fun `Done closes the sheet`() {
        show()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertTrue(!shows("Remind Me to Finish"))
        assertEquals(Gallery.loml, list)
    }
}
