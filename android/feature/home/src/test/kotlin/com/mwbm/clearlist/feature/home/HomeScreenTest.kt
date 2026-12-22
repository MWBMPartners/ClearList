package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.HomeContent
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.TimeZone

/**
 * The Lists screen's behaviour in the styles (iOS `HomeView`): what each tap, swipe, long press and dialog asks for,
 * the iOS identifiers (`list-{name}`, `new-list`, `undo-delete`, inventory §6) and the TalkBack labels iOS gives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    /** Every action asked for, in order, as "action:list". */
    private val asked = mutableListOf<String>()
    private var style by mutableStateOf(ClearlistStyle.NATIVE)
    private var state by mutableStateOf(HomeSamples.state())
    private var quickAddResult = true

    private fun record(name: String) = { list: ClearList -> asked += "$name:${list.name}" }

    private val actions =
        HomeActions(
            onSearch = { asked += "search:$it" },
            onOpenList = record("open"),
            onNewList = { asked += "newList" },
            onShowArchive = { asked += "archive sheet" },
            onShowSettings = { asked += "settings" },
            onTogglePin = record("pin"),
            onTogglePermanent = record("permanent"),
            onArchive = { list, reason -> asked += "archive:${list.name}:$reason" },
            onRename = { list, name -> asked += "rename:${list.name}:$name" },
            onClearCollected = record("clearCollected"),
            onDelete = record("delete"),
            onUndoDelete = { asked += "undo" },
            onBuyAgain = { asked += "buyAgain:${it.storeName}" },
            onDismissBuyAgain = { asked += "dismissBuyAgain:${it.storeName}" },
            onDismissNudge = record("dismissNudge"),
            onDismissTrip = { asked += "dismissTrip:${it.destination}" },
            onQuickAdd = { name, list ->
                asked += "quickAdd:$name:${list.name}"
                quickAddResult
            },
            onChooseQuickAddList = record("quickAddList"),
        )

    private fun show(initial: ClearlistStyle = ClearlistStyle.NATIVE) {
        style = initial
        compose.setContent {
            ClearlistTheme(style = style, darkMode = false) {
                // Prompts in place of a dialog window: Robolectric never lets a text field in one settle.
                CompositionLocalProvider(LocalPromptWindow provides PromptWindow { _, content -> content() }) {
                    HomeFrame(state, actions, iPhoneSafeArea = false)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun row(name: String) = compose.onNodeWithTag(listTag(name))

    private fun customActions(name: String): List<String> =
        row(name)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .map { it.label }

    private fun runCustomAction(
        name: String,
        label: String,
    ) {
        val action = row(name).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnIdle { action.action() }
    }

    private val seed get() = HomeSamples.seed()

    /** Whether some node (a row merges its words) says [text]. */
    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `every list row has iOS's identifier and opens its list`() {
        show()
        for (name in listOf("Groceries", "Generic packing", StyleGallery.LOVED_NAME, "Example")) row(name).assertIsDisplayed()
        row("Example").performClick()
        assertEquals(listOf("open:Example"), asked)
    }

    @Test
    fun `swiping right offers Pin and Make Permanent, left Delete and Archive, and TalkBack offers all four`() {
        show()
        assertEquals(listOf("Unpin", "Make Permanent", "Delete", "Archive"), customActions("Groceries"))
        assertEquals(listOf("Pin", "Make Permanent", "Delete", "Archive"), customActions("Example"))
        runCustomAction("Example", "Pin")
        runCustomAction("Example", "Make Permanent")
        runCustomAction("Example", "Delete")
        assertEquals(listOf("pin:Example", "permanent:Example", "delete:Example"), asked)
    }

    @Test
    fun `a permanent list can't be swiped away, and a view-only copy can't be locked`() {
        val lists = seed
        val changed =
            lists.lists.map {
                when (it.name) {
                    "Example" -> it.copy(isPermanent = true)
                    "Groceries" -> it.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT, shareRole = ShareRole.VIEWER)
                    else -> it
                }
            }
        state = HomeSamples.state(seed = lists.copy(lists = changed), scope = ACCOUNT)
        show()
        assertEquals(listOf("Pin", "Remove Permanent"), customActions("Example"))
        assertEquals(listOf("Unpin", "Delete", "Archive"), customActions("Groceries"))
        // Nor renamed, made permanent or cleared from its menu.
        row("Groceries").performTouchInput { longClick() }
        compose.waitForIdle()
        for (absent in listOf("Rename…", "Make Permanent", "Clear Collected (3)")) {
            assertTrue(absent, compose.onAllNodes(hasText(absent) and hasAnyAncestorTag(ROW_MENU_TAG)).fetchSemanticsNodes().isEmpty())
        }
        compose.onNode(hasText("Unpin") and hasAnyAncestorTag(ROW_MENU_TAG)).assertExists()
    }

    @Test
    fun `a full swipe left deletes at once, and a short one reveals Delete to tap`() {
        show()
        row("Example").performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f) }
        compose.waitForIdle()
        assertEquals(listOf("delete:Example"), asked)
        row(StyleGallery.LOVED_NAME).performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 120.dp.toPx()) }
        compose.waitForIdle()
        assertEquals(listOf("delete:Example"), asked)
        // Delete is the outermost button, at the trailing edge.
        row(StyleGallery.LOVED_NAME).performTouchInput { click(centerRight.copy(x = right - 10f)) }
        compose.waitForIdle()
        assertEquals(listOf("delete:Example", "delete:${StyleGallery.LOVED_NAME}"), asked)
        // A full swipe right pins.
        row("Example").performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f) }
        compose.waitForIdle()
        assertEquals("pin:Example", asked.last())
    }

    @Test
    fun `swiping Archive asks for a reason, and each choice archives with it`() {
        show()
        runCustomAction("Example", "Archive")
        compose.onNodeWithText("Archive “Example”?").assertIsDisplayed()
        compose.onNodeWithText("Choose a reason (optional) — helps you organise your archive.").assertIsDisplayed()
        compose.onNodeWithText("Seasonal").performClick()
        compose.waitForIdle()
        assertEquals(listOf("archive:Example:Seasonal"), asked)

        runCustomAction("Example", "Archive")
        compose.onNode(hasText("Archive") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
        compose.waitForIdle()
        runCustomAction("Example", "Archive")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(listOf("archive:Example:Seasonal", "archive:Example:null"), asked)
        assertTrue(compose.onAllNodesWithTag(DIALOG_TAG).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a long press offers iOS's menu, and Rename saves the new name`() {
        show()
        row("Groceries").performTouchInput { longClick() }
        compose.waitForIdle()
        for (entry in listOf("Rename…", "Unpin", "Make Permanent", "Clear Collected (3)", "Archive", "Delete")) {
            compose.onNode(hasText(entry) and hasAnyAncestorTag(ROW_MENU_TAG)).assertExists()
        }
        compose.onNodeWithText("Rename…").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rename List").assertIsDisplayed()
        compose.onNodeWithTag(RENAME_FIELD_TAG).assertTextEquals("Groceries")
        compose.onNodeWithTag(RENAME_FIELD_TAG).performTextReplacement("Weekly shop")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("rename:Groceries:Weekly shop"), asked)
    }

    @Test
    fun `a prompt for a list sync has deleted goes, and one for a list still here stays`() {
        // iOS `dropUnavailableListReferences` (ViewsHomeView.swift:1313-1327).
        val lists = seed
        val withoutGroceries = lists.copy(lists = lists.lists.filter { it.name != "Groceries" })
        show()
        row("Groceries").performTouchInput { longClick() }
        compose.onNodeWithText("Rename…").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rename List").assertIsDisplayed()
        state = HomeSamples.state(seed = withoutGroceries)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Rename List").fetchSemanticsNodes().isEmpty())

        row("Example").performTouchInput { longClick() }
        compose.onNodeWithText("Rename…").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(RENAME_FIELD_TAG).assertTextEquals("Example")
        // Another list going leaves it up.
        state = HomeSamples.state(seed = withoutGroceries.copy(lists = withoutGroceries.lists.filter { it.name == "Example" }))
        compose.waitForIdle()
        compose.onNodeWithText("Rename List").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("rename:Example:Example"), asked)
    }

    @Test
    fun `Clear Collected asks first, naming how many go`() {
        show()
        row("Groceries").performTouchInput { longClick() }
        compose.onNodeWithText("Clear Collected (3)").performClick()
        compose.onNodeWithText("Clear Collected Items from “Groceries”?").assertIsDisplayed()
        compose.onNodeWithText("Items you still need stay on the list.").assertIsDisplayed()
        compose.onNodeWithText("Clear 3 Collected").performClick()
        compose.waitForIdle()
        assertEquals(listOf("clearCollected:Groceries"), asked)
    }

    @Test
    fun `a list with nothing collected and a permanent list offer less`() {
        val lists = seed
        state =
            HomeSamples.state(seed = lists.copy(lists = lists.lists.map { if (it.name == "Example") it.copy(isPermanent = true) else it }))
        show()
        row("Example").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNode(hasText("Remove Permanent") and hasAnyAncestorTag(ROW_MENU_TAG)).assertExists()
        for (absent in listOf("Archive", "Delete")) {
            assertTrue(absent, compose.onAllNodes(hasText(absent) and hasAnyAncestorTag(ROW_MENU_TAG)).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(compose.onAllNodes(hasText("Clear Collected", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `the Undo bar names the list, has iOS's identifier and undoes`() {
        val lists = seed
        val example = lists.lists.first { it.name == "Example" }
        state =
            HomeSamples.state(
                seed = lists,
                hidden = setOf(example.id),
                pending = ListDeleter.Pending(example, ListDeleter.message(example)),
            )
        show()
        assertTrue(compose.onAllNodesWithTag(listTag("Example")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Deleted “Example”").assertIsDisplayed()
        // TalkBack hears iOS's announcement.
        compose.onNodeWithContentDescription("Deleted “Example”. Undo available.").assertExists()
        compose.onNodeWithTag("undo-delete").performClick()
        assertEquals(listOf("undo"), asked)
    }

    @Test
    fun `the toolbar's buttons carry iOS's labels, the archive only once something is archived`() {
        show()
        compose.onNodeWithContentDescription("Archive (1)").performClick()
        compose.onNodeWithContentDescription("Settings").performClick()
        assertEquals(listOf("archive sheet", "settings"), asked)

        val lists = seed
        state = HomeSamples.state(seed = lists.copy(lists = lists.lists.filter { !it.isArchived }))
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasContentDescription("Archive (", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `New list is Native's button, Compact's toolbar plus and foot row, the empty state's call to action`() {
        show()
        compose.onNodeWithTag(NEW_LIST_TAG).assertTextEquals("New List").performClick()
        style = ClearlistStyle.COMPACT
        compose.waitForIdle()
        val compact = compose.onAllNodesWithTag(NEW_LIST_TAG).fetchSemanticsNodes()
        assertEquals(2, compact.size)
        compose.onNodeWithContentDescription("New List").performClick()
        state = HomeSamples.empty
        style = ClearlistStyle.LEDGER
        compose.waitForIdle()
        compose.onNodeWithText("No Lists Yet").assertIsDisplayed()
        compose.onNodeWithText("Make a list for your shopping, a trip or anything else.").assertIsDisplayed()
        compose.onNodeWithTag(NEW_LIST_TAG).assertTextEquals("New List").performClick()
        assertEquals(listOf("newList", "newList", "newList"), asked)
    }

    @Test
    fun `the search field searches, and a search with nothing found says so`() {
        show()
        compose.onNodeWithTag(SEARCH_TAG).performTextInput("xyz")
        assertEquals(listOf("search:xyz"), asked)
        state = HomeSamples.state(query = "xyz")
        compose.waitForIdle()
        compose.onNodeWithText("No Results for “xyz”").assertIsDisplayed()
        compose.onNodeWithText("Try a different list name or item.").assertIsDisplayed()

        state = HomeSamples.state(query = "in")
        compose.waitForIdle()
        compose.onNodeWithText("Items in Lists".uppercase(Locale.ROOT)).assertIsDisplayed()
        compose.onNodeWithText("Send invites").assertIsDisplayed()
        // The header isn't shown while searching.
        assertTrue(compose.onAllNodes(hasText("to get across", substring = true)).fetchSemanticsNodes().isEmpty())
        row("Example").performClick()
        assertEquals("open:Example", asked.last())
    }

    @Test
    fun `while something typed is edited, the search field's clear button empties it`() {
        // UIKit's search field draws its clear button while editing (iOS `.searchable`, ViewsHomeView.swift:239).
        show()
        assertTrue(compose.onAllNodesWithTag(SEARCH_CLEAR_TAG).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag(SEARCH_TAG).performTextInput("in")
        state = HomeSamples.state(query = "in")
        compose.waitForIdle()
        compose
            .onNodeWithTag(SEARCH_CLEAR_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Clear text")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(listOf("search:in", "search:"), asked)

        // The keyboard's Search key ends the editing: the text stays, the clear button goes.
        compose.onNodeWithTag(SEARCH_TAG).performImeAction()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(SEARCH_CLEAR_TAG).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `rows say what's left in each style's words, with iOS's TalkBack labels`() {
        show(ClearlistStyle.LEDGER)
        // Ages as iOS's abbreviated relative formatter says them in British English (see HomeSamples for the times).
        for (age in listOf("1 hr ago", "6 days ago", "5 mo ago")) assertTrue(age, shows(age))
        style = ClearlistStyle.TINT
        compose.waitForIdle()
        for (line in listOf("1 to get", "Nothing yet", "8 to do", "4 left")) assertTrue(line, shows(line))
        assertEquals(2, compose.onAllNodes(hasContentDescription("Pinned")).fetchSemanticsNodes().size)
        style = ClearlistStyle.SOFT
        compose.waitForIdle()
        for (line in listOf("Good afternoon", "Your Lists", "1 item", "Empty", "0/8", "0/4")) assertTrue(line, shows(line))
        style = ClearlistStyle.COMPACT
        compose.waitForIdle()
        assertTrue(shows("13 open"))
        compose.onNode(hasContentDescription("0 to get")).assertExists()
        compose.onNode(hasContentDescription("8 to get")).assertExists()
        style = ClearlistStyle.NATIVE
        compose.waitForIdle()
        assertTrue(shows("13 items to get across 4 lists"))
    }

    @Test
    fun `a shared list's row says so`() {
        val lists = seed
        val shared =
            lists.lists.map {
                if (it.name ==
                    "Example"
                ) {
                    it.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT, shareRole = ShareRole.EDITOR)
                } else {
                    it
                }
            }
        val example = shared.first { it.name == "Example" }
        state = HomeSamples.state(seed = lists.copy(lists = shared), scope = ACCOUNT).copy(otherMembers = mapOf(example.id to "Aleesha"))
        show(ClearlistStyle.TINT)
        assertTrue(shows("4 left · with Aleesha"))
        style = ClearlistStyle.LEDGER
        compose.waitForIdle()
        assertTrue(shows("Shared · 5 mo ago"))
        style = ClearlistStyle.NATIVE
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Shared")).assertExists()
    }

    @Test
    fun `Compact's quick add adds to the chosen list, empties itself when something was added, and offers every list`() {
        show(ClearlistStyle.COMPACT)
        val field = compose.onNodeWithContentDescription("Quick add to Groceries")
        field.performTextInput("Milk")
        field.performImeAction()
        compose.waitForIdle()
        assertEquals(listOf("quickAdd:Milk:Groceries"), asked)
        assertEquals("", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        quickAddResult = false
        field.performTextInput("Eggs")
        field.performImeAction()
        compose.waitForIdle()
        assertEquals("Eggs", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        compose.onNodeWithContentDescription("Add to Groceries").performClick()
        compose.onNode(hasText("Example") and hasAnyAncestor(isPopup())).performClick()
        assertEquals("quickAddList:Example", asked.last())
    }

    @Test
    fun `the cards open, dismiss and archive as iOS's do`() {
        val lists = seed
        val receipt = Receipt(storeName = "Tesco", receiptDate = HomeSamples.now, total = 10.0)
        val trip = DetectedTrip(destination = "Lisbon", startDate = HomeSamples.now, endDate = HomeSamples.now)
        state = HomeSamples.state(seed = lists, cards = HomeCards(receipt, trip, listOf(lists.groceries)))
        show()
        compose.onNodeWithText("Buy Again").performClick()
        compose.onNodeWithContentDescription("Dismiss Buy Again").performClick()
        compose.onNodeWithText("Trip to Lisbon detected!").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss trip suggestion").performClick()
        compose.onNodeWithText("Groceries is done!").assertIsDisplayed()
        compose.onNodeWithText("All 4 items checked off").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        // F3 §6: the card has said why, so Archive files the list as Completed at once, with no reason dialog.
        compose.onNode(hasText("Archive") and hasAnyAncestorNotTag(ROW_MENU_TAG)).performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Archive “Groceries”?")).fetchSemanticsNodes().isEmpty())
        assertEquals(
            listOf(
                "buyAgain:Tesco",
                "dismissBuyAgain:Tesco",
                "dismissTrip:Lisbon",
                "dismissNudge:Groceries",
                "dismissNudge:Groceries",
                "archive:Groceries:Completed",
            ),
            asked,
        )
    }

    @Test
    @Config(qualifiers = HOME_QUALIFIERS, fontScale = 2f)
    fun `at large text the cards scroll away with the lists, and step aside for a search`() {
        val lists = seed
        val receipt = Receipt(storeName = "Tesco", receiptDate = HomeSamples.now, total = 10.0)
        val cards = HomeCards(receipt, null, listOf(lists.groceries))
        state = HomeSamples.state(seed = lists, cards = cards)
        show()
        compose.onNodeWithText("Buy Again").assertIsDisplayed()
        // The whole sentence, with the buttons under it.
        val words = compose.onNodeWithText("Groceries is done!").fetchSemanticsNode()
        val archive = compose.onNode(hasText("Archive") and hasAnyAncestorNotTag(ROW_MENU_TAG)).fetchSemanticsNode()
        assertTrue(archive.boundsInRoot.top >= words.boundsInRoot.bottom)
        state = HomeSamples.state(seed = lists, cards = cards, query = "Groceries")
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Buy Again")).fetchSemanticsNodes().isEmpty())
        row("Groceries").assertIsDisplayed()
    }

    @Test
    fun `section titles are headings, and the header says nothing while lists load`() {
        state = HomeState(false, HomeContent.EMPTY, "", null, null)
        show()
        assertTrue(compose.onAllNodes(hasText("No Lists Yet")).fetchSemanticsNodes().isEmpty())
        state = HomeSamples.state()
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Pinned") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
    }

    private fun showWith(withActions: HomeActions) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalPromptWindow provides PromptWindow { _, content -> content() }) {
                    HomeFrame(state, withActions, iPhoneSafeArea = false)
                }
            }
        }
        compose.waitForIdle()
    }

    /** Home's template actions, recorded with the rest, and starting a list that opens as [startedName]. */
    private fun templateActions(startedName: String = "Saturday shop") =
        actions.copy(
            onStartFromTemplate = { template, name ->
                asked += "start:${template.name}:$name"
                ClearList(name = startedName)
            },
            onSaveCopyAsTemplate = record("saveCopy"),
            onMoveToTemplates = record("moveToTemplates"),
            onMoveToLists = record("moveToLists"),
        )

    @Test
    fun `tapping a template asks for a name, then starts the list and opens it`() {
        // iOS Cycle3ListUXTests promptStartsWithTheTemplateNameAndUsesTheTypedOne, the prompt's half.
        val (lists, template) = HomeSamples.withTemplate()
        state = HomeSamples.state(seed = lists, templates = listOf(template))
        showWith(templateActions())
        val row = compose.onNodeWithContentDescription("Start a list from Weekly basics")
        assertTrue(shows("2 items"))
        assertTrue(shows("Start List"))

        row.performClick()
        compose.onNode(hasText("Start List") and hasAnyAncestorTag(DIALOG_TAG)).assertIsDisplayed()
        compose.onNodeWithText("Creates a new list with every item from Weekly basics, ready to tick off.").assertIsDisplayed()
        compose.onNodeWithTag(TEMPLATE_NAME_FIELD_TAG).assertTextEquals("Weekly basics")
        compose.onNodeWithTag(TEMPLATE_NAME_FIELD_TAG).performTextReplacement("Saturday shop")
        compose.onNodeWithText("Start").performClick()
        compose.waitForIdle()
        assertEquals(listOf("start:Weekly basics:Saturday shop", "open:Saturday shop"), asked)
        assertTrue(compose.onAllNodesWithTag(DIALOG_TAG).fetchSemanticsNodes().isEmpty())

        // Cancel starts nothing.
        asked.clear()
        row.performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a template the prompt can't start any more opens nothing`() {
        val (lists, template) = HomeSamples.withTemplate()
        state = HomeSamples.state(seed = lists, templates = listOf(template))
        showWith(
            actions.copy(onStartFromTemplate = { t, name ->
                asked += "start:${t.name}:$name"
                null
            }),
        )
        compose.onNodeWithContentDescription("Start a list from Weekly basics").performClick()
        compose.onNodeWithText("Start").performClick()
        compose.waitForIdle()
        assertEquals(listOf("start:Weekly basics:Weekly basics"), asked)
    }

    @Test
    fun `a template row deletes with Undo, and its menu starts, edits, moves and deletes it`() {
        val (lists, template) = HomeSamples.withTemplate()
        state = HomeSamples.state(seed = lists, templates = listOf(template))
        showWith(templateActions())
        val row = compose.onNodeWithContentDescription("Start a list from Weekly basics")
        val delete = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Delete", delete.label)
        compose.runOnIdle { delete.action() }
        assertEquals("delete:Weekly basics", asked.last())

        fun menu(entry: String) {
            row.performTouchInput { longClick() }
            compose.waitForIdle()
            compose.onNode(hasText(entry) and hasAnyAncestorTag(ROW_MENU_TAG)).performClick()
            compose.waitForIdle()
        }
        row.performTouchInput { longClick() }
        compose.waitForIdle()
        for (entry in listOf("Start List…", "Edit Template", "Rename…", "Move to Lists", "Delete Template")) {
            compose.onNode(hasText(entry) and hasAnyAncestorTag(ROW_MENU_TAG)).assertExists()
        }
        compose.onNodeWithText("Edit Template").performClick()
        compose.waitForIdle()
        assertEquals("open:Weekly basics", asked.last())
        menu("Move to Lists")
        assertEquals("moveToLists:Weekly basics", asked.last())
        menu("Delete Template")
        assertEquals("delete:Weekly basics", asked.last())
        menu("Start List…")
        compose.onNode(hasText("Start List") and hasAnyAncestorTag(DIALOG_TAG)).assertIsDisplayed()
        compose.onNodeWithText("Start").performClick()
        compose.waitForIdle()
        assertEquals(listOf("start:Weekly basics:Weekly basics", "open:Saturday shop"), asked.takeLast(2))
    }

    @Test
    fun `a template's Rename speaks of the template, as iOS's does`() {
        val (lists, template) = HomeSamples.withTemplate()
        state = HomeSamples.state(seed = lists, templates = listOf(template))
        showWith(templateActions())
        compose.onNodeWithContentDescription("Start a list from Weekly basics").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNode(hasText("Rename…") and hasAnyAncestorTag(ROW_MENU_TAG)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rename Template").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Rename List").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag(RENAME_FIELD_TAG).assertTextEquals("Weekly basics")
        compose.onNodeWithTag(RENAME_FIELD_TAG).performTextReplacement("Basics")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals("rename:Weekly basics:Basics", asked.last())
    }

    @Test
    fun `a list's menu offers its template entries, under Template only when both apply`() {
        val lists = seed
        val shared =
            lists.lists.first { it.name == "Example" }.copy(
                isSharedRemotely = true,
                sharedAccountScope = ACCOUNT,
                shareRole = ShareRole.EDITOR,
            )
        state = HomeSamples.state(seed = lists.copy(lists = lists.lists.map { if (it.id == shared.id) shared else it }), scope = ACCOUNT)
        showWith(templateActions())

        fun menuEntries(name: String): List<String> {
            row(name).performTouchInput { longClick() }
            compose.waitForIdle()
            val entries =
                compose
                    .onAllNodes(hasAnyAncestorTag(ROW_MENU_TAG) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                    .fetchSemanticsNodes()
                    .map { node -> node.config[SemanticsProperties.Text].joinToString { it.text } }
            return entries
        }

        // A personal list with items: both, under "Template".
        val groceries = menuEntries("Groceries")
        assertTrue(groceries.toString(), "Template" in groceries)
        assertTrue("Save Copy as Template" !in groceries && "Move to Templates" !in groceries)
        compose.onNodeWithText("Template").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Move to Templates") and hasAnyAncestorTag(ROW_MENU_TAG)).assertExists()
        compose.onNodeWithText("Save Copy as Template").performClick()
        compose.waitForIdle()
        assertEquals("saveCopy:Groceries", asked.last())

        // The submenu again, this time moving it.
        row("Groceries").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Template").performClick()
        compose.onNodeWithText("Move to Templates").performClick()
        compose.waitForIdle()
        assertEquals("moveToTemplates:Groceries", asked.last())

        // Nothing on it: only Move to Templates, shown flat.
        val packing = menuEntries("Generic packing")
        assertTrue(packing.toString(), "Move to Templates" in packing && "Template" !in packing && "Save Copy as Template" !in packing)
        compose.onNodeWithText("Move to Templates").performClick()
        compose.waitForIdle()
        assertEquals("moveToTemplates:Generic packing", asked.last())

        // A shared list with items: only a copy, as moving it would take it from its members.
        val sharedEntries = menuEntries("Example")
        assertTrue(sharedEntries.toString(), "Save Copy as Template" in sharedEntries && "Move to Templates" !in sharedEntries)
        assertTrue("Template" !in sharedEntries)
    }
}

/** A node somewhere under a node tagged [tag]. */
private fun hasAnyAncestorTag(tag: String) = hasAnyAncestor(hasTestTag(tag))

/** A node not under a node tagged [tag]. */
private fun hasAnyAncestorNotTag(tag: String) = !hasAnyAncestorTag(tag)

/** An account's scope, for shared copies the screen shows. */
private const val ACCOUNT = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
