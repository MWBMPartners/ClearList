package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Account ▸ Back Up Unassigned Personal Lists as a tap and TalkBack meet it (iOS ViewsSettingsView.swift:199-209, :332):
 * shown signed in above Sign Out, asking first in iOS's words; Back Up to This Account backs up, Cancel doesn't. iOS's
 * recovery rows (:304-318) never show on Android (PLAN §6.3).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class AccountToolsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private fun show(state: SettingsState) =
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(state, SettingsActions(backUpUnassignedLists = { calls += "back up" }))
        }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test
    fun `Back Up Unassigned Personal Lists asks first, and backs up only when told to`() {
        show(SettingsSamples.account(ClearlistStyle.NATIVE, dark = false))
        button("Back Up Unassigned Personal Lists").performScrollTo().performClick()
        compose.onNodeWithText("Back up unassigned personal lists?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "This sends personal lists that have no known backup account to the account currently signed in. Lists already " +
                    "assigned to another account will not be uploaded.",
            ).assertIsDisplayed()
        button("Cancel").performClick()
        assertEquals(emptyList<String>(), calls)
        button("Back Up Unassigned Personal Lists").performClick()
        button("Back Up to This Account").performClick()
        assertEquals(listOf("back up"), calls)
        assertEquals(0, compose.onAllNodesWithText("Back up unassigned personal lists?").fetchSemanticsNodes().size)
    }

    @Test
    fun `signed out there's no account to back up to`() {
        show(SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false))
        assertEquals(0, compose.onAllNodesWithText("Back Up Unassigned Personal Lists").fetchSemanticsNodes().size)
    }

    @Test
    fun `iOS's recovery rows never show`() {
        show(SettingsSamples.account(ClearlistStyle.NATIVE, dark = false, pending = true))
        for (row in listOf("Older Offline Changes Need Recovery", "Recover Older Queued Changes", "Export Pending Changes")) {
            assertEquals(row, 0, compose.onAllNodesWithText(row, substring = true).fetchSemanticsNodes().size)
        }
    }
}
