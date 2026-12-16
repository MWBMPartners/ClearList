package com.mwbm.clearlist.feature.listdetail

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * How the list screen behaves under touch and TalkBack: ticking (the checkbox, a swipe, the long-press menu), the
 * Collected group and Clear Collected, the More menu's sort and edit mode, dragging and TalkBack moves in edit mode,
 * the budget alert, adding, a viewer's copy, back, and iOS's accessibility identifiers (inventory §6).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ListDetailScreenTest {
    private companion object {
        const val ROBOLECTRIC_DEFAULT_SCREEN = "w320dp-h470dp"
    }

    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var added = true
    private val actions =
        ListDetailActions(
            onBack = { calls += "back" },
            toggle = { id -> calls += "toggle ${name(id)}" },
            reorder = { category, shown, from, to -> calls += "reorder ${category.raw} ${shown.map(::name)} $from $to" },
            setSortOrder = { calls += "sort ${it.label}" },
            setReordering = { calls += "reordering $it" },
            setCollectedExpanded = { calls += "expanded $it" },
            clearCollected = { calls += "clear" },
            saveBudget = { calls += "budget $it" },
            removeBudget = { calls += "remove budget" },
            addItem = { name, _, _ ->
                calls += "add $name"
                added
            },
            setFilter = { calls += "filter $it" },
            assign = { id, person -> calls += "assign ${name(id)} ${person?.name}" },
            assignToSomeoneElse = { id, person ->
                calls += "someone else ${name(id)} $person"
                true
            },
            clearAssignments = { calls += "clear assignments" },
        )

    /** A 30-item aisle (Produce), and the aisle after it (Bakery), for dragging on a list longer than the screen. */
    private val longAisle =
        (1..30).map { n ->
            ListItem(
                id = UUID.fromString("00000000-0000-4000-8000-%012d".format(900 + n)),
                name = "Item $n",
                category = AisleCategory.PRODUCE,
                sortOrder = n - 1,
                createdAt = Gallery.NOW,
            )
        }
    private val nextAisle =
        (1..6).map { n ->
            ListItem(
                id = UUID.fromString("00000000-0000-4000-8000-%012d".format(950 + n)),
                name = "Loaf $n",
                category = AisleCategory.BAKERY,
                sortOrder = n - 1,
                createdAt = Gallery.NOW,
            )
        }

    private val everything =
        Gallery.groceryItems + Gallery.lomlItems + Gallery.bigShopItems + Gallery.exampleItems + longAisle + nextAisle

    private fun name(id: UUID): String = everything.first { it.id == id }.name

    private var state by mutableStateOf(Gallery.state(Gallery.groceries, Gallery.groceryItems))

    private fun show(
        initial: ListDetailState = state,
        style: ClearlistStyle = ClearlistStyle.NATIVE,
        listState: LazyListState? = null,
    ) {
        state = initial
        compose.setContent {
            view = LocalView.current
            ClearlistTheme(style = style, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                    ListDetailScreen(state, actions, listState = listState ?: rememberLazyListState())
                }
            }
        }
    }

    private var view: View? = null

    /** What the screen's view last played (Robolectric records it). */
    private fun lastHaptic(): Int = shadowOf(checkNotNull(view)).lastHapticFeedbackPerformed()

    /** How far a finger goes before a drag starts: a dragged row trails the finger by this much. */
    private fun slop(): Float = ViewConfiguration.get(checkNotNull(view).context).scaledTouchSlop.toFloat()

    private fun row(text: String) = compose.onNodeWithText(text)

    private val budgetField = hasSetTextAction() and !hasTestTag("add-item")

    private fun hasEditableText(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun SemanticsNode.actionLabels(): List<String> = config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    @Test
    fun `Share opens Share List, reading Manage shared list once shared, and the header's people open it too`() {
        val shares = mutableListOf<String>()
        // Ledger, whose header names who it's shared with (Native's doesn't).
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                    ListDetailScreen(
                        state,
                        ListDetailActions(onShare = {
                            shares +=
                                "share"
                        }),
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Share list").performClick()
        state = Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Manage shared list").performClick()
        val people =
            compose.onNode(
                SemanticsMatcher("opens sharing") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "manage who it's shared with" },
            )
        people.performClick()
        assertEquals(listOf("share", "share", "share"), shares)
        // A template isn't shared (iOS hides the button).
        state = Gallery.state(Gallery.groceries.copy(isTemplate = true), Gallery.groceryItems)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithContentDescription("Share list").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `tapping an item's checkbox ticks it, and TalkBack reads its name and whether it's collected`() {
        show()
        compose
            .onNodeWithTag("item-toggle-Milk")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Milk")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not collected"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        assertEquals(listOf("toggle Milk"), calls)
    }

    @Test
    fun `swiping an item right collects it, and TalkBack offers Collect`() {
        show()
        assertEquals(listOf("Collect", "Cross Out"), row("Milk").fetchSemanticsNode().actionLabels())
        row("Milk").performTouchInput { swipeRight(startX = left + 10f, endX = left + 10f + 300.dp.toPx()) }
        compose.waitForIdle()
        assertEquals(listOf("toggle Milk"), calls)
    }

    @Test
    fun `tapping a row, or its menu's View Details, opens the item's details, and TalkBack says so`() {
        val opened = mutableListOf<String>()
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                    ListDetailScreen(state, ListDetailActions(toggle = { calls += "toggle" }, onOpenItem = { opened += it.name }))
                }
            }
        }
        // iOS reads the row as "Milk, details", apart from its checkbox, which reads the name alone.
        row("Milk").assertContentDescriptionEquals("Milk, details")
        assertTrue(row("Milk").fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
        row("Milk").performClick()
        row("Milk").performTouchInput { longClick() }
        compose.onNodeWithText("View Details").performClick()
        assertEquals(listOf("Milk", "Milk"), opened)
        assertTrue(calls.isEmpty())
    }

    /** F1: the long-press menu's Rename, with the pencil, right after View Details (ViewsListDetailView.swift:984). */
    @Test
    fun `a long press offers Rename right after View Details, which opens the item for renaming`() {
        val renamed = mutableListOf<String>()
        showWith(state, ListDetailActions(onOpenItem = {}, onRenameItem = { renamed += it.name }))
        row("Milk").performTouchInput { longClick() }
        val details =
            compose
                .onNodeWithText("View Details")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val rename =
            compose
                .onNodeWithText("Rename…")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val collected =
            compose
                .onNode(hasText("Collect") and hasAnyAncestor(isPopup()))
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Rename follows View Details: $details, $rename", rename > details)
        assertTrue("and comes before Collect: $rename, $collected", rename < collected)
        compose.onNodeWithText("Rename…").performClick()
        assertEquals(listOf("Milk"), renamed)
    }

    @Test
    fun `a view-only copy's menu has no Rename`() {
        showWith(
            Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers),
            ListDetailActions(onOpenItem = {}, onRenameItem = { calls += "rename" }),
        )
        row(Gallery.viewerItems.first().name).performTouchInput { longClick() }
        compose.onNodeWithText("View Details").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Rename…").fetchSemanticsNodes().isEmpty())
        assertTrue(calls.isEmpty())
    }

    /** F1: "Named from the link" with Rename in the undo toast's style (ViewsListDetailView.swift:3255-3279). */
    @Test
    fun `the link toast says Named from the link and its Rename names the item`() {
        val renamed = mutableListOf<String>()
        val milk = Gallery.groceryItems.first()
        showWith(state.copy(linkToastItem = milk), ListDetailActions(onRenameItem = { renamed += it.name }))
        compose.onNodeWithTag("link-toast").assertIsDisplayed()
        compose.onNodeWithText("Named from the link").assertIsDisplayed()
        compose
            .onNodeWithTag("link-toast-rename")
            .assertIsDisplayed()
            .assert(hasText("Rename"))
            .performClick()
        assertEquals(listOf(milk.name), renamed)

        state = state.copy(linkToastItem = null)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("link-toast").fetchSemanticsNodes().isEmpty())
    }

    private fun showWith(
        initial: ListDetailState,
        with: ListDetailActions,
    ) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) { ListDetailScreen(state, with) }
            }
        }
    }

    private val templateActions =
        ListDetailActions(onStartFromTemplate = { calls += "start" }, onSaveCopyAsTemplate = { calls += "copy" })

    @Test
    fun `on a template, Start List is the banner's alone, off while the template is empty`() {
        showWith(Gallery.state(Gallery.groceries.copy(isTemplate = true), Gallery.groceryItems), templateActions)
        // One Start List on the screen, in plain sight: More neither repeats it nor saves a copy.
        compose.onNodeWithText("Start List").assertIsEnabled().performClick()
        assertEquals(listOf("start"), calls)
        compose.onNodeWithContentDescription("More options").performClick()
        noMenuEntry("Start List…")
        assertTrue(compose.onAllNodesWithText("Save Copy as Template").fetchSemanticsNodes().isEmpty())

        state = Gallery.state(Gallery.groceries.copy(isTemplate = true), emptyList())
        compose.waitForIdle()
        compose.onNodeWithText("Start List").assertIsNotEnabled()
    }

    private val sharedActions =
        ListDetailActions(
            onSaveCopyAsTemplate = { calls += "copy" },
            onOpenActivity = { calls += "activity" },
            setAlertsMuted = { calls += "mute $it" },
        )

    @Test
    fun `a shared list's More ends with Activity and Mute Alerts, Unmute once muted, for a viewer too`() {
        showWith(Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers), sharedActions)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Save Copy as Template").assertIsDisplayed()
        compose.onNodeWithText("Activity").assertIsDisplayed()
        compose.onNodeWithText("Mute Alerts").performClick()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Activity").performClick()

        state = state.copy(alertsMuted = true)
        compose.onNodeWithContentDescription("More options").performClick()
        assertTrue(compose.onAllNodesWithText("Mute Alerts").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Unmute Alerts").performClick()
        assertEquals(listOf("mute true", "activity", "mute false"), calls)

        // A copy whose access ended still offers both (iOS shows them on any shared copy); a personal list neither.
        state = Gallery.state(Gallery.revokedCopy, Gallery.viewerItems)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Activity").assertIsDisplayed()
        compose.onNodeWithText("Mute Alerts").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        state = Gallery.state(Gallery.groceries, Gallery.groceryItems)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Save Copy as Template").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Activity").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Mute Alerts").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `Mute Alerts' answers show as iOS's toasts above the add bar, announced politely`() {
        showWith(Gallery.state(Gallery.viewerCopy.copy(shareRole = ShareRole.EDITOR), Gallery.viewerItems), sharedActions)
        for ((kind, message) in listOf(
            ListToast.Kind.ALERTS_MUTED to "Alerts muted for this list",
            ListToast.Kind.ALERTS_ON to "Alerts back on for this list",
            ListToast.Kind.ALERTS_FAILED to "Couldn't change alerts. Check your connection.",
        )) {
            state = state.copy(toast = ListToast(kind))
            compose.waitForIdle()
            compose
                .onNodeWithText(message)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
        state = state.copy(toast = null)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Alerts", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `on a list with items, More offers Save Copy as Template, and the copy shows its toast`() {
        showWith(Gallery.state(Gallery.groceries, Gallery.groceryItems), templateActions)
        compose.onNodeWithContentDescription("More options").performClick()
        noMenuEntry("Start List…")
        compose.onNodeWithText("Save Copy as Template").performClick()
        assertEquals(listOf("copy"), calls)

        state = state.copy(toast = ListToast(ListToast.Kind.TEMPLATE_SAVED, "Groceries"))
        compose.onNodeWithText("Saved Groceries as a template").assertIsDisplayed()

        // A view-only copy shows it too, above its footer; an empty list offers no copy.
        state =
            Gallery
                .state(
                    Gallery.viewerCopy,
                    Gallery.viewerItems,
                    members = Gallery.viewerMembers,
                ).copy(toast = ListToast(ListToast.Kind.TEMPLATE_SAVED, "Things"))
        compose.onNodeWithText("Saved Things as a template").assertIsDisplayed()
        state = Gallery.state(Gallery.groceries, emptyList())
        compose.onNodeWithContentDescription("More options").performClick()
        assertTrue(compose.onAllNodesWithText("Save Copy as Template").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a long press offers Collect, which ticks the item`() {
        show()
        row("Milk").performTouchInput { longClick() }
        compose.onNode(hasText("Collect") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf("toggle Milk"), calls)
    }

    @Test
    fun `the Collected group opens from its title, and Clear asks before clearing`() {
        show()
        compose.onNodeWithContentDescription("Show collected items").performClick()
        assertEquals(listOf("expanded true"), calls)

        state = Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true)
        compose.waitForIdle()
        row("Eggs").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide collected items").assertIsDisplayed()
        assertEquals(listOf("Uncollect"), row("Eggs").fetchSemanticsNode().actionLabels())

        compose.onNodeWithContentDescription("Clear 3 collected items").performClick()
        compose.onNodeWithText("Clear Collected Items?").assertIsDisplayed()
        compose.onNodeWithText("They're removed from this list. Items still to get stay put.").assertIsDisplayed()
        compose.onNodeWithText("Clear 3 Collected").performClick()
        assertEquals(listOf("expanded true", "clear"), calls)
    }

    @Test
    fun `More offers Clear Collected, Sort By with each order, Reorder Items and Set Budget`() {
        show()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Reorder Items").assertIsDisplayed()
        compose.onNodeWithText("Set Budget…").assertIsDisplayed()
        // The clears are last, on their own.
        compose.onNodeWithText("Clear Collected (3)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sort By").performScrollTo().performClick()
        compose.onNodeWithText("Date Added").assertIsDisplayed()
        compose.onNodeWithText("Name").performClick()
        assertEquals(listOf("sort Name"), calls)

        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Reorder Items").performClick()
        assertEquals(listOf("sort Name", "reordering true"), calls)
    }

    @Test
    fun `in edit mode a dragged grip reorders its aisle, TalkBack can move rows, and Done leaves`() {
        val items = Gallery.lomlItems.take(3)
        show(Gallery.state(Gallery.loml, items, reordering = true))
        val names = items.map { it.name }
        // "Thailand" dragged up past the two rows above it: iOS onMove from 2 to 0.
        compose.onNodeWithContentDescription("Reorder Thailand").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, -150.dp.toPx() / 20)) }
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("reorder other $names 2 0"), calls)

        // The dropped order shows at once, and stays as the store writes it.
        calls.clear()
        val moved = listOf(items[2], items[0], items[1]).mapIndexed { index, item -> item.copy(sortOrder = index) }
        state = Gallery.state(Gallery.loml, moved, reordering = true)
        compose.waitForIdle()
        val first = compose.onNodeWithContentDescription("Reorder Thailand").fetchSemanticsNode()
        assertEquals(listOf("Move Down"), first.actionLabels())
        val grip = compose.onNodeWithContentDescription("Reorder The play that goes wrong").fetchSemanticsNode()
        assertEquals(listOf("Move Up", "Move Down"), grip.actionLabels())
        compose.runOnUiThread { grip.config[SemanticsActions.CustomActions].first { it.label == "Move Down" }.action() }
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf("reorder other ${moved.map { it.name }} 1 3", "reordering false"), calls)
        // No swipe actions while reordering.
        assertTrue(row("Thailand").fetchSemanticsNode().actionLabels().isEmpty())
    }

    /**
     * iOS's `List` scrolls while a row is dragged near its edge (`.onMove`, ViewsListDetailView.swift:784-786): the
     * first row of a 30-item aisle, held at the bottom of a short window, stays under the finger as the list scrolls,
     * passes the rows that scroll in, and stops at the aisle's last row (the next aisle is still below). Dropped there,
     * it's last: iOS onMove from 0 to 30.
     */
    @Test
    @Config(qualifiers = "w402dp-h560dp")
    fun `a row held at the bottom edge scrolls a long aisle and drops last`() {
        val listState = LazyListState()
        show(Gallery.state(Gallery.groceries, longAisle + nextAisle, reordering = true), listState = listState)
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
        val grip = compose.onNodeWithContentDescription("Reorder Item 1")
        val start =
            grip
                .fetchSemanticsNode()
                .boundsInRoot.center.y
        // To 10 dp above the list's bottom edge, then held there.
        val edge = list.boundsInRoot.bottom - with(compose.density) { 10.dp.toPx() }
        grip.performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, (edge - start) / 20)) }
        }
        // Held: the test's clock runs until nothing moves.
        compose.waitForIdle()
        assertTrue("${listState.firstVisibleItemIndex}", listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
        // Stopped at the aisle's end, the next aisle still to come, the row under the finger (but for the touch slop).
        assertTrue(listState.canScrollForward)
        val held = grip.fetchSemanticsNode().boundsInRoot
        assertTrue("$held at $edge", edge in (held.top - slop())..(held.bottom + slop()))
        grip.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("reorder produce ${longAisle.map { it.name }} 0 30"), calls)
        // Shown last at once: only Move Up.
        assertEquals(listOf("Move Up"), grip.fetchSemanticsNode().actionLabels())
    }

    /**
     * Up as well (M12r): a row picked up near the bottom edge moves up without the list scrolling down under it, then
     * held at the top edge scrolls the list back up, stopping at the aisle's first row (its title still above), and
     * drops first.
     */
    @Test
    @Config(qualifiers = "w402dp-h560dp")
    fun `a row picked up near the bottom edge moves up without scrolling, and held at the top edge drops first`() {
        val listState = LazyListState(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 600)
        show(Gallery.state(Gallery.groceries, longAisle + nextAisle, reordering = true), listState = listState)
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
        val band = with(compose.density) { 48.dp.toPx() }
        // The lowest row whose grip shows, in the bottom edge's band.
        val name =
            longAisle.map { it.name }.last { name ->
                val grip = compose.onNodeWithContentDescription("Reorder $name").fetchSemanticsNode().boundsInRoot
                grip.height > 0f && grip.center.y < list.boundsInRoot.bottom - 2
            }
        val grip = compose.onNodeWithContentDescription("Reorder $name")
        val start = grip.fetchSemanticsNode().boundsInRoot
        assertTrue("$start in ${list.boundsInRoot}", start.bottom > list.boundsInRoot.bottom - band)
        val scrolled = listState.firstVisibleItemScrollOffset
        val lift = with(compose.density) { 12.dp.toPx() }
        grip.performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(0f, -lift / 6)) }
        }
        compose.waitForIdle()
        assertEquals(1 to scrolled, listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)

        // On to 10 dp below the list's top edge, and held there.
        val edge = list.boundsInRoot.top + with(compose.density) { 10.dp.toPx() }
        val finger = start.center.y - lift
        grip.performTouchInput { repeat(20) { moveBy(Offset(0f, (edge - finger) / 20)) } }
        // Held: the test's clock runs until nothing moves.
        compose.waitForIdle()
        assertTrue("${listState.firstVisibleItemScrollOffset}", listState.firstVisibleItemScrollOffset < scrolled)
        // Stopped at the aisle's first row, its title still above, the row under the finger (but for the touch slop).
        assertTrue(listState.canScrollBackward)
        val held = grip.fetchSemanticsNode().boundsInRoot
        assertTrue("$held at $edge", edge in (held.top - slop())..(held.bottom + slop()))
        grip.performTouchInput { up() }
        compose.waitForIdle()
        val from = longAisle.indexOfFirst { it.name == name }
        assertEquals(listOf("reorder produce ${longAisle.map { it.name }} $from 0"), calls)
        assertEquals(listOf("Move Down"), grip.fetchSemanticsNode().actionLabels())
    }

    @Test
    fun `in edit mode the Collected group's rows don't swipe either`() {
        show(Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true, reordering = true))
        assertTrue(row("Eggs").fetchSemanticsNode().actionLabels().isEmpty())
        compose.onNodeWithContentDescription("Reorder Milk").assertIsDisplayed()
    }

    /**
     * On Robolectric's default screen: on the class's taller one, a dialog holding a text field never lets Compose go
     * idle (any text field, a stock Material one too; checked on its own).
     */
    @Test
    @Config(qualifiers = ROBOLECTRIC_DEFAULT_SCREEN)
    fun `the budget banner opens Set Budget, which saves what was typed or removes the budget`() {
        show(Gallery.state(Gallery.groceries, Gallery.pricedItems))
        compose.onNodeWithText("Tap to set a budget").performClick()
        compose.onNodeWithText("Set Budget").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Enter a spending target for this list. Your estimated spend shows against it at the top of the list " +
                    "and in Shopping Mode.",
            ).assertIsDisplayed()
        compose.onNode(budgetField).performTextInput("12.50")
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("budget 12.50"), calls)

        state = Gallery.state(Gallery.groceries.copy(budget = 40.0), Gallery.pricedItems)
        compose.waitForIdle()
        compose.onNodeWithText("of £40.00 budget").performClick()
        compose.onNode(budgetField).assert(hasEditableText("40.00"))
        compose.onNodeWithText("Remove Budget").performClick()
        assertEquals(listOf("budget 12.50", "remove budget"), calls)
    }

    @Test
    fun `typing an item and pressing Done adds it and clears the field, and a refused add keeps the text`() {
        show()
        compose.onNodeWithTag("add-item").performTextInput("Bread")
        compose.onNodeWithTag("add-item").performImeAction()
        compose.onNodeWithTag("add-item").assert(hasEditableText(""))
        added = false
        compose.onNodeWithTag("add-item").performTextReplacement("   ")
        compose.onNodeWithTag("add-item").performImeAction()
        compose.onNodeWithTag("add-item").assert(hasEditableText("   "))
        assertEquals(listOf("add Bread", "add    "), calls)
    }

    @Test
    fun `a view-only copy has the viewer footer instead of the add bar, and no swipe or menu actions`() {
        show(Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers))
        compose.onNodeWithText("View only — ask the owner for edit access").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
        val node = row("Thailand").fetchSemanticsNode()
        assertTrue(node.actionLabels().isEmpty())
        assertTrue(node.config.getOrNull(SemanticsActions.OnLongClick) == null)
        compose.onNodeWithText("4 items · Shared with Aleesha").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        assertTrue(compose.onAllNodesWithText("Reorder Items").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Set Budget…").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Sort By").assertIsDisplayed()
    }

    @Test
    fun `made a viewer while the list is open, the add bar gives way to the viewer footer, and comes back for an editor`() {
        val editor = Gallery.viewerCopy.copy(shareRole = ShareRole.EDITOR)
        val members = listOf(ListMember("aleesha", "owner", "Aleesha"), ListMember(Gallery.ME, "editor", "Xavi"))
        show(Gallery.state(editor, Gallery.viewerItems, members = members))
        compose.onNodeWithTag("add-item").assertIsDisplayed()
        assertTrue(row("Thailand").fetchSemanticsNode().actionLabels().isNotEmpty())

        state = Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers)
        compose.waitForIdle()
        compose.onNodeWithText("View only — ask the owner for edit access").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
        assertTrue(row("Thailand").fetchSemanticsNode().actionLabels().isEmpty())
        // The tick no longer ticks, as iOS's `toggleCheck` refuses a view-only copy.
        compose.onNodeWithTag("item-toggle-Thailand").performClick()
        assertTrue(calls.isEmpty())

        state = Gallery.state(editor, Gallery.viewerItems, members = members)
        compose.waitForIdle()
        compose.onNodeWithTag("add-item").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("View only — ask the owner for edit access").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a copy whose access ended reads as view-only, still with Manage shared list, and names nobody`() {
        val shares = mutableListOf<String>()
        val revoked = Gallery.viewerCopy.copy(shareRole = ShareRole.REVOKED, isArchived = true)
        state = Gallery.state(revoked, Gallery.viewerItems)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                    ListDetailScreen(
                        state,
                        ListDetailActions(onShare = {
                            shares +=
                                "share"
                        }),
                    )
                }
            }
        }
        compose.onNodeWithText("View only — ask the owner for edit access").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
        // The engine forgot its members: Ledger's "With …" line has nobody to name.
        assertTrue(compose.onAllNodesWithText("With", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Manage shared list").performClick()
        assertEquals(listOf("share"), shares)
    }

    @Test
    fun `someone shopping shows iOS's banner, read as one sentence, and it goes when they stop`() {
        show(Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers))
        assertTrue(compose.onAllNodesWithText("is shopping now", substring = true).fetchSemanticsNodes().isEmpty())

        state = Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers, shoppers = listOf("Aleesha"))
        compose.waitForIdle()
        // One stop for TalkBack: the cart glyph says nothing, the sentence is the banner's.
        val banner =
            compose.onNode(
                hasText("Aleesha is shopping now") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = false,
            )
        banner.assertIsDisplayed()
        val merged = banner.fetchSemanticsNode()
        assertEquals(listOf("Aleesha is shopping now"), merged.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
        assertTrue(merged.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty())

        state =
            Gallery.state(
                Gallery.viewerCopy,
                Gallery.viewerItems,
                members = Gallery.viewerMembers,
                shoppers = listOf("Aleesha", "Sam", "Jo"),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Aleesha and 2 others are shopping now").assertIsDisplayed()

        state = Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("is shopping now", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a template shows its banner and keeps its ticked items, with no Clear`() {
        show(Gallery.state(Gallery.groceries.copy(isTemplate = true), Gallery.groceryItems))
        compose.onNodeWithText("Template").assertIsDisplayed()
        compose.onNodeWithText("Edit it here. Starting a list copies these items.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithContentDescription("Clear 3 collected items").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `back goes back, and the title is a heading`() {
        show(Gallery.state(Gallery.loml, Gallery.lomlItems))
        compose
            .onNodeWithText("Things to do with the LOML")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), calls)
    }

    @Test
    fun `aisle titles read as headings with their counts, and an empty list says so`() {
        show(Gallery.state(Gallery.groceries, Gallery.bigShopItems, sortOrder = ItemSortOrder.CATEGORY))
        compose.onNodeWithContentDescription("Produce").assertIsDisplayed()
        compose.onNodeWithText("Bananas").assertIsDisplayed()
        state = Gallery.state(Gallery.loml, emptyList<ListItem>())
        compose.waitForIdle()
        compose.onNodeWithText("Your list is empty").assertIsDisplayed()
        compose.onNodeWithText("Tap below to start adding items").assertIsDisplayed()

        // A view-only member has no add bar to be pointed at (house style 16).
        state = Gallery.state(Gallery.viewerCopy, emptyList<ListItem>(), members = Gallery.viewerMembers)
        compose.waitForIdle()
        compose.onNodeWithText("Your list is empty").assertIsDisplayed()
        compose.onNodeWithText("View only — ask the owner for edit access").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Tap below to start adding items").fetchSemanticsNodes().isEmpty())
    }

    // Who's getting what (M9a)

    private val example = Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household)

    /** An entry of the open menu (a popup), not the row or chip with the same name behind it. */
    private fun menuEntry(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(isPopup()))

    private fun menuEntries(vararg titles: String) = titles.forEach { menuEntry(it).assertIsDisplayed() }

    private fun noMenuEntry(title: String) =
        assertTrue(compose.onAllNodes(hasText(title) and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())

    private fun dialogButton(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(isDialog()))

    @Test
    fun `an open item's person button reads whose it is and gives it to whoever is picked`() {
        show(example)

        val empty = compose.onNodeWithTag("assign-Balloons")
        empty.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Who's getting Balloons")))
        empty.assert(SemanticsMatcher("its hint") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "choose who's getting it" })
        compose
            .onNodeWithTag("assign-Order the cake")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Order the cake: Sam")))
        compose
            .onNodeWithTag("assign-Book the hall")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Book the hall: You")))
        // A collected item has none.
        assertTrue(compose.onAllNodesWithTag("assign-Send invites").fetchSemanticsNodes().isEmpty())

        empty.performClick()
        menuEntries("I'll Get It", "Give To", "Sam", "Jo", "Someone Else…")
        // Nobody has it, so there's no Nobody.
        noMenuEntry("Nobody")
        menuEntry("Sam").performClick()
        assertEquals(listOf("assign Balloons Sam"), calls)

        compose.onNodeWithTag("assign-Book the hall").performClick()
        // Already the user's: no I'll Get It, and Nobody takes it back.
        noMenuEntry("I'll Get It")
        menuEntry("Nobody").performClick()
        assertEquals("assign Book the hall null", calls.last())
    }

    @Test
    fun `a to-do list offers I'll Do It`() {
        show(
            Gallery.state(
                Gallery.example.copy(listType = com.mwbm.clearlist.core.model.ListType.TODO),
                Gallery.exampleItems,
                household = Gallery.household,
            ),
        )
        compose.onNodeWithTag("assign-Balloons").performClick()
        menuEntry("I'll Do It").performClick()
        assertEquals(listOf("assign Balloons You"), calls)
    }

    /** On Robolectric's default screen, as the budget alert's test: there a dialog with a text field lets Compose go idle. */
    @Test
    @Config(qualifiers = ROBOLECTRIC_DEFAULT_SCREEN)
    fun `Someone Else asks for a name, and the item goes to them`() {
        show(example)

        // The first aisle's item, as the short screen shows only it.
        compose.onNodeWithTag("assign-Order the cake").performClick()
        menuEntry("Someone Else…").performClick()
        // The alert is "Add Someone", as Share Out's is (FL2-L14); the menu row still names the choice.
        compose.onNodeWithText("Add Someone").assertIsDisplayed()
        compose.onNodeWithText("For someone without ClearList, like a child. Everyone on the list sees the name.").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and !hasTestTag("add-item")).performTextInput("Kim")
        assertTrue(lastHaptic() != HapticFeedbackConstants.CLOCK_TICK)
        dialogButton("Add").performClick()

        assertEquals(listOf("someone else Order the cake Kim"), calls)
        assertTrue(compose.onAllNodesWithText("Add Someone").fetchSemanticsNodes().isEmpty())
        // Given out with the light haptic, as the menu's own choices are (iOS `assign`, ViewsListDetailView.swift:1465-1469).
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, lastHaptic())
    }

    @Test
    fun `a long press offers Who's Getting It, with the same choices`() {
        show(example)

        row("Balloons").performTouchInput { longClick() }
        menuEntry("Who's Getting It").performClick()
        menuEntries("I'll Get It", "Sam", "Jo", "Someone Else…")
        menuEntry("Jo").performClick()
        assertEquals(listOf("assign Balloons Jo"), calls)
    }

    @Test
    fun `the people filter bar reads each chip, picks its filter, and picking it again shows everyone`() {
        show(example)

        compose.onNodeWithTag("people-filter").assertIsDisplayed()
        val everyone = compose.onNodeWithContentDescription("Everyone, 3")
        everyone.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithContentDescription("You, 0/1").assertIsDisplayed()
        compose.onNodeWithContentDescription("Sam, 0/1").performClick()
        assertEquals(listOf("filter Person(key=n:sam)"), calls)

        state = Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household, filter = PersonFilter.Person("n:sam"))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Sam, 0/1").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithContentDescription("Sam, 0/1").performClick()
        assertEquals("filter Everyone", calls.last())
        compose.onNodeWithContentDescription("Up for Grabs, 1").performClick()
        assertEquals("filter Nobody", calls.last())
    }

    @Test
    fun `the list shows from the top when the people filter changes, as iOS's List does`() {
        // Sam's items start at the Frozen aisle, low on the full list.
        val items = Gallery.bigShopItems.map { if (it.name == "Frozen peas" || it.name == "Olive oil") it.copy(assignedTo = "Sam") else it }
        show(Gallery.state(Gallery.groceries, items, household = Gallery.household, filter = PersonFilter.Person("n:sam")))
        row("Frozen peas").assertIsDisplayed()

        state = Gallery.state(Gallery.groceries, items, household = Gallery.household)
        compose.waitForIdle()
        // The first aisle's first row, not Sam's first aisle kept at the top with the rows above it scrolled off.
        row("Bananas").assertIsDisplayed()
    }

    @Test
    fun `on a to-do list each done job is a star and whoever has done most wears the crown`() {
        show(
            Gallery.state(
                Gallery.example.copy(listType = com.mwbm.clearlist.core.model.ListType.TODO),
                Gallery.exampleItems,
                household = Gallery.household,
            ),
        )

        compose.onNodeWithText("👑 Jo").assertIsDisplayed()
        compose.onNodeWithText("⭐️1/1").assertIsDisplayed()
        compose.onNodeWithContentDescription("Leader, Jo, stars 1/1").assertIsDisplayed()
        compose.onNodeWithContentDescription("Sam, stars 0/1").assertIsDisplayed()
    }

    @Test
    fun `More offers Clear Who's Getting What once anything is someone's, and asks first`() {
        show(Gallery.state(Gallery.example, Gallery.exampleItems.map { it.copy(assignedTo = null) }, household = Gallery.household))
        compose.onNodeWithContentDescription("More options").performClick()
        noMenuEntry("Clear Who's Getting What")
        assertTrue(compose.onAllNodesWithTag("people-filter").fetchSemanticsNodes().isEmpty())
        menuEntry("Sort By").assertIsDisplayed()
    }

    @Test
    fun `Clear Who's Getting What asks first, then clears`() {
        show(example)

        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Clear Who's Getting What").performScrollTo().performClick()
        compose.onNodeWithText("Clear Who's Getting What?").assertIsDisplayed()
        compose.onNodeWithText("Every item goes back to nobody. Items stay on the list.").assertIsDisplayed()
        assertTrue(calls.isEmpty())
        dialogButton("Clear").performClick()
        assertEquals(listOf("clear assignments"), calls)
    }

    @Test
    fun `nobody to give items to on a personal list, or a view-only copy, shows no person buttons`() {
        show(Gallery.state(Gallery.groceries, Gallery.groceryItems))
        assertTrue(compose.onAllNodesWithTag("assign-Milk").fetchSemanticsNodes().isEmpty())

        state =
            Gallery.state(
                Gallery.viewerCopy,
                Gallery.viewerItems.map {
                    it.copy(assignedTo = "Aleesha", assignedToUserId = "aleesha")
                },
                members = Gallery.viewerMembers,
            )
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("assign-Thailand").fetchSemanticsNodes().isEmpty())
        // The viewer still sees whose each item is, and can filter by them.
        compose.onNodeWithTag("people-filter").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        noMenuEntry("Clear Who's Getting What")
    }

    // More ▸ Scan Receipt (found by the parity audit, iteration 116)

    @Test
    fun `More offers Scan Receipt on a grocery list after Import Recipe, not on another kind of list or a view-only copy`() {
        var scans = 0
        val menuActions = ListDetailActions(onImportRecipe = {}, onScanReceipt = { scans++ })
        var screen by mutableStateOf(Gallery.state(Gallery.groceries, Gallery.groceryItems))
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) { ListDetailScreen(screen, menuActions) }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        // iOS's order: Import Recipe, Scan Receipt, then the budget (ViewsListDetailView.swift:988-1001).
        val entries =
            compose
                .onAllNodes(hasAnyAncestor(isPopup()) and (hasText("Import Recipe…") or hasText("Scan Receipt…") or hasText("Set Budget…")))
                .fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.Text].first().text }
        assertEquals(listOf("Import Recipe…", "Scan Receipt…", "Set Budget…"), entries)
        menuEntry("Scan Receipt…").performClick()
        assertEquals(1, scans)

        // A to-do list has none; nor has a view-only copy (the menu stays open as the list changes under it).
        screen = Gallery.state(Gallery.loml, Gallery.lomlItems)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Import Recipe…").assertExists()
        noMenuEntry("Scan Receipt…")
        screen = Gallery.state(Gallery.viewerCopy.copy(listType = ListType.GROCERY), Gallery.sharedLomlItems)
        compose.waitForIdle()
        menuEntry("Sort By").assertExists()
        noMenuEntry("Import Recipe…")
        noMenuEntry("Scan Receipt…")
        assertEquals(1, scans)
    }
}
