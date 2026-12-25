package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy
import com.mwbm.clearlist.core.network.inbox.InboxRule
import com.mwbm.clearlist.core.network.inbox.InboxRulesText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Smart Inbox and Learned Rules as a tap and TalkBack meet them (iOS `InboxSettingsSection`, `InboxRulesView`): iOS's rows
 * and identifiers while smart filing is on or off, the section after Payments, Learned Rules and Capture Shortcuts pushing their pages,
 * export and delete off while one runs, and the rules' buttons by state with their confirmations.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class InboxSettingsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private val actions =
        InboxSettingsActions(
            setSmartFiling = { calls += "smart:$it" },
            setLane = { calls += "lane:$it" },
            setAutoFile = { calls += "auto:$it" },
            setDigest = { calls += "digest:$it" },
            pickDigestTime = { calls += "time" },
            setUrgentAlerts = { calls += "urgent:$it" },
            setRetention = { calls += "retention:$it" },
            deleteAll = { calls += "delete" },
            withdrawConsent = { calls += "withdraw" },
        )

    private fun showSettings(state: InboxSettingsState) =
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(
                SettingsSamples.alerts(ClearlistStyle.NATIVE, dark = false),
                subpages =
                    SettingsSubpages(
                        inbox = {
                            signedIn,
                            onRules,
                            onShortcuts,
                            ->
                            if (signedIn) inboxSettingsSection(state, actions, onRules, onShortcuts) else null
                        },
                        inboxRules = { onBack -> InboxRulesPage(InboxSettingsSamples.rules, InboxRulesActions(), onBack) },
                        inboxShortcuts = { onBack -> InboxCaptureHelpPage(onBack) },
                    ),
            )
        }

    private fun tag(id: String) = compose.onNodeWithTag(id)

    private fun present(id: String) = compose.onAllNodesWithTag(id).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `smart filing on shows iOS's rows with iOS's identifiers`() {
        showSettings(InboxSettingsSamples.on)
        compose.onNode(hasText("Smart Inbox") and isHeading()).assertExists()
        for (
        id in
        listOf(
            "inbox-smart-filing",
            "inbox-lane",
            "inbox-auto-file",
            "inbox-rules-link",
            "inbox-digest",
            "inbox-digest-time",
            "inbox-urgent-alerts",
            "inbox-settings-retention",
            "inbox-settings-retention-note",
            "inbox-settings-shortcuts-link",
            "inbox-settings-delete",
            "inbox-withdraw-consent",
        )
        ) {
            assertTrue("$id is missing", present(id))
        }
        assertTrue(!present("inbox-settings-note") && !present("inbox-notify-note") && !present("inbox-settings-data-note"))
        compose.onNodeWithText("Receipts and recipes are saved in their own sections", substring = true).assertExists()
    }

    @Test
    fun `smart filing off shows only the switch, retention and the data rows`() {
        showSettings(InboxSettingsSamples.off)
        for (id in listOf(
            "inbox-smart-filing",
            "inbox-settings-retention",
            "inbox-settings-shortcuts-link",
            "inbox-settings-delete",
        )) {
            assertTrue("$id is missing", present(id))
        }
        for (id in listOf(
            "inbox-lane",
            "inbox-auto-file",
            "inbox-rules-link",
            "inbox-digest",
            "inbox-urgent-alerts",
            "inbox-withdraw-consent",
        )) {
            assertTrue("$id should be hidden", !present(id))
        }
        compose.onNodeWithText("Off by default.", substring = true).assertExists()
    }

    @Test
    fun `the digest time shows only while the digest is on`() {
        showSettings(InboxSettingsSamples.on.copy(prefs = InboxSettingsSamples.on.prefs.copy(digest = false)))
        assertTrue(present("inbox-digest") && !present("inbox-digest-time"))
    }

    @Test
    fun `a switch is off until the settings are read and while one saves`() {
        showSettings(InboxSettingsSamples.off.copy(loaded = false))
        tag("inbox-smart-filing").assertIsNotEnabled()
        assertTrue(!present("inbox-settings-retention"))
    }

    @Test
    fun `a server without Smart Inbox says so and leaves the switch off`() {
        val unavailable = InboxSettingsSamples.off.copy(settings = InboxSettingsSamples.off.settings.copy(ingestAvailable = false))
        showSettings(unavailable)
        tag("inbox-settings-note").assertExists()
        tag("inbox-smart-filing").assertIsNotEnabled()
    }

    @Test
    fun `the rows call what they say`() {
        showSettings(InboxSettingsSamples.on)
        tag("inbox-smart-filing").performScrollTo().performClick()
        tag("inbox-auto-file").performScrollTo().performClick()
        tag("inbox-digest").performScrollTo().performClick()
        tag("inbox-digest-time").performScrollTo().performClick()
        tag("inbox-urgent-alerts").performScrollTo().performClick()
        tag("inbox-settings-delete").performScrollTo().performClick()
        tag("inbox-withdraw-consent").performScrollTo().performClick()
        assertEquals(
            listOf("smart:false", "auto:true", "digest:false", "time", "urgent:false", "delete", "withdraw"),
            calls,
        )
    }

    @Test
    fun `delete is off while one runs`() {
        showSettings(InboxSettingsSamples.on.copy(dataBusy = true))
        tag("inbox-settings-delete").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `a result or failure shows under the rows in its own note`() {
        showSettings(InboxSettingsSamples.deleteFailed.copy(message = "ClearList couldn't save that. Check your connection and try again."))
        tag("inbox-settings-data-note").performScrollTo().assertIsDisplayed()
        tag("inbox-settings-note").assertExists()
        assertTrue("Download My Data is in Account now", !present("inbox-settings-export") && !present("account-download-my-data"))
    }

    @Test
    fun `Learned Rules and Capture Shortcuts push their pages`() {
        showSettings(InboxSettingsSamples.on)
        tag("inbox-rules-link").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Learned Rules") and isHeading()).assertIsDisplayed()
        tag("inbox-rules-list").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        tag("inbox-settings-shortcuts-link").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Capture Shortcuts") and isHeading()).assertIsDisplayed()
        tag("inbox-settings-shortcuts-help").assertExists()
    }

    // Learned Rules

    private val ruleCalls = mutableListOf<String>()
    private val ruleActions =
        InboxRulesActions(
            perform = { action, rule -> ruleCalls += "${action.raw}:${rule.label}" },
            edit = { rule, outcome, hint -> ruleCalls += "edit:${rule.label}:$outcome:$hint" },
            reset = { ruleCalls += "reset:${it.label}" },
            resetAll = { ruleCalls += "resetAll" },
        )

    private fun showRules(state: InboxRulesState) =
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) { InboxRulesPage(state, ruleActions, onBack = {}) }

    private fun id(rule: InboxRule) = rule.id.lowercase()

    @Test
    fun `each rule shows its state, explanation and the buttons its state offers`() {
        showRules(InboxSettingsSamples.rules)
        for (
        (rule, buttons) in
        listOf(
            InboxSettingsSamples.tesco to listOf("edit", "pause", "reset"),
            InboxSettingsSamples.youtube to listOf("use", "edit", "reset"),
            InboxSettingsSamples.boots to listOf("resume", "reset"),
            InboxSettingsSamples.trainline to listOf("use", "reset"),
        )
        ) {
            val id = id(rule)
            tag("inbox-rules-row-$id").assertExists()
            tag("inbox-rules-state-$id").assertExists()
            tag("inbox-rules-explanation-$id").assertExists()
            for (button in InboxRulesText.Action.entries) {
                assertEquals("${rule.label} $button", button.raw in buttons, present("inbox-rules-${button.raw}-$id"))
            }
        }
        compose.onNodeWithText("Receipts from Tesco").assertExists()
        compose.onNodeWithText("File in “Watch later”").assertExists()
        compose.onNodeWithText("Suggest Dismissing").assertExists()
        compose.onNodeWithText("Paused").assertExists()
        compose.onNodeWithText("Expired").assertExists()
        // Automation is on: the footer says what still waits for the person.
        compose.onNodeWithText("Rules only file things by themselves", substring = true).assertExists()
    }

    @Test
    fun `automation off says rules only suggest`() {
        showRules(InboxSettingsSamples.rules.copy(automation = false))
        compose.onNodeWithText("These rules only suggest while automatic filing is off.").assertExists()
    }

    @Test
    fun `no rules shows the empty state and no reset all`() {
        showRules(InboxSettingsSamples.empty)
        tag("inbox-rules-empty").assertExists()
        compose.onNodeWithText("No Rules Yet").assertExists()
        assertTrue(!present("inbox-rules-reset-all"))
    }

    /** V2 says what it learned above, so the server's rules are only shown once there are some. */
    @Test
    fun `filed by itself has a bin, and no empty rules card`() {
        val stopped = mutableListOf<String>()
        val state = FilingState(agreed = listOf(AgreedRow("a1", "T-Shirt from Nike", "Gym")))
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            InboxRulesPage(
                InboxSettingsSamples.empty,
                InboxRulesActions(),
                onBack = {},
                learned = filingSections(state, FilingActions(stop = { stopped += it })),
            )
        }
        tag("filing-agreed-a1").assertExists()
        compose.onNodeWithContentDescription("Ask again about T-Shirt from Nike").performScrollTo().performClick()
        assertEquals(listOf("a1"), stopped)
        assertTrue(!present("inbox-rules-empty"))
    }

    /** Receipts and recipes are saved by themselves until "Always ask" is chosen for them. */
    @Test
    fun `receipts offer only to file by itself or ask`() {
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            InboxLevelsContent(listOf(InboxAutonomy("receipt", null, canFile = true)), failed = false, { _, _ -> }, {})
        }
        compose.onNodeWithText("File by itself", useUnmergedTree = true).assertExists()
        tag("inbox-level-receipt").performClick()
        compose.onNodeWithText("Always ask").assertExists()
        compose.onNodeWithText("Suggest").assertDoesNotExist()
        compose.onNodeWithText("Not set").assertDoesNotExist()
    }

    @Test
    fun `a failure shows in the note and keeps the rules`() {
        showRules(InboxSettingsSamples.offline)
        tag("inbox-rules-note").assertExists()
        tag("inbox-rules-row-${id(InboxSettingsSamples.tesco)}").assertExists()
    }

    @Test
    fun `the buttons call their action for their rule`() {
        showRules(InboxSettingsSamples.rules)
        tag("inbox-rules-pause-${id(InboxSettingsSamples.tesco)}").performScrollTo().performClick()
        tag("inbox-rules-use-${id(InboxSettingsSamples.youtube)}").performScrollTo().performClick()
        tag("inbox-rules-resume-${id(InboxSettingsSamples.boots)}").performScrollTo().performClick()
        assertEquals(listOf("pause:Tesco", "use:youtube.com", "resume:Boots"), ruleCalls)
    }

    @Test
    fun `reset asks first and then resets that rule only`() {
        showRules(InboxSettingsSamples.rules)
        tag("inbox-rules-reset-${id(InboxSettingsSamples.tesco)}").performScrollTo().performClick()
        compose.onNodeWithText("Reset “Tesco”?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "ClearList forgets this rule and the choices it learned from. What's already filed stays.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(ruleCalls.isEmpty())
        tag("inbox-rules-reset-${id(InboxSettingsSamples.tesco)}").performScrollTo().performClick()
        compose.onNodeWithText("Reset Rule").performClick()
        assertEquals(listOf("reset:Tesco"), ruleCalls)
    }

    @Test
    fun `reset all asks first`() {
        showRules(InboxSettingsSamples.rules)
        tag("inbox-rules-reset-all").performScrollTo().performClick()
        compose.onNodeWithText("Reset All Rules?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(ruleCalls.isEmpty())
        tag("inbox-rules-reset-all").performScrollTo().performClick()
        compose
            .onNode(
                hasText("Reset All Rules") and
                    androidx.compose.ui.test
                        .hasClickAction() and !hasTestTag("inbox-rules-reset-all"),
            ).performClick()
        assertEquals(listOf("resetAll"), ruleCalls)
    }

    @Test
    fun `editing a link rule offers the list name and sends the outcome and the name`() {
        showRules(InboxSettingsSamples.rules)
        tag("inbox-rules-edit-${id(InboxSettingsSamples.youtube)}").performScrollTo().performClick()
        compose.onNodeWithText("Edit Rule").assertIsDisplayed()
        tag("inbox-rules-edit-list").assertExists()
        tag("inbox-rules-edit-list").performTextReplacement("Later")
        tag("inbox-rules-edit-save").performClick()
        assertEquals(listOf("edit:youtube.com:file:Later"), ruleCalls)
    }

    @Test
    fun `editing a receipt rule has no list name and dismissing sends none`() {
        showRules(InboxSettingsSamples.rules)
        tag("inbox-rules-edit-${id(InboxSettingsSamples.tesco)}").performScrollTo().performClick()
        assertTrue(!present("inbox-rules-edit-list"))
        compose.onNode(hasText("Suggest Dismissing") and hasAnyAncestor(hasTestTag("inbox-rules-edit-outcome"))).performClick()
        tag("inbox-rules-edit-save").performClick()
        assertEquals(listOf("edit:Tesco:dismiss:null"), ruleCalls)
        tag("inbox-rules-edit-${id(InboxSettingsSamples.tesco)}").performScrollTo().performClick()
        tag("inbox-rules-edit-cancel").performClick()
        assertEquals(1, ruleCalls.size)
    }

    @Test
    fun `buttons are off while the page works`() {
        showRules(InboxSettingsSamples.rules.copy(working = true))
        tag("inbox-rules-pause-${id(InboxSettingsSamples.tesco)}").performScrollTo().assertIsNotEnabled()
        tag("inbox-rules-reset-all").assertIsNotEnabled()
    }
}
