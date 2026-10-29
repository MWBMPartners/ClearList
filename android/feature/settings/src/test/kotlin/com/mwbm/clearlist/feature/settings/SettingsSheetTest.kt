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
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings' rows as TalkBack and a tap meet them: iOS's identifiers as test tags (inventory §6), each control's role and
 * state, and what each one asks for. The sheet is drawn in place, over the test's Activity.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SettingsSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions =
        SettingsActions(
            setStyle = { calls += "style ${it.raw}" },
            setColorScheme = { calls += "scheme ${it.raw}" },
            setDefaultAccent = { calls += "accent $it" },
            setCurrency = { calls += "currency $it" },
            setSwitch = { setting, on -> calls += "${setting.key} $on" },
            setDefaultListType = { calls += "type ${it.raw}" },
            editName = { calls += "name $it" },
            saveName = { calls += "save" },
            signOut = { calls += "sign out" },
            signIn = { calls += "sign in" },
            shareApp = { calls += "share" },
            getApp = { calls += "get" },
            sendFeedback = { calls += "feedback" },
        )

    private var state by mutableStateOf(SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false))
    private var dismissed = 0

    private fun show(initial: SettingsState = state) {
        state = initial
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) { SettingsFrame(state, actions, onDismiss = { dismissed++ }) }
    }

    private fun switch(title: String) =
        compose.onNode(
            hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        )

    @Test
    fun `the five style swatches carry iOS's identifiers, read as the style and its summary, and choose it`() {
        show(state.copy(style = AppStyle.LEDGER))
        val summaries =
            mapOf(
                AppStyle.NATIVE to "Native: Familiar iOS lists",
                AppStyle.LEDGER to "Ledger: Black and white, editorial",
                AppStyle.TINT to "Tint: Every list in its own colour",
                AppStyle.SOFT to "Soft: Warm, rounded cards",
                AppStyle.COMPACT to "Compact: Dense, more on screen",
            )
        for ((style, label) in summaries) {
            val swatch = compose.onNodeWithTag("style-${style.raw}")
            swatch.assertContentDescriptionEquals(label)
            if (style == AppStyle.LEDGER) swatch.assertIsSelected() else swatch.assertIsNotSelected()
        }
        compose.onNodeWithTag("style-compact").performClick()
        assertEquals(listOf("style compact"), calls)
        // The chosen style's summary under the picker.
        compose.onNodeWithText("Black and white, editorial").assertIsDisplayed()
    }

    @Test
    fun `section titles are headings, in iOS's order, and Done closes the sheet`() {
        show()
        for (title in listOf("Account", "Appearance", "Shopping", "Features", "AI & Automation", "Travel", "Lists", "About")) {
            compose.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        }
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `every switch reads as one, with its state, and writes its own setting`() {
        show(state.copy(switches = state.switches + (AiSettings.MASTER to true)))
        val rows =
            listOf(
                "Shake to Suggest" to AppSetting.SHAKE_ENABLED,
                "Keep Screen On" to AppSetting.KEEP_SCREEN_ON,
                "Enable AI & Automation" to AppSetting.AI_ENABLED,
                "Add Items via Assistant & Shortcuts" to AppSetting.AI_ADDING_ITEMS,
                "Read Lists" to AppSetting.AI_READING_LISTS,
                "Read Spending & Analytics" to AppSetting.AI_READING_SPENDING,
                "Create New Lists" to AppSetting.AI_CREATING_LISTS,
                "Check Off Items" to AppSetting.AI_CHECKING_OFF,
                "Calendar Scanning" to AppSetting.TRAVEL_DETECTION_ENABLED,
                "Smart Quantity Suggestions" to AppSetting.SMART_SUGGESTIONS,
            )
        for ((title, setting) in rows) {
            val row = switch(title).performScrollTo()
            row.assertIsOn()
            row.performClick()
            assertEquals("${setting.key} false", calls.last())
        }
        // iOS's identifier, off by default.
        val photos = compose.onNodeWithTag(AUTO_DETECT_RECEIPTS_TAG).performScrollTo()
        photos.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        photos.assertIsOff()
        photos.performClick()
        assertEquals("clearlist.autoDetectReceipts true", calls.last())
    }

    @Test
    fun `AI & Automation's five switches and footer follow its master switch`() {
        show()
        compose.onNodeWithText("Read Lists").assertDoesNotExist()
        compose
            .onNodeWithText("Enable to allow Google Assistant, shortcuts, and AI apps to interact with your lists and data.")
            .performScrollTo()
            .assertIsDisplayed()
        state = state.copy(switches = state.switches + (AiSettings.MASTER to true))
        compose.onNodeWithText("Read Lists").performScrollTo().assertIsDisplayed()
        compose
            .onNodeWithText(
                "Controls what Google Assistant, shortcuts, and other AI apps can access. All features are opt-in.",
            ).assertExists()
    }

    @Test
    fun `Light & Dark is a group of three choices, the stored one selected`() {
        show(state.copy(colorScheme = AppColorScheme.SYSTEM))
        compose.onNodeWithContentDescription("Light & Dark").assertExists()
        compose.onNodeWithText("System").assertIsSelected()
        compose.onNodeWithText("Dark").assertIsNotSelected().performClick()
        assertEquals(listOf("scheme dark"), calls)
    }

    @Test
    fun `Default Accent Color offers Auto and the ten presets by name`() {
        show()
        compose.onNodeWithContentDescription("Auto").assertIsSelected()
        compose.onNodeWithContentDescription("Coral").assertIsNotSelected().performClick()
        assertEquals(listOf("accent #FF6B6B"), calls)
        state = state.copy(defaultAccentHex = "#FF6B6B")
        compose.onNodeWithContentDescription("Coral").assertIsSelected()
        compose.onNodeWithContentDescription("Auto").performClick()
        assertEquals("accent ", calls.last())
    }

    @Test
    fun `Default List Type shows the stored type and offers all five`() {
        show(state.copy(defaultListType = ListType.PACKING))
        val picker = compose.onNode(hasContentDescription("Default List Type")).performScrollTo()
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Packing"))
        picker.performClick()
        for (name in listOf("Grocery / Shopping", "To-Do", "Gift Ideas", "General")) compose.onNodeWithText(name).assertExists()
        compose.onNodeWithText("Gift Ideas").performClick()
        assertEquals(listOf("type gift"), calls)
    }

    @Test
    fun `Currency shows the stored one and pushes the picker, where choosing one saves it and comes back`() {
        show(state.copy(currencyCode = "EUR"))
        compose.onNodeWithText("€ EUR").assertIsDisplayed()
        compose.onNodeWithText("Currency").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Currency") and isHeading()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertIsSelected()
        compose.onNodeWithContentDescription("British Pound, GBP").assertIsNotSelected()
        compose.onNodeWithText("Changes how amounts are shown. Amounts aren't converted.").assertExists()
        compose.onNodeWithContentDescription("British Pound, GBP").performClick()
        compose.waitForIdle()
        assertEquals(listOf("currency GBP"), calls)
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `the Currency picker searches names and codes, and says when nothing matches`() {
        show()
        compose.onNodeWithText("Currency").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CURRENCY_SEARCH_TAG).performTextInput("yen")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Japanese Yen, JPY").assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertDoesNotExist()
        compose.onNodeWithText("All Currencies").assertDoesNotExist()
        compose.onNodeWithTag(CURRENCY_SEARCH_TAG).performTextReplacement("zzz")
        compose.waitForIdle()
        compose.onNodeWithText("No Results for “zzz”").assertIsDisplayed()
        compose.onNodeWithText("Check the spelling or try a new search.").assertIsDisplayed()
        // iOS 26 hides the bar while searching; the field's clear button empties it, and Close ends the search.
        compose.onNode(hasText("Currency") and isHeading()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear text").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("All Currencies").assertExists()
        compose.onNodeWithTag(CURRENCY_SEARCH_TAG).performTextInput("euro")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Currency") and isHeading()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertExists()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        assertTrue(calls.none { it.startsWith("currency") })
    }

    @Test
    fun `Back ends a search before it leaves the Currency picker`() {
        show()
        compose.onNodeWithText("Currency").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CURRENCY_SEARCH_TAG).performTextInput("yen")
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Currency") and isHeading()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `Back leaves the Currency picker before it closes Settings`() {
        show()
        compose.onNodeWithText("Currency").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
        assertEquals(0, dismissed)
        // And the picker's own back button.
        compose.onNodeWithText("Currency").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `signed out, Account explains signing in and Sign In opens the sign-in sheet`() {
        show()
        compose.onNodeWithText("Sign in to use AI receipt scanning, cloud backup, and shared lists.").assertIsDisplayed()
        compose.onNodeWithText("Sign Out").assertDoesNotExist()
        compose.onNodeWithText("Display name").assertDoesNotExist()
        compose.onNodeWithText("Sign In").performClick()
        assertEquals(listOf("sign in"), calls)
    }

    @Test
    fun `signed in, the name saves only once changed, and Sign Out asks first`() {
        show(SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false))
        compose.onNodeWithText("Signed in").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Display name").performTextReplacement("Sam Jones")
        assertEquals("name Sam Jones", calls.last())
        state = state.copy(account = state.account.copy(nameDraft = "Sam Jones"))
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals("save", calls.last())
        state = state.copy(account = state.account.copy(nameSaved = true, savedName = "Sam Jones"))
        compose.onNodeWithContentDescription("Saved").assertIsDisplayed()
        compose.onNodeWithText("Save").assertDoesNotExist()

        compose.onNodeWithText("Sign Out").performScrollTo().performClick()
        compose.onNodeWithText("Sign out of collaboration?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Shared lists will be hidden and offline changes kept for this account. Your personal lists, receipts, and history " +
                    "belong to this device, and will remain available.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue("sign out" !in calls)
        compose.onNodeWithText("Sign Out").performClick()
        compose.onAllNodesWithText("Sign Out")[1].performClick()
        assertEquals("sign out", calls.last())
    }

    @Test
    fun `a failure shows in red under the name, and a pending deletion turns Sign Out off`() {
        val signedIn = SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false)
        show(signedIn.copy(account = signedIn.account.copy(error = "The network connection was lost.", signOutBlocked = true)))
        compose.onNodeWithText("The network connection was lost.").assertIsDisplayed()
        compose.onNodeWithText("Sign Out").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `Scan Calendar Now shows, but off, as iOS shows it without calendar access`() {
        show()
        compose.onNodeWithText("Scan Calendar Now").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `About shows the version and hands Share, Get and Feedback to other apps`() {
        show()
        compose.onNodeWithText("1.0 (1)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share ClearList").performScrollTo().performClick()
        compose.onNodeWithText("Get ClearList").performScrollTo().performClick()
        compose.onNodeWithText("Send Feedback").performScrollTo().performClick()
        assertEquals(listOf("share", "get", "feedback"), calls)
    }
}
