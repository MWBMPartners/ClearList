package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.QuickAddChip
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
        assertEquals("collect", box.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        box.performClick()
        assertTrue(checked)
        box
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collected"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        assertEquals("uncollect", box.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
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
        compose.onNodeWithTag("new-list").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("New List")))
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
    fun `the Quick Add strip starts at its first chip when the chips arrive after it is drawn`() {
        // The list screen draws the strip before its chips are read. LazyRow kept the first item it had shown (More)
        // in view as the chips arrived, so on the API 37 emulator the strip opened scrolled to its end; iOS's ScrollView
        // keeps its offset, at the start.
        var chips by mutableStateOf(emptyList<QuickAddChip>())
        show {
            Box(Modifier.testTag("strip").width(360.dp)) {
                QuickAddChipsRow(chips, tapped = emptySet(), accentColor = Color.Green, ink = Color.Green, onTap = {}, onMoreTap = {})
            }
        }
        val names = listOf("Pumpkin", "Sweets", "Toffee Apples", "Apples", "Bananas", "Oranges", "Lemons", "Grapes")
        chips = names.map { QuickAddChip("", it) }
        compose.waitForIdle()
        val strip = compose.onNodeWithTag("strip").fetchSemanticsNode().boundsInRoot
        val first =
            compose
                .onNodeWithText("Pumpkin")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        with(compose.density) { assertEquals(16.dp.toPx(), first.left - strip.left, 1f) }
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
    fun `a collected shopping row offers Uncollect and reads as selected`() {
        show { SwipeToConfirmRow(true, onSwipeConfirm = {}, modifier = Modifier.testTag("row")) { BasicText("Sourdough") } }
        assertEquals(listOf("Uncollect"), actionLabels("row"))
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
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 3 seconds").assertExists()
        // It redraws on the second boundaries, each showing the whole seconds left then.
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 2 seconds").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 1 second").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Event time reached").assertExists()
    }

    @Test
    fun `the countdown pill is gone once the celebration is over`() {
        val event = Instant.parse("2026-10-22T12:00:02Z")
        show { LiveCountdownPill(event, Color.Red, clock = { event.plusSeconds(3_601) }) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("Event time reached").assertDoesNotExist()
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 1 second", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the countdown pill shows the scheduled second when the wake-up is a few milliseconds late`() {
        // A clock 0.5% fast: every wait ends a few milliseconds past its tick, as a device's does. iOS draws at the
        // schedule's own date, so 00:00:02 shows, not the 00:00:01 a floor of the late clock would give.
        val start = Instant.parse("2026-10-28T12:00:00Z")
        val t0 = compose.mainClock.currentTime
        compose.mainClock.autoAdvance = false
        show {
            LiveCountdownPill(start.plusSeconds(3), Color.Red, clock = {
                start.plusNanos(
                    (compose.mainClock.currentTime - t0) * 1_005_000L,
                )
            })
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 3 seconds").assertExists()
        compose.mainClock.advanceTimeBy(1_050)
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 2 seconds").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Countdown: 0 hours, 0 minutes, 1 second").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Event time reached").assertExists()
    }

    @Test
    fun `the countdown pill goes after a sleep that crossed the end of the celebration`() {
        val start = Instant.parse("2026-10-28T12:00:00Z")
        val t0 = compose.mainClock.currentTime
        var slept = 0L
        compose.mainClock.autoAdvance = false
        show {
            LiveCountdownPill(
                start.plusSeconds(2),
                Color.Red,
                clock = { start.plusMillis(compose.mainClock.currentTime - t0).plusSeconds(slept) },
            )
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(2_100)
        compose.onNodeWithContentDescription("Event time reached").assertExists()
        // The device sleeps past date + 3600 s: its delay clock stopped, so nothing wakes the pill for most of an hour.
        slept = 3_700
        compose.mainClock.advanceTimeBy(60_100)
        compose.onNodeWithContentDescription("Event time reached").assertDoesNotExist()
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
    fun `a sheet that stops being dismissible stays where it is and keeps its state`() {
        var dismissed = 0
        var dismissible by mutableStateOf(true)
        val states = mutableSetOf<ClearlistSheetState>()
        show {
            val state = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), dismissible = dismissible)
            states += state
            Box(Modifier.testTag("window").size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = { dismissed++ }) { Box(Modifier.testTag("sheet").fillMaxWidth().height(300.dp)) }
            }
            LaunchedEffect(state) { state.show() }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val top =
            compose
                .onNodeWithTag("sheet")
                .fetchSemanticsNode()
                .positionInRoot.y
        // The receipt scanner's review turns it off while it shows (iOS `interactiveDismissDisabled`).
        dismissible = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(1, states.size)
        assertFalse(states.single().dismissible)
        assertEquals(
            top,
            compose
                .onNodeWithTag("sheet")
                .fetchSemanticsNode()
                .positionInRoot.y,
        )
        compose.onNodeWithTag("window").performTouchInput { click(Offset(centerX, 40.dp.toPx())) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, dismissed)
        dismissible = true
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

    /**
     * TalkBack focuses only what is merged, acts or says something, and its actions menu offers the focused element's
     * actions: the grabber, with its actions and no words, was never focused on the emulator (M14a device check).
     */
    @Test
    fun `the grabber reads Sheet Grabber, so TalkBack can focus it and offer its actions`() {
        show {
            val state =
                remember { ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, true, presented = true) }
            Box(Modifier.size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = {}) { Box(Modifier.fillMaxWidth().height(300.dp)) }
            }
        }
        val grabber = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode()
        assertEquals(listOf("Sheet Grabber"), grabber.config.getOrNull(SemanticsProperties.ContentDescription))
    }

    /**
     * iOS adds `.isSelected` to a collected shopping row and to nothing else (ViewsComponentsSwipeableRow.swift:33);
     * `selected = false` made TalkBack say "Not selected" before every row still to get (M14a device check).
     */
    @Test
    fun `a shopping row reads Selected once collected and no state before`() {
        show {
            SwipeToConfirmRow(isChecked = false, onSwipeConfirm = {}, Modifier.testTag("to-get")) { BasicText("Bread") }
            SwipeToConfirmRow(isChecked = true, onSwipeConfirm = {}, Modifier.testTag("collected")) { BasicText("Milk") }
        }
        assertEquals(
            null,
            compose
                .onNodeWithTag("to-get")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Selected),
        )
        compose.onNodeWithTag("collected").assertIsSelected()
    }

    /** A Quick Add chip and a suggestion say "Selected" once ticked, and nothing before, as iOS's do. */
    @Test
    fun `chips read no state until ticked`() {
        show {
            QuickAddChipButton("Turkey", checked = false, Color.Green, Color.Green, onClick = {}, Modifier.testTag("chip"))
            QuickAddChipButton("Apples", checked = true, Color.Green, Color.Green, onClick = {}, Modifier.testTag("ticked"))
            PillChip("Milk", onClick = {}, Modifier.testTag("pill"))
        }
        for (tag in listOf("chip", "pill")) {
            assertEquals(
                tag,
                null,
                compose
                    .onNodeWithTag(tag)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Selected),
            )
        }
        compose.onNodeWithTag("ticked").assertIsSelected()
    }

    /** A seasonal chip says its orange dot in words after its name, as iOS's label does; a plain chip only its name. */
    @Test
    fun `a seasonal chip reads its dot as Seasonal`() {
        show {
            QuickAddChipButton(
                "Asparagus",
                checked = false,
                accentColor = Color.Green,
                ink = Color.Green,
                onClick = {},
                Modifier.testTag("seasonal"),
                isSeasonal = true,
            )
            QuickAddChipButton(
                "Turkey",
                checked = false,
                accentColor = Color.Green,
                ink = Color.Green,
                onClick = {},
                Modifier.testTag("plain"),
            )
        }
        assertEquals(
            listOf("Asparagus, Seasonal"),
            compose
                .onNodeWithTag("seasonal")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            null,
            compose
                .onNodeWithTag("plain")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )
        compose.onNodeWithText("Asparagus").assertIsDisplayed()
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
    fun `a sheet whose safe area arrives while it slides up comes to rest below it`() {
        // A dialog window learns the status bar's inset a frame or two after it opens, while its sheet is already sliding
        // up. On the API 37 emulator the slide still ended where it was first aimed: large sheets under the status bar
        // (their Done, Cancel and Add couldn't be tapped) and medium ones too high.
        var detent by mutableStateOf<SheetDetent>(SheetDetent.Large)
        var inset by mutableStateOf(0f)
        compose.mainClock.autoAdvance = false
        show {
            key(detent) {
                val state = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), detent)
                LaunchedEffect(Unit) { state.show() }
                Box(Modifier.testTag("window").size(360.dp, 700.dp)) {
                    ClearlistSheetLayout(state, onDismiss = {}, topInset = inset) { Box(Modifier.testTag("content").fillMaxSize()) }
                }
            }
        }
        for (opened in listOf(SheetDetent.Large, SheetDetent.Medium)) {
            detent = opened
            inset = 0f
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(100)
            inset = with(compose.density) { 40.dp.toPx() }
            compose.mainClock.advanceTimeBy(2_000)
            val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
            val content = compose.onNodeWithTag("content").fetchSemanticsNode().boundsInRoot
            val expected = SheetGeometry(window.height, with(compose.density) { 40.dp.toPx() }).top(opened)
            assertEquals("$opened", expected, content.top - window.top, 1f)
        }
    }

    @Test
    fun `a sheet that can't grow rises above a keyboard by its height, never past the status bar`() {
        // iOS moves a `[.medium]` sheet (the name prompt) up over the keyboard; one with a large detent grows instead.
        var lift by mutableStateOf(0f)
        show {
            val state = rememberClearlistSheetState(listOf(SheetDetent.Medium))
            LaunchedEffect(Unit) { state.show() }
            Box(Modifier.testTag("window").size(360.dp, 700.dp)) {
                ClearlistSheetLayout(state, onDismiss = {}, topInset = 40f, lift = lift) {
                    Box(Modifier.testTag("content").fillMaxSize())
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val medium = SheetGeometry(window.height, 40f).top(SheetDetent.Medium)

        fun top() =
            compose
                .onNodeWithTag("content")
                .fetchSemanticsNode()
                .boundsInRoot.top - window.top
        val height =
            compose
                .onNodeWithTag("content")
                .fetchSemanticsNode()
                .boundsInRoot.height
        assertEquals(medium, top(), 1f)
        lift = 100f
        compose.waitForIdle()
        assertEquals(medium - 100f, top(), 1f)
        assertEquals(
            "it keeps its height",
            height,
            compose
                .onNodeWithTag("content")
                .fetchSemanticsNode()
                .boundsInRoot.height,
            1f,
        )
        lift = window.height
        compose.waitForIdle()
        assertEquals(40f, top(), 1f)
    }

    @Test
    fun `a sheet's window has no dim of its own and the theme's status bar icons from its first frame`() {
        // On the API 37 emulator the platform's 60% dim flashed for a frame as each sheet opened, and the dialog window
        // kept light (white) status bar icons over a light sheet's dim; iOS keeps them dark in light mode and light in
        // dark mode. Read as the sheet's content is first composed, before the window draws.
        var dark by mutableStateOf(false)
        val firstFrames = mutableListOf<Pair<Float, Boolean>>()
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
                key(dark) {
                    ClearlistBottomSheet(onDismissRequest = {}) {
                        val view = LocalView.current
                        var first by remember { mutableStateOf(true) }
                        SideEffect {
                            if (first) {
                                first = false
                                val window = (view.parent as DialogWindowProvider).window
                                val controller = WindowCompat.getInsetsController(window, view)
                                val darkIcons = controller.isAppearanceLightStatusBars && controller.isAppearanceLightNavigationBars
                                firstFrames += window.attributes.dimAmount to darkIcons
                            }
                        }
                        Box(Modifier.size(100.dp))
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        dark = true
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(listOf(0f to true, 0f to false), firstFrames)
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
