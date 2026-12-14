package com.mwbm.clearlist.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.ui.WatchApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the watch's empty Home asks (iOS WatchHomeView.swift:71, "your iPhone" there). */
private const val ASKS = "Open ClearList on\nyour phone to sync"

/**
 * The watch's screens (iOS `WatchHomeView`, `WatchListDetailView`, `WatchCompletionView`), in iOS's words, on a screen
 * tall enough to hold each whole.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w227dp-h1000dp-notround-watch-xhdpi")
class WatchScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val toggled = mutableListOf<Pair<String, WatchItemSnapshot>>()
    private var dismissed = 0

    private fun show(
        state: WatchState,
        open: String? = null,
    ) {
        compose.setContent {
            WatchApp(
                state = state,
                onToggle = { list: WatchListSnapshot, item -> toggled += list.id to item },
                onDismissError = { dismissed++ },
                openList = open,
                animate = false,
            )
        }
        compose.waitForIdle()
    }

    private fun top(text: String) =
        compose
            .onNodeWithText(text)
            .fetchSemanticsNode()
            .boundsInRoot.top

    /** Where [text] ends, cut off or not (`boundsInRoot` stops at the screen's edge). */
    private fun bottom(text: String) =
        compose
            .onNodeWithText(text)
            .fetchSemanticsNode()
            .let { it.positionInRoot.y + it.size.height }

    private fun screenHeight() =
        compose
            .onRoot()
            .fetchSemanticsNode()
            .size.height

    @Test
    fun `Home features the grocery list, then Other Lists, each with what's still to get`() {
        show(WatchGallery.state())
        compose.onNode(hasText("ClearList") and isHeading()).assertExists()
        compose.onNodeWithText("3 remaining").assertExists()
        compose.onNode(hasText("Other Lists") and isHeading()).assertExists()
        compose.onNodeWithText("8 remaining").assertExists()
        compose.onNodeWithText("0 remaining").assertExists()
        // Groceries first though it's second in the phone's order, then the others in the phone's order.
        assertTrue(top("Groceries") < top("Other Lists"))
        assertTrue(top("Other Lists") < top("Things to do with the LOML"))
        assertTrue(top("Things to do with the LOML") < top("Generic packing"))
    }

    @Test
    fun `with no lists, Home asks to open Clearlist on the phone`() {
        show(WatchState())
        compose.onNodeWithText("Open ClearList on\nyour phone to sync").assertExists()
        compose.onNodeWithText("Other Lists").assertDoesNotExist()
    }

    /** iOS's `.navigationTitle("Clearlist")` covers the empty state too (WatchHomeView.swift:23, :66-76). */
    @Test
    fun `with no lists, Home keeps its Clearlist title above what it asks`() {
        show(WatchState())
        compose.onNode(hasText("ClearList") and isHeading()).assertExists()
        assertTrue(top("ClearList") < top("Open ClearList on\nyour phone to sync"))
    }

    /** The title takes room: with large text on a small square watch, what Home asks scrolls into view rather than being cut off. */
    @Test
    @Config(qualifiers = "w180dp-h180dp-notround-watch-xhdpi", fontScale = 1.5f)
    fun `with no lists and large text on a small watch, what Home asks scrolls into view`() {
        show(WatchState())
        compose.onNodeWithText(ASKS).performScrollTo()
        compose.waitForIdle()
        assertTrue(bottom(ASKS) <= screenHeight())
    }

    /**
     * The crown scrolls the screen as a finger does (Wear's rotary input; a plain `verticalScroll` takes only touch). Text
     * past Wear's own largest size (1.24 on Wear OS 7) is what makes Home too tall here, as a smaller watch would.
     */
    @Test
    @Config(qualifiers = "w180dp-h180dp-notround-watch-xhdpi", fontScale = 2.5f)
    fun `with no lists and text too large for a small watch, the crown scrolls what Home asks into view`() {
        show(WatchState())
        val screen = screenHeight()
        assertTrue("cut off before the crown turns", bottom(ASKS) > screen)
        compose.onRoot().performRotaryScrollInput { rotateToScrollVertically(screen.toFloat()) }
        compose.waitForIdle()
        assertTrue(bottom(ASKS) <= screen)
    }

    @Test
    fun `a list opens from Home with its progress, To Get and Collected, and a row's tap asks to tick it`() {
        show(WatchGallery.state())
        compose.onNodeWithText("Groceries").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 of 5").assertExists()
        compose.onNode(hasText("To Get") and isHeading()).assertExists()
        compose.onNode(hasText("Collected (2)") and isHeading()).assertExists()
        compose.onNodeWithText("2 L").assertExists()
        compose.onNodeWithText("200 g").assertExists()
        assertTrue(top("To Get") < top("Milk"))
        assertTrue(top("Cheddar") < top("Collected (2)"))
        assertTrue(top("Collected (2)") < top("Sourdough"))

        val milk = compose.onNode(hasText("Milk", substring = true) and hasClickAction())
        milk.assertIsEnabled().assertIsOff()
        compose.onNode(hasText("Sourdough", substring = true) and hasClickAction()).assertIsOn()
        milk.performClick()
        assertEquals(listOf(WatchGallery.GROCERIES to "Milk"), toggled.map { it.first to it.second.name })
        assertEquals(false, toggled.single().second.isChecked)
    }

    @Test
    fun `rows can't be ticked without the phone link, nor on a view-only list`() {
        show(WatchGallery.state(ready = false), open = WatchGallery.GROCERIES)
        compose.onNode(hasText("Milk", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithText("Milk").performClick()
        assertTrue(toggled.isEmpty())
    }

    @Test
    fun `a view-only list's rows can't be ticked`() {
        show(WatchGallery.state(readOnly = true), open = WatchGallery.GROCERIES)
        compose.onNode(hasText("Bananas", substring = true) and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun `every item ticked shows All Done above the Collected section, which can still untick`() {
        show(WatchGallery.state(done = true), open = WatchGallery.GROCERIES)
        compose.onNodeWithText("All Done!").assertExists()
        compose.onNodeWithText("Groceries is complete").assertExists()
        compose.onNodeWithText("2 of 5").assertDoesNotExist()
        compose.onNode(hasText("To Get")).assertDoesNotExist()
        assertTrue(top("All Done!") < top("Collected (5)"))
        compose
            .onNode(hasText("Cheddar", substring = true) and hasClickAction())
            .assertIsEnabled()
            .assertIsOn()
            .performClick()
        assertEquals("Cheddar", toggled.single().second.name)
    }

    @Test
    fun `a list the phone no longer sends reads List not found`() {
        show(WatchGallery.state(), open = "gone")
        compose.onNode(hasText("List") and isHeading()).assertExists()
        compose.onNodeWithText("List not found").assertExists()
    }

    @Test
    fun `an opened list follows the phone's lists as they change`() {
        var state by mutableStateOf(WatchGallery.state())
        compose.setContent {
            WatchApp(state, onToggle = {
                _,
                _,
                ->
            }, onDismissError = {}, openList = WatchGallery.GROCERIES, animate = false)
        }
        compose.onNodeWithText("2 of 5").assertExists()
        state = WatchGallery.state(done = true)
        compose.waitForIdle()
        compose.onNodeWithText("All Done!").assertExists()
    }
}
