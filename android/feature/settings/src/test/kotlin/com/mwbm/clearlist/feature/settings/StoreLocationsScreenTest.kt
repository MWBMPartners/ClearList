package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/**
 * Settings ▸ Store Locations as a tap and TalkBack meet it (iOS `StoreLocationsView`, ViewsStoreLocationsView.swift):
 * the Features row pushing it, the banner for each kind of access, each store as one element with its last visit and
 * its Linked List picker, Delete at once, Add Store, and "Location Unavailable"'s buttons. Prompts are drawn in place.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class StoreLocationsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(StoreLocationsSamples.state())
    private val calls = mutableListOf<String>()
    private var canAdd = true
    private val actions =
        StoreLocationsActions(
            enableArrivalAlerts = { calls += "enable" },
            add = {
                calls += "add"
                canAdd
            },
            useCurrentLocation = { calls += "use:$it" },
            openSettings = { calls += "settings" },
            dismissProblem = {
                calls += "dismiss"
                state = state.copy(problem = null)
            },
            link = { store, list -> calls += "link:${store.toString().takeLast(2)}:${list?.toString()?.takeLast(2)}" },
            delete = { calls += "delete:${it.toString().takeLast(2)}" },
            continueBackgroundLocation = {
                calls += "continue"
                state = state.copy(backgroundDisclosure = false)
            },
            declineBackgroundLocation = {
                calls += "not now"
                state = state.copy(backgroundDisclosure = false)
            },
        )

    private fun show(
        initial: StoreLocationsState = state,
        page: SettingsPage = SettingsPage.STORE_LOCATIONS,
    ) {
        state = initial
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            WithPrompts(InPlacePrompts) {
                SettingsFrame(
                    SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false),
                    page = page,
                    subpages =
                        SettingsSubpages(
                            storeLocations = { onBack -> StoreLocationsPage(state, actions, onBack, zone = ZoneId.of("Europe/London")) },
                        ),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun picker(choice: String) = compose.onNode(hasContentDescription("Linked List") and hasStateDescription(choice))

    @Test
    fun `Features' Store Locations row pushes the page, and Back comes back to Settings`() {
        show(page = SettingsPage.MAIN)
        compose
            .onNode(hasText("Store Locations") and hasClickAction())
            .performScrollTo()
            .assert(isButton())
            .performClick()
        compose.waitUntil(3_000) { heading("Store Locations") }
        compose.onNodeWithText("Tesco Extra").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(3_000) { heading("Settings") }
    }

    @Test
    fun `the banner says what's missing, and its button asks`() {
        show(StoreLocationsSamples.state(LocationAccess.NOT_DETERMINED))
        compose.onNodeWithText("Location Access Required").assertExists()
        compose.onNodeWithText("Enable location access to get notified when you arrive at a saved store.").assertExists()
        compose.onNodeWithText("Enable Location").assert(isButton()).performClick()
        assertEquals(listOf("enable"), calls)

        state = StoreLocationsSamples.state(LocationAccess.WHEN_IN_USE)
        compose.waitForIdle()
        compose.onNodeWithText("Arrival Alerts Off").assertExists()
        compose
            .onNodeWithText("Arrival alerts need location set to “Allow all the time” so ClearList can notice when you reach a store.")
            .assertExists()
        compose.onNodeWithText("Turn On Arrival Alerts").performClick()
        assertEquals(listOf("enable", "enable"), calls)

        state = StoreLocationsSamples.state(LocationAccess.ALWAYS)
        compose.waitForIdle()
        compose.onNodeWithText("Arrival Alerts Off").assertDoesNotExist()
        compose.onNodeWithText("Location Access Required").assertDoesNotExist()
    }

    @Test
    fun `each store reads its name and last visit, newest first, with its linked list`() {
        show()
        assertTrue(heading("Saved Stores"))
        compose.onNodeWithText("2 hrs, 30 min").assertExists()
        compose.onNodeWithText("3 days, 4 hrs").assertExists()
        picker("Groceries").assertExists()
        picker("None").assertExists()
        picker("Unavailable List").assertExists()
        val tops =
            listOf("Tesco Extra", "Sainsbury's Local", "Corner Shop").map {
                compose
                    .onNodeWithText(it)
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun `the linked list picker offers none, the grocery lists and the unavailable one, and picks`() {
        show()
        picker("Unavailable List").performClick()
        compose.waitForIdle()
        compose
            .onNode(
                hasText("Groceries") and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected),
            ).performClick()
        compose.waitForIdle()
        assertEquals(listOf("link:b3:a1"), calls)

        picker("Groceries").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("None") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("link:b3:a1", "link:b1:null"), calls)
    }

    @Test
    fun `a store's Delete deletes it at once`() {
        show()
        val row =
            compose.onNode(
                hasText("Sainsbury's Local") and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions),
                useUnmergedTree = false,
            )
        val delete = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { delete.action() }
        compose.waitForIdle()
        assertEquals(listOf("delete:b2"), calls)
        compose.onNodeWithText("Delete “Sainsbury's Local”?").assertDoesNotExist()
    }

    @Test
    fun `no stores says how to save one`() {
        show(StoreLocationsSamples.state(stores = emptyList()))
        compose.onNodeWithText("No Saved Stores").assertExists()
        compose.onNodeWithText("Stores can be saved after completing a shopping session, or added with the + button.").assertExists()
        assertTrue(!heading("Saved Stores"))
    }

    @Test
    fun `plus opens Add Store, which uses the current location under the name typed`() {
        show()
        compose.onNodeWithContentDescription("Add Store").assert(isButton()).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save your current location as a store for arrival notifications.").assertExists()
        compose.onNode(hasText("Store name")).performTextInput("Waitrose")
        compose.onNodeWithText("Use Current Location").performClick()
        compose.waitForIdle()
        assertEquals(listOf("add", "use:Waitrose"), calls)
        compose.onNodeWithText("Add Store").assertDoesNotExist()

        // Cancel closes it with nothing done, and the name typed is gone next time.
        compose.onNodeWithContentDescription("Add Store").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Store name")).performTextInput("Lidl")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Add Store").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Lidl").assertDoesNotExist()
        assertEquals(listOf("add", "use:Waitrose", "add", "add"), calls)
    }

    @Test
    fun `refused, plus opens nothing`() {
        canAdd = false
        show(StoreLocationsSamples.state(LocationAccess.DENIED))
        compose.onNodeWithContentDescription("Add Store").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add Store").assertDoesNotExist()
    }

    @Test
    fun `location unavailable offers Android's settings unless there was simply no position`() {
        show(StoreLocationsSamples.state(LocationAccess.DENIED, problem = LocationProblem.DENIED))
        compose.onNodeWithText("Location Unavailable").assertExists()
        compose
            .onNodeWithText(
                "Location access is off for ClearList. Turn it on in Settings to save stores and get arrival alerts.",
            ).assertExists()
        compose.onNodeWithText("Open Settings").performClick()
        compose.waitForIdle()
        assertEquals(listOf("dismiss", "settings"), calls)

        state = state.copy(problem = LocationProblem.NEEDS_ALWAYS)
        compose.waitForIdle()
        compose
            .onNodeWithText(
                "Arrival alerts need location access set to “Allow all the time”. You can change this in Settings.",
            ).assertExists()
        compose.onNodeWithText("Open Settings").assertExists()

        state = state.copy(problem = LocationProblem.NO_FIX)
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't find your current location. Check your signal and try again.").assertExists()
        compose.onNodeWithText("Open Settings").assertDoesNotExist()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Location Unavailable").assertDoesNotExist()
    }

    @Test
    fun `before Android's background request, the disclosure says what location is used for, with Continue and Not Now`() {
        show(StoreLocationsSamples.state(LocationAccess.WHEN_IN_USE).copy(backgroundDisclosure = true))
        compose.onNodeWithText("Location in the Background").assertExists()
        compose
            .onNodeWithText(
                "ClearList uses your location in the background, even when the app is closed, to notice when you arrive at a " +
                    "store you saved and remind you of its list.",
            ).assertExists()
        compose.onNode(hasText("Not Now") and hasClickAction()).assert(isButton())
        compose.onNode(hasText("Continue") and hasClickAction()).assert(isButton()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("continue"), calls)
        compose.onNodeWithText("Location in the Background").assertDoesNotExist()

        // Not Now asks nothing.
        state = state.copy(backgroundDisclosure = true)
        compose.waitForIdle()
        compose.onNodeWithText("Not Now").performClick()
        compose.waitForIdle()
        assertEquals(listOf("continue", "not now"), calls)
        compose.onNodeWithText("Location in the Background").assertDoesNotExist()
    }
}
