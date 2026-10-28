package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** How the components behave under touch and TalkBack: the iOS accessibility labels, identifiers and gestures. */
@RunWith(AndroidJUnit4::class)
class ComponentBehaviourTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        style: ClearlistStyle = ClearlistStyle.NATIVE,
        content: @Composable () -> Unit,
    ) = compose.setContent { ClearlistTheme(style = style, darkMode = false) { content() } }

    private fun actionLabels(tag: String): List<String> =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .map { it.label }

    /** Runs the TalkBack action named [label] on the node tagged [tag], as TalkBack's actions menu does. */
    private fun runAction(
        tag: String,
        label: String,
    ) {
        val action =
            compose
                .onNodeWithTag(tag)
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .first { it.label == label }
        compose.runOnUiThread { assertTrue(action.action()) }
        compose.waitForIdle()
    }

    @Test
    fun `the checkbox reads as VoiceOver reads it and ticks the item`() {
        var checked by mutableStateOf(false)
        show { ItemRow("Milk", checked, "#34C759", onToggle = { checked = !checked }) }
        val box = compose.onNodeWithTag("item-toggle-Milk")
        box
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Milk")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not collected"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        assertEquals("mark collected", box.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        box.performClick()
        assertTrue(checked)
        box
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collected"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        assertEquals("mark not collected", box.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        box.performClick()
        assertFalse(checked)
    }

    @Test
    fun `section titles are headings that read as written`() {
        show { StyleSectionTitle("Dairy & Eggs", Modifier.testTag("title"), detail = "1") }
        compose
            .onNodeWithText(
                "DAIRY & EGGS",
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Dairy & Eggs")))
        compose.onNodeWithTag("title").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `tabs are selectable, change once, and New list is new-list`() {
        var selection by mutableStateOf(ClearlistTab.LISTS)
        var changes = 0
        var newLists = 0
        show(ClearlistStyle.LEDGER) {
            StyleTabBar(selection, onSelect = {
                selection = it
                changes++
            }, onNewList = { newLists++ })
        }
        compose.onNodeWithText("Lists").assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        compose.onNodeWithText("Lists").performClick()
        assertEquals("tapping the selected tab does nothing", 0, changes)
        compose.onNodeWithText("Analytics").performClick()
        assertEquals(ClearlistTab.ANALYTICS, selection)
        assertEquals(1, changes)
        compose.onNodeWithTag("new-list").performClick()
        assertEquals(1, newLists)
    }

    @Test
    fun `soft's round New list button is labelled`() {
        show(ClearlistStyle.SOFT) { StyleTabBar(ClearlistTab.LISTS, onSelect = {}, onNewList = {}) }
        compose.onNodeWithTag("new-list").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("New list")))
    }

    @Test
    fun `compact draws no New list`() {
        show(ClearlistStyle.COMPACT) { StyleTabBar(ClearlistTab.LISTS, onSelect = {}, onNewList = {}) }
        compose.onNodeWithTag("new-list").assertDoesNotExist()
    }

    @Test
    fun `undo is undo-delete`() {
        var undone = 0
        show { UndoBar("Deleted “Weekly shop”", onUndo = { undone++ }) }
        compose.onNodeWithTag("undo-delete").performClick()
        assertEquals(1, undone)
        compose
            .onNodeWithText("Deleted “Weekly shop”")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Deleted “Weekly shop”. Undo available.")))
    }

    @Test
    fun `the add bar's field and buttons carry the iOS names`() {
        var text by mutableStateOf("")
        show { AddItemBar(text, { text = it }, {}, "#34C759") }
        compose.onNodeWithTag("add-item").assertExists()
        compose.onNodeWithContentDescription("Scan text with camera").assertExists()
        compose.onNodeWithContentDescription("Scan a barcode").assertExists()
        compose.onNodeWithContentDescription("Add items by voice").assertExists()
    }

    @Test
    fun `a shopping row collects on a swipe past 80 dp, and offers Collect to TalkBack`() {
        var confirmed = 0
        show {
            SwipeToConfirmRow(false, onSwipeConfirm = { confirmed++ }, modifier = Modifier.testTag("row")) {
                Box(Modifier.fillMaxWidth().height(56.dp)) { BasicText("Milk") }
            }
        }
        assertEquals(listOf("Collect"), actionLabels("row"))
        // A short swipe springs back.
        compose.onNodeWithTag("row").performTouchInput { swipeRight(startX = centerX - 25.dp.toPx(), endX = centerX + 25.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, confirmed)
        compose.onNodeWithTag("row").performTouchInput { swipeRight(startX = left + 10f, endX = left + 10f + 150.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, confirmed)
        // A swipe the wrong way never confirms.
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, confirmed)
        runAction("row", "Collect")
        assertEquals(2, confirmed)
    }

    @Test
    fun `a collected shopping row offers Mark Not Collected and reads as selected`() {
        show { SwipeToConfirmRow(true, onSwipeConfirm = {}, modifier = Modifier.testTag("row")) { BasicText("Sourdough") } }
        assertEquals(listOf("Mark Not Collected"), actionLabels("row"))
        compose.onNodeWithTag("row").assertIsSelected()
    }

    @Test
    fun `swipe actions open, run when tapped, run first on a full swipe, and are TalkBack actions`() {
        val ran = mutableListOf<String>()
        show {
            SwipeActionsRow(
                Modifier.testTag("row").size(360.dp, 56.dp),
                leading = listOf(SwipeAction("Pin", "pin.fill", Color.Red) { ran += "Pin" }),
                trailing =
                    listOf(
                        SwipeAction("Delete", "trash", Color.Red) { ran += "Delete" },
                        SwipeAction("Archive", "archivebox", Color.Gray) { ran += "Archive" },
                    ),
            ) { Box(Modifier.size(360.dp, 56.dp)) }
        }
        assertEquals(listOf("Pin", "Delete", "Archive"), actionLabels("row"))
        // Partly across: the buttons stay open; nothing runs until one is tapped.
        compose.onNodeWithTag("row").performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 120.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(ran.isEmpty())
        // The outermost trailing button (Delete) is at the end edge.
        compose.onNodeWithTag("row").performTouchInput { click(centerRight.copy(x = right - 10f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("Delete"), ran)
        // Most of the way across: the first action runs.
        compose.onNodeWithTag("row").performTouchInput { swipeRight(startX = left + 10f, endX = left + 10f + 300.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("Delete", "Pin"), ran)
        runAction("row", "Archive")
        assertEquals(listOf("Delete", "Pin", "Archive"), ran)
    }

    @Test
    fun `the countdown pill ticks down to the event`() {
        val start = Instant.parse("2026-10-28T12:00:00Z")
        val t0 = compose.mainClock.currentTime
        compose.mainClock.autoAdvance = false
        show { LiveCountdownPill(start.plusSeconds(3), Color.Red, clock = { start.plusMillis(compose.mainClock.currentTime - t0) }) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("Countdown: 00:00:03").assertExists()
        // It redraws on the second boundaries, each showing the whole seconds left then.
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithContentDescription("Countdown: 00:00:02").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Countdown: 00:00:01").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Event time reached").assertExists()
    }

    @Test
    fun `a sheet swiped down past halfway is dismissed`() {
        var dismissed = 0
        lateinit var state: ClearlistSheetState
        show {
            state =
                remember { ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, true, presented = true) }
            Box(Modifier.size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = { dismissed++ }) { Box(Modifier.testTag("sheet").fillMaxWidth().height(300.dp)) }
            }
        }
        compose
            .onNodeWithTag(
                "sheet",
            ).performTouchInput { swipeDown(startY = top + 10f, endY = top + 10f + 300.dp.toPx(), durationMillis = 400) }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(1, dismissed)
    }

    @Test
    fun `a sheet swiped up from medium rises to large`() {
        lateinit var state: ClearlistSheetState
        show {
            state =
                remember { ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, true, presented = true) }
            Box(Modifier.size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = {}) { Box(Modifier.testTag("sheet").fillMaxWidth().height(300.dp)) }
            }
        }
        compose
            .onNodeWithTag(
                "sheet",
            ).performTouchInput { swipeUp(startY = top + 10f, endY = top + 10f - 250.dp.toPx(), durationMillis = 300) }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(SheetDetent.Large, state.currentDetent)
    }

    @Test
    fun `a sheet raised above its lowest detent reaches the bottom of the window`() {
        show {
            val state =
                remember { ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Large, true, presented = true) }
            Box(Modifier.size(300.dp, 400.dp)) {
                ClearlistSheetLayout(state, onDismiss = {}) { Box(Modifier.testTag("sheet").fillMaxSize()) }
            }
        }
        // At large it reaches the edges: the whole window below the (zero) safe area, not the medium sheet's height.
        compose.onNodeWithTag("sheet").assertHeightIsEqualTo(400.dp).assertWidthIsEqualTo(300.dp)
    }

    @Test
    fun `tapping the dim dismisses a sheet unless it can't be`() {
        var dismissed = 0
        var dismissible by mutableStateOf(true)
        show {
            val state =
                remember(dismissible) {
                    ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, dismissible, presented = true)
                }
            Box(Modifier.testTag("window").size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = { dismissed++ }) { Box(Modifier.fillMaxWidth().height(300.dp)) }
            }
        }
        // The medium sheet's top is 43.5% down; the dim is above it.
        compose.onNodeWithTag("window").performTouchInput { click(Offset(centerX, 40.dp.toPx())) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, dismissed)
        dismissible = false
        compose.waitForIdle()
        compose.onNodeWithTag("window").performTouchInput { click(Offset(centerX, 40.dp.toPx())) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, dismissed)
    }

    @Test
    fun `the grabber offers Expand, Collapse and Dismiss to TalkBack`() {
        var dismissed = 0
        lateinit var state: ClearlistSheetState
        show {
            state =
                remember { ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, true, presented = true) }
            Box(Modifier.size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = { dismissed++ }) { Box(Modifier.fillMaxWidth().height(300.dp)) }
            }
        }

        fun grabberActions() =
            compose
                .onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]

        assertEquals(listOf("Expand", "Dismiss"), grabberActions().map { it.label })
        compose.runOnUiThread { grabberActions().first { it.label == "Expand" }.action() }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(SheetDetent.Large, state.currentDetent)
        assertEquals(listOf("Collapse", "Dismiss"), grabberActions().map { it.label })
        compose.runOnUiThread { grabberActions().first { it.label == "Dismiss" }.action() }
        assertEquals(1, dismissed)
    }

    @Test
    fun `a sheet slides up to its detent as it opens, and above its lowest detent reaches the bottom of the window`() {
        // Opened in place (as tests and screenshots draw sheets), at large of [medium, large]: the effect that shows it
        // runs before the one that measures it, and it must still slide up.
        show {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 40.dp)) {
                Box(Modifier.testTag("window").size(360.dp, 700.dp)) {
                    ClearlistBottomSheet(
                        onDismissRequest = {},
                        state = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Large),
                    ) { Box(Modifier.testTag("content").fillMaxSize()) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val content = compose.onNodeWithTag("content").fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            assertEquals(40.dp.toPx(), content.top - window.top, 1f)
        }
        assertEquals(window.bottom, content.bottom, 1f)
        assertEquals(window.width, content.width, 1f)
    }

    @Test
    fun `a presented sheet shows its content and Back slides it away`() {
        var shown by mutableStateOf(true)
        var dismissed = 0
        show {
            if (shown) {
                ClearlistBottomSheet(
                    onDismissRequest = {
                        dismissed++
                        shown = false
                    },
                    state = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large)),
                ) { Box(Modifier.testTag("content").size(100.dp)) }
            }
        }
        // It slides up into the window once the window is measured, not left below it.
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithTag("content").assertIsDisplayed()
        Espresso.pressBack()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(1, dismissed)
        compose.onNodeWithTag("content").assertDoesNotExist()
    }
}
