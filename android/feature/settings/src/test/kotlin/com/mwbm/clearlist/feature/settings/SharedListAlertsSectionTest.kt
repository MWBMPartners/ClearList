package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.platform.NotificationAccess
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Shared List Alerts (iOS `ListAlertsSection`, ViewsComponentsListAlertsSection.swift) under touch and
 * TalkBack: shown only signed in, its header a heading, "Turn On Notifications" or "… in Settings" as notifications
 * stand, the two switches read as switches and off until the account's choices are read, and why in red.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SharedListAlertsSectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions =
        SettingsActions(
            setItemsGiven = { calls += "given $it" },
            setItemsCollected = { calls += "collected $it" },
            turnOnNotifications = { calls += "turn on" },
        )

    private val loaded = AlertRows(isShown = true, prefs = ListAlertPrefs(itemsGiven = true, itemsCollected = false), loaded = true)
    private var state by mutableStateOf(SettingsSamples.alerts(ClearlistStyle.NATIVE, dark = false))
    private var access by mutableStateOf(NotificationAccess.ALLOWED)

    private fun show(rows: AlertRows) {
        state = SettingsSamples.alerts(ClearlistStyle.NATIVE, dark = false, rows)
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) { SettingsFrame(state, actions, notificationAccess = access) }
    }

    private fun switch(title: String) =
        compose.onNode(
            hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        )

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `signed out there's no section, and signed in it follows Account with iOS's words`() {
        show(AlertRows())
        assertTrue(!shows("Shared List Alerts"))
        state = state.copy(alerts = loaded)
        compose.onNode(hasText("Shared List Alerts") and isHeading()).assertIsDisplayed()
        compose
            .onNodeWithText(
                "Grouped, never one per item: “James collected 5 items” once they stop for a minute or so, or “…Everything's done” " +
                    "when the list is finished.",
            ).performScrollTo()
            .assertIsDisplayed()
        // Allowed already: nothing to turn on.
        assertTrue(!shows("Turn On Notifications") && !shows("Turn On Notifications in Settings"))
    }

    @Test
    fun `the switches read as switches with the account's choices and change them`() {
        show(loaded)
        switch("Items Given to Me")
            .assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .performClick()
        switch("Items Others Collect")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        assertEquals(listOf("given false", "collected true"), calls)
    }

    @Test
    fun `until the choices are read the switches are off, and a failed read or save says why in red`() {
        show(AlertRows(isShown = true))
        switch("Items Given to Me").assertIsNotEnabled().performClick()
        switch("Items Others Collect").assertIsNotEnabled()
        assertTrue(calls.isEmpty())
        state = state.copy(alerts = AlertRows(isShown = true, loadFailed = true))
        compose.onNodeWithText("Alert settings aren't available right now.").assertIsDisplayed()
        state = state.copy(alerts = loaded.copy(saveFailed = true))
        compose.onNodeWithText("Couldn't save that. Check your connection and try again.").assertIsDisplayed()
        assertTrue(!shows("Alert settings aren't available right now."))
    }

    @Test
    fun `notifications not asked for offer Turn On Notifications, and refused ones Android's settings`() {
        access = NotificationAccess.NOT_ASKED
        show(loaded)
        compose
            .onNode(hasText("Turn On Notifications") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        access = NotificationAccess.REFUSED
        compose.onNodeWithText("Turn On Notifications in Settings").performClick()
        assertEquals(listOf("turn on", "turn on"), calls)
        access = NotificationAccess.ALLOWED
        compose.waitForIdle()
        assertTrue(!shows("Turn On Notifications in Settings"))
    }
}
