package com.mwbm.clearlist.feature.listdetail

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Crossing out from a list row (holiday plan M2). Ports of iOS's `CrossOutUITests` (`testDoubleTapCrossesOutAndRestoresAnItem`,
 * `testLongPressMenuCrossesOutWithInstantTaps`) onto Compose's `combinedClickable`, whose 300 ms double-tap window is the
 * one iOS's `RowTapGate` copies, and the row's TalkBack actions (iOS `CrossOutRowAccessibility`).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class CrossOutGestureTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var view: View? = null
    private var state: ListDetailState by mutableStateOf(groceries(CrossOutGesture.DOUBLE_TAP))

    private val actions =
        ListDetailActions(
            toggle = { calls += "toggle ${nameOf(it)}" },
            toggleCrossOut = { calls += "crossOut ${nameOf(it)}" },
            onOpenItem = { calls += "open ${it.name}" },
            onDeleteItem = { true },
        )

    private fun nameOf(id: java.util.UUID): String = Gallery.groceryItems.first { it.id == id }.name

    private fun groceries(
        gesture: CrossOutGesture,
        items: List<ListItem> = Gallery.groceryItems,
        reordering: Boolean = false,
    ) = Gallery.state(Gallery.groceries, items, reordering = reordering).copy(crossOutGesture = gesture)

    private fun show(initial: ListDetailState = state) {
        state = initial
        compose.setContent {
            view = LocalView.current
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) { ListDetailScreen(state, actions) }
            }
        }
    }

    /** A row by what TalkBack reads: "Milk, details" (the row's words are hidden under that label). */
    private fun row(label: String) = compose.onNodeWithContentDescription(label)

    private fun SemanticsNode.actionLabels(): List<String> = config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    private fun menuEntry(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(isPopup()))

    private fun crossedOut(name: String): List<ListItem> =
        Gallery.groceryItems.map { if (it.name == name) it.withCrossedOut(true, "Sam", Gallery.NOW) else it }

    @Test
    fun `testDoubleTapCrossesOutAndRestoresAnItem`() {
        show()
        // A double tap crosses Milk out and never opens it, even once the double-tap window has passed.
        row("Milk, details").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf("crossOut Milk"), calls)
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, shadowOf(checkNotNull(view)).lastHapticFeedbackPerformed())

        // Crossed out: struck through, "Crossed out by Sam", read as crossed out, and no assign control.
        state = groceries(CrossOutGesture.DOUBLE_TAP, crossedOut("Milk"))
        compose.waitForIdle()
        compose.onNodeWithText("Crossed out by Sam", useUnmergedTree = true).assertIsDisplayed()
        row("Milk, details").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Crossed out"))

        // Restore with another double tap.
        calls.clear()
        row("Milk, details").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf("crossOut Milk"), calls)
    }

    @Test
    fun `a single tap opens the item only after the double tap window`() {
        show()
        compose.mainClock.autoAdvance = false
        row("Milk, details").performClick()
        compose.mainClock.advanceTimeByFrame()
        assertTrue("opened before the window passed: $calls", calls.isEmpty())
        compose.mainClock.advanceTimeBy(400)
        assertEquals(listOf("open Milk"), calls)
    }

    @Test
    fun `testLongPressMenuCrossesOutWithInstantTaps`() {
        show(groceries(CrossOutGesture.LONG_PRESS))
        compose.mainClock.autoAdvance = false
        // No waiting for a second tap: a tap opens at once.
        row("Milk, details").performClick()
        assertEquals(listOf("open Milk"), calls)
        calls.clear()
        // A double tap is two taps, never a cross-out.
        row("Milk, details").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(500)
        assertTrue(calls.none { it.startsWith("crossOut") })
        assertEquals(listOf("open Milk", "open Milk"), calls)
        calls.clear()

        compose.mainClock.autoAdvance = true
        row("Milk, details").performTouchInput { longClick() }
        menuEntry("Cross Out").performClick()
        assertEquals(listOf("crossOut Milk"), calls)

        state = groceries(CrossOutGesture.LONG_PRESS, crossedOut("Milk"))
        compose.waitForIdle()
        row("Milk, details").performTouchInput { longClick() }
        menuEntry("Restore").performClick()
        assertEquals(listOf("crossOut Milk", "crossOut Milk"), calls)
    }

    @Test
    fun `collected rows and edit mode open at once in double tap mode, with nothing to cross out`() {
        show()
        // Expand the Collected group; a collected row has no double tap and no Cross Out.
        state = Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true).copy(crossOutGesture = CrossOutGesture.DOUBLE_TAP)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        row("Eggs, details").performClick()
        assertEquals(listOf("open Eggs"), calls)
        assertEquals(listOf("Restore", "Delete"), row("Eggs, details").fetchSemanticsNode().actionLabels())
        compose.mainClock.autoAdvance = true
        row("Eggs, details").performTouchInput { longClick() }
        assertTrue(compose.onAllNodes(hasText("Cross Out") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `the row offers Cross Out and Restore as accessibility actions, and the menu follows the iOS order`() {
        show(
            Gallery.state(
                Gallery.example,
                Gallery.exampleItems.map {
                    if (it.name ==
                        "Balloons"
                    ) {
                        it.copy(link = "https://example.com/b")
                    } else {
                        it
                    }
                },
                household = Gallery.household,
            ),
        )
        // The swipe actions, then one block: Cross Out, then Open Link (iOS CrossOutRowAccessibility).
        val labels = row("Balloons, details").fetchSemanticsNode().actionLabels()
        assertEquals(listOf("Collect", "Delete", "Cross Out", "Open Link"), labels)

        row("Balloons, details").performTouchInput { longClick() }
        val entries = listOf("View Details", "Mark Collected", "Cross Out", "Open Link", "Who's Getting It", "Delete")
        val tops = entries.map { menuEntry(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("menu order", tops.sorted(), tops)
    }

    @Test
    fun `a crossed-out row hides Who's Getting It and the assign control, and offers Restore`() {
        val items = Gallery.exampleItems.map { if (it.name == "Balloons") it.withCrossedOut(true, null, Gallery.NOW) else it }
        show(Gallery.state(Gallery.example, items, household = Gallery.household))
        assertTrue(compose.onAllNodesWithTag("assign-Balloons").fetchSemanticsNodes().isEmpty())
        assertEquals(listOf("Collect", "Delete", "Restore"), row("Balloons, details").fetchSemanticsNode().actionLabels())
        row("Balloons, details").assertContentDescriptionEquals("Balloons, details")
        row("Balloons, details").performTouchInput { longClick() }
        assertTrue(compose.onAllNodes(hasText("Who's Getting It") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
        menuEntry("Restore").assertIsDisplayed()
    }

    @Test
    fun `a view-only copy offers no Cross Out`() {
        show(Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers))
        val name = Gallery.viewerItems.first { !it.isChecked }.name
        assertTrue("Cross Out" !in row("$name, details").fetchSemanticsNode().actionLabels())
        row("$name, details").performTouchInput { longClick() }
        assertTrue(compose.onAllNodes(hasText("Cross Out") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
    }
}
