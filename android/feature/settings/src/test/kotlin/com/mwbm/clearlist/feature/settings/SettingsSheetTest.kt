package com.mwbm.clearlist.feature.settings

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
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
            setCrossOutGesture = { calls += "cross out ${it.raw}" },
            editName = { calls += "name $it" },
            saveName = { calls += "save" },
            signOut = { calls += "sign out" },
            signIn = { calls += "sign in" },
            shareApp = { calls += "share" },
            sendFeedback = { calls += "feedback" },
            resetRoute = { calls += "reset $it" },
            clearHistory = { calls += "clear history" },
            exportSpending = { calls += "export spending" },
            exportLists = { calls += "export lists" },
            editKey = { calls += "key $it" },
            saveKey = { calls += "save key" },
            clearKey = { calls += "clear key" },
            openLink = { calls += "link $it" },
            scanCalendar = { calls += "scan calendar" },
            openAppSettings = { calls += "app settings" },
            dismissTravelScan = {
                calls += "scan seen"
                state = state.copy(travelScanFound = null)
            },
        )

    private var state by mutableStateOf(SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false))
    private var dismissed = 0

    private var view: View? = null

    /** Whether the calendar can be read (iOS `hasCalendarAccess`). */
    private var calendarAccess by mutableStateOf(false)

    /** Notifications are refused for Clearlist (iOS `notificationsRefused`, the footnote under Leave Reminders). */
    private var leaveRefused by mutableStateOf(false)

    private fun show(initial: SettingsState = state) {
        state = initial
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            view = LocalView.current
            SettingsFrame(
                state,
                actions,
                onDismiss = { dismissed++ },
                calendarAccess = calendarAccess,
                leaveRemindersRefused = leaveRefused,
            )
        }
    }

    /** What the screen's view last played (Robolectric records it). */
    private fun lastHaptic(): Int = shadowOf(checkNotNull(view)).lastHapticFeedbackPerformed()

    /** Runs the row's TalkBack action [label] (a swipe's button, as the actions menu offers it). */
    private fun customAction(
        row: SemanticsNodeInteraction,
        label: String,
    ) {
        val actions = row.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.single { it.label == label }.action() }
        compose.waitForIdle()
    }

    private fun switch(title: String) =
        compose.onNode(
            hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        )

    /**
     * Holiday plan M9a §2.6 (ViewsSettingsView.swift:764-770): Settings ▸ Travel ▸ Leave Reminders, a switch tagged
     * `settings-leave-reminders`, on by default; the footnote `settings-leave-reminders-off` shows only while it is on and notifications
     * are refused.
     */
    @Test
    fun testLeaveRemindersToggleInSettings() {
        show()
        val toggle = compose.onNodeWithTag("settings-leave-reminders").performScrollTo()
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("Leave Reminders").assertExists()
        assertEquals(0, compose.onAllNodesWithTag("settings-leave-reminders-off").fetchSemanticsNodes().size)
        toggle.performClick()
        assertEquals("clearlist.trip.leaveReminders false", calls.last())
    }

    @Test
    fun `the Leave Reminders footnote shows only while it is on and notifications are refused`() {
        leaveRefused = true
        show()
        compose.onNodeWithTag("settings-leave-reminders").performScrollTo()
        compose.onNodeWithTag("settings-leave-reminders-off").assertExists()
        compose.onNodeWithText("Turn on notifications for ClearList in Settings to get them.").assertExists()
        // Off, there is nothing to get: the footnote goes.
        state = state.copy(switches = state.switches + (AppSetting.LEAVE_REMINDERS to false))
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("settings-leave-reminders-off").fetchSemanticsNodes().size)
    }

    @Test
    fun `the five style swatches carry iOS's identifiers, read as the style and its summary, and choose it`() {
        show(state.copy(style = AppStyle.LEDGER))
        val summaries =
            mapOf(
                AppStyle.NATIVE to "Native: Clean, familiar lists",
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
        val titles =
            listOf(
                "Account",
                "Appearance",
                "Lists",
                "Shopping",
                "Learned Shopping Routes",
                "Travel",
                "Features",
                "AI & Automation",
                "Data",
                "About",
            )
        for (title in titles) {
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
        // iOS's Find Receipts in Photos is iPhone-only (owner decision): Android has no such row.
        compose.onNodeWithText("Find Receipts in Photos").assertDoesNotExist()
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
        compose.onNode(hasContentDescription("Default List Type")).performScrollTo()
        compose.onNodeWithText("System").assertIsSelected()
        compose.onNodeWithText("Dark").assertIsNotSelected().performClick()
        assertEquals(listOf("scheme dark"), calls)
    }

    @Test
    fun `Default Accent Colour offers Auto and the ten presets by name`() {
        show()
        compose.onNode(hasContentDescription("Default List Type")).performScrollTo()
        compose.onNodeWithContentDescription("Auto").assertIsSelected()
        compose.onNodeWithContentDescription("Coral").assertIsNotSelected().performClick()
        assertEquals(listOf("accent #FF6B6B"), calls)
        state = state.copy(defaultAccentHex = "#FF6B6B")
        compose.onNodeWithContentDescription("Coral").assertIsSelected()
        compose.onNodeWithContentDescription("Auto").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("accent ", calls.last())
    }

    /** The row's scroll view reaches past its edges, so the circles at either end keep their whole 48 dp to touch. */
    @Test
    fun `Auto and the last colour take a touch just outside their circle`() {
        show(state.copy(defaultAccentHex = "#FF6B6B"))
        compose.onNode(hasContentDescription("Default List Type")).performScrollTo()
        val auto = compose.onNodeWithContentDescription("Auto")
        // Compose's 48 dp reaches 9 past each 30 dp circle.
        auto.performTouchInput { click(Offset(-8.dp.toPx(), centerY)) }
        assertEquals("accent ", calls.last())

        val last = AccentColors.presets.last()
        compose
            // The accent row alone scrolls sideways; the sheet's own column (which also holds Auto) scrolls up and down.
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                    hasAnyDescendant(hasContentDescription("Auto")),
            ).performSemanticsAction(SemanticsActions.ScrollBy) { it(10_000f, 0f) }
        compose.onNodeWithContentDescription(last.label).performTouchInput { click(Offset(width + 8.dp.toPx(), centerY)) }
        assertEquals("accent ${last.hex}", calls.last())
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

    /** Port of iOS `CrossOutUITests.testSettingsOffersTheCrossOutGesture` (picker `cross-out-gesture`, ViewsSettingsView.swift:769). */
    @Test
    fun testSettingsOffersTheCrossOutGesture() {
        show(state.copy(crossOutGesture = CrossOutGesture.DOUBLE_TAP))
        val picker = compose.onNodeWithTag("cross-out-gesture").performScrollTo()
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Cross Out With")))
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Double Tap"))
        compose
            .onNodeWithText(
                "Crossing out keeps an item on the list, struck through, without collecting it. " +
                    "With Double Tap, opening an item waits a moment for a second tap.",
            ).assertExists()
        // The trip settings' paragraphs are Travel's footer now, after its calendar line (ViewsSettingsView.swift:775-781).
        compose
            .onNodeWithText(
                "Scans your calendar for upcoming flights, hotels, and travel events to suggest smart packing lists.\n\n" +
                    "When a plan moves or runs longer, later plans that day move with it if they'd overlap.\n\n" +
                    "The travel time between two plans with places is for the default travel mode unless you change it for that gap.\n\n" +
                    "During a trip, Leave Reminders tell you 10 minutes before you need to set off for your next plan.",
            ).assertExists()
        // Holiday plan M6: Default Travel Mode, a picker tagged `settings-travel-mode` (ViewsSettingsView.swift:759-763), Walk by default.
        compose.onNodeWithTag("settings-travel-mode").performScrollTo().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Walk"),
        )
        // Holiday plan M5: Shift Later Plans, a switch tagged `settings-shift-later` (ViewsSettingsView.swift:756-758), on by default.
        compose.onNodeWithTag("settings-shift-later").assertExists().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On),
        )
        // The page is taller by a calendar line or two than it was: bring the picker back before tapping it.
        picker.performScrollTo().performClick()
        compose.onNodeWithText("Double Tap").assertExists()
        compose.onNodeWithText("Long-Press Menu").performClick()
        assertEquals(listOf("cross out longPress"), calls)
        state = state.copy(crossOutGesture = CrossOutGesture.LONG_PRESS)
        compose
            .onNodeWithTag(
                "cross-out-gesture",
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Long-Press Menu"))
    }

    @Test
    fun `Currency shows the stored one and pushes the picker, where choosing one saves it and comes back`() {
        show(state.copy(currencyCode = "EUR"))
        compose.onNodeWithText("€ EUR").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Currency").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Currency") and isHeading()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertIsSelected()
        compose.onNodeWithContentDescription("British Pound, GBP").assertIsNotSelected()
        compose.onNodeWithText("Changes how amounts are shown. Amounts aren't converted.").assertExists()
        compose.onNodeWithContentDescription("British Pound, GBP").performClick()
        compose.waitForIdle()
        assertEquals(listOf("currency GBP"), calls)
        compose.onNode(hasText("Settings") and isHeading()).assertExists()
    }

    @Test
    fun `the Currency picker searches names and codes, and says when nothing matches`() {
        show()
        compose.onNodeWithText("Currency").performScrollTo().performClick()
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
        compose.onNodeWithText("Currency").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CURRENCY_SEARCH_TAG).performTextInput("yen")
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Currency") and isHeading()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Euro, EUR").assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertExists()
    }

    @Test
    fun `Back leaves the Currency picker before it closes Settings`() {
        show()
        compose.onNodeWithText("Currency").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertExists()
        assertEquals(0, dismissed)
        // And the picker's own back button.
        compose.onNodeWithText("Currency").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertExists()
    }

    @Test
    fun `signed out, Account explains signing in and Sign In opens the sign-in sheet`() {
        show()
        compose.onNodeWithText("Sign in to use AI receipt scanning, cloud backup, and shared lists.").assertIsDisplayed()
        compose.onNodeWithText("Sign Out").assertDoesNotExist()
        compose.onNodeWithText("Display name").assertDoesNotExist()
        compose.onNodeWithText("Sign In…").performClick()
        assertEquals(listOf("sign in"), calls)
    }

    @Test
    fun `signed in, the name saves only once changed, and Sign Out asks first`() {
        show(SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false))
        compose.onNodeWithText("Signed In").assertIsDisplayed()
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
        compose.onNodeWithText("Sign Out of Your ClearList Account?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Shared lists will be hidden and offline changes kept for this account. Your personal lists, receipts, and history " +
                    "belong to this device, and will remain available.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue("sign out" !in calls)
        // The row asks first; the question's button, of the same name, signs out.
        compose.onNodeWithText("Sign Out").performClick()
        compose.onNode(hasText("Sign Out") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals("sign out", calls.last())
    }

    @Test
    fun `a failure shows in red under the name, and a pending deletion turns Sign Out off`() {
        val signedIn = SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false)
        show(signedIn.copy(account = signedIn.account.copy(error = "The network connection was lost.", deletionPending = true)))
        compose.onNodeWithText("The network connection was lost.").assertIsDisplayed()
        compose.onNodeWithText("Sign Out").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `Scan Calendar Now shows, but off, as iOS shows it without calendar access`() {
        show()
        compose.onNodeWithText("Scan Calendar Now").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `Calendar Scanning on without calendar access says what to do and opens Settings`() {
        show()
        compose.onNodeWithText("Turn on Calendars for ClearList in Settings to scan.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open Settings").performScrollTo().performClick()
        assertEquals(listOf("app settings"), calls)
        calendarAccess = true
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Turn on Calendars for ClearList in Settings to scan.").fetchSemanticsNodes().size)
        calendarAccess = false
        state = state.copy(switches = state.switches + (AppSetting.TRAVEL_DETECTION_ENABLED to false))
        compose.waitForIdle()
        assertEquals("Scanning off: nothing to explain", 0, compose.onAllNodesWithText("Open Settings").fetchSemanticsNodes().size)
    }

    @Test
    fun `About shows the version and hands Share, Feedback and the privacy policy to other apps`() {
        show()
        compose.onNodeWithText("1.0 (1)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share ClearList").performScrollTo().performClick()
        // Share ClearList's link is the only way to the app: the duplicate "Get ClearList" row is gone (owner, Dec 2026).
        compose.onNodeWithText("Get ClearList").assertDoesNotExist()
        compose.onNodeWithText("Send Feedback…").performScrollTo().performClick()
        // Android only (Play's User Data policy wants the policy linked in the app): the website's /privacy.
        compose
            .onNodeWithTag(PRIVACY_POLICY_TAG)
            .performScrollTo()
            .assertTextEquals("Privacy Policy")
            .performClick()
        assertEquals(listOf("share", "feedback", "link https://clearl1st.mwbm.io/privacy"), calls)
    }
    // Learned Shopping Routes and Data (ViewsSettingsView.swift:478-549, :807-861)

    @Test
    fun `with no learned route, the hint shows and no footer`() {
        show()
        compose
            .onNodeWithText(
                "Shop a list 3+ times and ClearList will learn your route through the store.",
            ).performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Swipe to reset one", substring = true).assertDoesNotExist()
    }

    @Test
    fun `each learned route reads as one row with its shops and confidence, and Reset asks before it forgets`() {
        show(SettingsSamples.withData(ClearlistStyle.NATIVE, dark = false))
        compose.onNodeWithText("Shop a list 3+ times", substring = true).assertDoesNotExist()
        compose
            .onNodeWithText("Each route is learned per list from the order you check items off. Swipe to reset one and start fresh.")
            .performScrollTo()
            .assertIsDisplayed()
        val tesco = compose.onNodeWithTag(routeTag("tesco")).performScrollTo()
        tesco.assert(hasText("Tesco") and hasText("8 shops learned") and hasText("92%"))
        compose.onNodeWithTag(routeTag("sainsbury's")).assert(hasText("Sainsbury's") and hasText("4 shops learned") and hasText("67%"))
        compose.onNodeWithTag(routeTag("corner shop")).assert(hasText("Corner Shop") and hasText("45%"))

        // TalkBack offers the swipe's Reset as the row's action; Cancel leaves the route.
        customAction(tesco, "Reset")
        compose.onNodeWithText("Reset Learned Route?").assertIsDisplayed()
        compose.onNodeWithText("This will delete all learned route data for Tesco. This can't be undone.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reset Learned Route?").assertDoesNotExist()
        assertTrue(calls.none { it.startsWith("reset") })

        customAction(compose.onNodeWithTag(routeTag("sainsbury's")), "Reset")
        compose.onNodeWithText("This will delete all learned route data for Sainsbury's. This can't be undone.").assertIsDisplayed()
        compose.onNode(hasText("Reset") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("reset sainsbury's"), calls)
        compose.onNodeWithText("Reset Learned Route?").assertDoesNotExist()
    }

    @Test
    fun `a single shop reads in the singular, as iOS writes it`() {
        show(state.copy(data = DataRows(routes = listOf(LearnedRoutes.Row("aldi", "Aldi", 1, 100, LearnedRoutes.Badge.GREEN)))))
        compose.onNodeWithText("1 shop learned").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `swiping a route reveals Reset, which asks first, and a full swipe doesn't reset`() {
        show(SettingsSamples.withData(ClearlistStyle.NATIVE, dark = false))
        val tesco = compose.onNodeWithTag(routeTag("tesco")).performScrollTo()
        // iOS's `allowsFullSwipe: false`: a swipe right across the row only opens it.
        tesco.performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f) }
        compose.waitForIdle()
        compose.onNodeWithText("Reset Learned Route?").assertDoesNotExist()
        assertTrue(calls.isEmpty())
        // The button (the trash on a row this short) at the trailing edge.
        tesco.performTouchInput { click(centerRight.copy(x = right - 10f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Reset Learned Route?").assertIsDisplayed()
        compose.onNode(hasText("Reset") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("reset tesco"), calls)
    }

    @Test
    fun `with no purchase history, Clear Purchase History is off and says Empty, or Cleared once cleared`() {
        show()
        compose.onNodeWithText("Clear Purchase History").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Empty").assertIsDisplayed()
        // (A new state scrolls the test's frame back to the top.)
        state = state.copy(data = state.data.copy(historyCleared = true))
        compose.onNodeWithText("Cleared").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Empty").assertDoesNotExist()
    }

    @Test
    fun `Clear Purchase History asks with the count, and Clear clears with the success haptic`() {
        show(SettingsSamples.withData(ClearlistStyle.NATIVE, dark = false))
        val row = compose.onNodeWithText("Clear Purchase History").performScrollTo()
        compose.onNodeWithText("12 records").assertIsDisplayed()
        row.assertIsEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        compose.onNodeWithText("Clear Purchase History?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "This removes all 12 purchase records used for quantity and item suggestions. This can't be undone.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue("clear history" !in calls)

        compose.onNodeWithText("Clear Purchase History").performClick()
        compose.onNodeWithText("Clear").performClick()
        assertEquals(listOf("clear history"), calls)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onNodeWithText("Clear Purchase History?").assertDoesNotExist()
    }

    @Test
    fun `Export Spending opens its sheet, and Export All Lists counts the lists and shares them`() {
        show()
        compose.onNodeWithText("Export Spending…").performScrollTo().performClick()
        compose.onNodeWithText("5 lists").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Export All Lists (Text)").assertIsEnabled().performClick()
        assertEquals(listOf("export spending", "export lists"), calls)
        // iOS's iCloud Sync row has no Android counterpart.
        compose.onNodeWithText("iCloud Sync").assertDoesNotExist()

        state = state.copy(data = DataRows(listCount = 1))
        compose.onNodeWithText("1 list").performScrollTo().assertIsDisplayed()
        state = state.copy(data = DataRows(listCount = 0))
        compose.onNodeWithText("Export All Lists (Text)").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("0 lists").assertIsDisplayed()
    }

    // Receipt AI (ViewsSettingsView.swift:586-673)

    @Test
    fun `signed out with no key, Receipt AI has no AI scans row and no Active, and says so in Android's words`() {
        show()
        compose.onNode(hasText("Receipt AI") and isHeading()).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(RECEIPT_SCANS_TAG).assertDoesNotExist()
        compose.onNodeWithText("Active").assertDoesNotExist()
        compose.onNodeWithText("sk-ant-api03-…").assertExists()
        compose.onNodeWithText("Save Key").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Clear Key").assertDoesNotExist()
        compose
            .onNodeWithText(
                "Signed-in accounts get 4 free AI receipt scans a month; after that, receipts are read on your phone until the 1st. " +
                    "A personal Anthropic key is optional: it's used once your AI scans run out and is stored encrypted on this device. " +
                    "Without a sign-in or a key, scanning uses on-device text recognition.",
            ).performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `the month's AI scans carry iOS's identifier and read as one row, and a saved key shows masked and Active`() {
        show(SettingsSamples.receiptAi(ClearlistStyle.NATIVE, dark = false))
        val scans = compose.onNodeWithTag(RECEIPT_SCANS_TAG).performScrollTo()
        scans.assert(hasText("AI Scans") and hasText("3 of 4 left this month") and hasText("Resets 1 Nov"))
        compose.onNodeWithText("Active").performScrollTo().assertIsDisplayed()
        val field = compose.onNodeWithTag(ANTHROPIC_KEY_TAG)
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        field.assertContentDescriptionEquals("Anthropic API Key")
        // A password to TalkBack, and no text on screen shows the key (its dots are the field's drawing).
        val showsKey =
            SemanticsMatcher("shows the key") { node ->
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .any { "sk-ant-api03-gallery" in it.text }
            }
        assertTrue(compose.onAllNodes(showsKey, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Save Key").assertIsEnabled()
    }

    @Test
    fun `typing a key and Save Key save it, Saved shows after, and the clear button clears it`() {
        show()
        compose.onNodeWithTag(ANTHROPIC_KEY_TAG).performScrollTo().performTextInput("sk-ant-api03-abc")
        assertEquals("key sk-ant-api03-abc", calls.last())
        state = state.copy(receiptAi = ReceiptAiRows(keyDraft = "sk-ant-api03-abc"))
        compose
            .onNodeWithText("Save Key")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals("save key", calls.last())
        state = state.copy(receiptAi = ReceiptAiRows(keyDraft = "sk-ant-api03-abc", hasSavedKey = true, keySaved = true))
        compose.onNodeWithText("Saved").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save Key").assertDoesNotExist()
        compose.onNodeWithText("Active").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear Key").performClick()
        assertEquals("clear key", calls.last())
    }

    @Test
    fun `signed in, receipt AI is active without a key`() {
        show(SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false))
        compose.onNodeWithText("Anthropic API Key").performScrollTo()
        compose.onNodeWithText("Active").assertIsDisplayed()
    }

    @Test
    fun `Scan Calendar Now is on only with Calendar Scanning on and the calendar readable, and its alert counts the trips`() {
        show()
        val scan = compose.onNode(hasText("Scan Calendar Now") and hasClickAction())
        scan.performScrollTo().assertIsNotEnabled()
        calendarAccess = true
        compose.waitForIdle()
        scan.performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("scan calendar"), calls)
        state = state.copy(switches = state.switches + (AppSetting.TRAVEL_DETECTION_ENABLED to false))
        compose.waitForIdle()
        scan.assertIsNotEnabled()

        state = state.copy(travelScanFound = 1)
        compose.waitForIdle()
        compose.onNodeWithText("Calendar Scan Complete").assertExists()
        compose.onNodeWithText("Found 1 new upcoming trip.").assertExists()
        state = state.copy(travelScanFound = 3)
        compose.waitForIdle()
        compose.onNodeWithText("Found 3 new upcoming trips.").assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        assertEquals("scan seen", calls.last())
        compose.onNodeWithText("Calendar Scan Complete").assertDoesNotExist()
    }
}
