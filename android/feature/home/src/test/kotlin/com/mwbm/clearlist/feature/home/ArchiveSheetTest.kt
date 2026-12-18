package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone
import java.util.UUID

/**
 * The Archive sheet and an archived list's read-only view (iOS `ArchivedListsView`, `ArchivedListDetailView`): what
 * each tap and swipe asks for, iOS's identifiers (`archived-{name}`, `undo-delete`) and TalkBack labels, the view
 * closing when its list leaves the archive, and Home's Undo bar moving into the sheet. Sheets draw in place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = HOME_QUALIFIERS)
class ArchiveSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private val asked = mutableListOf<String>()
    private var state by mutableStateOf(HomeSamples.state())
    private var archiveShown by mutableStateOf(true)

    private fun record(name: String) = { list: ClearList -> asked += "$name:${list.name}" }

    private val actions =
        HomeActions(
            onShowArchive = { asked += "archive sheet" },
            onDelete = record("delete"),
            onUndoDelete = { asked += "undo" },
            onRestore = record("restore"),
            learnedLayout = { list ->
                asked += "learned:${list.name}"
                null
            },
            rememberedEmoji = { mapOf("tent" to "⛺️") },
        )

    private fun show(withActions: HomeActions = actions) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalPromptWindow provides PromptWindow { _, content -> content() },
                    LocalSheetsInPlace provides SheetsInPlace(),
                ) {
                    HomeFrame(
                        state,
                        withActions,
                        iPhoneSafeArea = false,
                        archiveShown = archiveShown,
                        onArchiveClosed = {
                            archiveShown = false
                            asked += "closed"
                        },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val weekend = "Weekend away"

    private fun row(name: String = weekend) = compose.onNodeWithTag(archivedTag(name))

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    /** The gallery with Weekend away archived as [reason], holding [items]. */
    private fun archived(
        reason: String? = null,
        items: List<ListItem>? = null,
    ): StyleGallery.Seed {
        val seed = HomeSamples.seed()
        val list = seed.lists.first { it.name == weekend }
        return seed.copy(
            lists = seed.lists.map { if (it.id == list.id) it.copy(archiveReason = reason) else it },
            items = if (items != null) seed.items + (list.id to items) else seed.items,
        )
    }

    @Test
    fun `the archive lists what's archived with iOS's identifier, counts, reason and age`() {
        state = HomeSamples.state(seed = archived(reason = "Seasonal"))
        show()
        compose.onNodeWithText("Archive").assertIsDisplayed()
        compose.onNodeWithText("1 ARCHIVED LIST").assertIsDisplayed()
        row().assertIsDisplayed()
        // The row reads as one: name, count, reason and age (the dot between them is silent).
        val label =
            row()
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(listOf(weekend, "1 item", "Seasonal", "Archived 4 wk ago"), label)
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    /** FL2-L1: a swipe through the Archive isn't "Restore" 12 times; each button says whose list it restores. */
    @Test
    fun `each row's Restore button is spoken with its list's name and still reads Restore`() {
        show()
        val spoken =
            compose
                .onNodeWithTag(archivedRestoreTag(weekend))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
        assertEquals(listOf("Restore $weekend"), spoken.filter { it.startsWith("Restore") && it != "Restore" })
        compose.onNodeWithTag(archivedRestoreTag(weekend)).assertTextContains("Restore")
    }

    @Test
    fun `Restore, swipes and TalkBack's actions restore or delete, and Done closes the sheet`() {
        show()
        compose.onNodeWithTag(archivedRestoreTag(weekend)).performClick()
        assertEquals("restore:$weekend", asked.last())

        val custom = row().fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Restore", "Delete"), custom.map { it.label })
        compose.runOnIdle { custom.first { it.label == "Delete" }.action() }
        assertEquals("delete:$weekend", asked.last())

        row().performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f) }
        compose.waitForIdle()
        assertEquals("restore:$weekend", asked.last())
        row().performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f) }
        compose.waitForIdle()
        assertEquals("delete:$weekend", asked.last())

        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertEquals("closed", asked.last())
        assertTrue(compose.onAllNodesWithTag(archivedTag(weekend)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a list opens read-only, grouped by aisle, with what each item was`() {
        // iOS ClearlistUITests testArchivedListOpensReadOnlyThenRestoresAndDeletes: the item listed with its state,
        // nothing to tick or type into.
        val tent = ListItem(id = UUID.randomUUID(), name = "Tent", emoji = "⛺️", isChecked = true)
        val milk =
            ListItem(
                id = UUID.randomUUID(),
                name = "Milk",
                quantity = 2.0,
                unit = "L",
                category = AisleCategory.DAIRY,
                estimatedPrice = 1.5,
            )
        state = HomeSamples.state(seed = archived(reason = "Seasonal", items = listOf(tent, milk)))
        show()
        row().performClick()
        compose.waitForIdle()

        assertEquals("learned:$weekend", asked.last())
        compose.onNodeWithText(weekend).assertIsDisplayed()
        compose.onNodeWithText("2 items · 1 collected · £1.50 estimated").assertIsDisplayed()
        assertTrue(shows("Seasonal"))
        assertTrue(shows("Archived 28 Sept 2026") || shows("Archived 28 Sep 2026"))
        // Aisle titles, in list detail's default order.
        compose.onNodeWithContentDescription("Dairy & Eggs").assertExists()
        compose.onNodeWithContentDescription("Other").assertExists()
        val milkRow = compose.onNodeWithContentDescription("Milk, 2 L, £1.50")
        assertEquals("Not collected", milkRow.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertTrue(milkRow.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick) == null)
        val tentRow = compose.onNodeWithContentDescription("Tent")
        assertEquals("Collected", tentRow.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isEmpty())

        // Back returns to the archive.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 ARCHIVED LIST").assertIsDisplayed()
    }

    @Test
    fun `the read-only view restores and deletes, and closes once its list leaves the archive`() {
        show()
        row().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 item · 1 collected").assertIsDisplayed()

        compose.onNodeWithText("Restore").performClick()
        assertEquals("restore:$weekend", asked.last())
        compose.onNodeWithContentDescription("Delete").performClick()
        assertEquals("delete:$weekend", asked.last())

        // Restored here or elsewhere: the list is no longer archived, and the view pops back to an empty archive.
        val seed = HomeSamples.seed()
        state = HomeSamples.state(seed = seed.copy(lists = seed.lists.map { it.copy(isArchived = false) }))
        compose.waitForIdle()
        compose.onNodeWithText("Nothing Archived").assertIsDisplayed()
        compose.onNodeWithText("Swipe left on a list and tap Archive to store it here.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("1 item · 1 collected").fetchSemanticsNodes().isEmpty())
    }

    /** F3 §17 (iOS `onOpen`): Restore in the read-only view opens the restored list, the archive closing first. */
    @Test
    fun `Restore in the read-only view opens the list once it's back, the archive closing, and the row's Restore keeps it open`() {
        val seed = HomeSamples.seed()
        val restored = HomeSamples.state(seed = seed.copy(lists = seed.lists.map { it.copy(isArchived = false) }))
        show(actions.copy(onOpenList = record("open")))

        // The row's Restore: the list goes back, and the archive stays up.
        compose.onNodeWithTag(archivedRestoreTag(weekend)).performClick()
        state = restored
        compose.waitForIdle()
        compose.onNodeWithText("Nothing Archived").assertIsDisplayed()
        assertEquals("restore:$weekend", asked.last())

        // Archived again, opened, and restored from its own view: once it's back, the archive closes and the list opens.
        state = HomeSamples.state()
        compose.waitForIdle()
        row().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Restore").performClick()
        assertEquals("restore:$weekend", asked.last())
        state = restored
        compose.waitForIdle()
        assertEquals(listOf("closed", "open:$weekend"), asked.takeLast(2))
        assertTrue(compose.onAllNodesWithTag(archivedTag(weekend)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `an empty archived list says so`() {
        state = HomeSamples.state(seed = archived(items = emptyList()))
        show()
        assertTrue(shows("No items"))
        row().performClick()
        compose.waitForIdle()
        assertTrue(shows("No Items"))
        assertTrue(compose.onAllNodes(hasText("collected", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `while the archive shows, the Undo bar is in it, once, and undoes`() {
        val seed = HomeSamples.seed()
        val weekendList = seed.lists.first { it.name == weekend }
        state =
            HomeSamples.state(
                seed = seed,
                hidden = setOf(weekendList.id),
                pending = ListDeleter.Pending(weekendList, ListDeleter.message(weekendList)),
            )
        show()
        compose.onNodeWithText("Nothing Archived").assertIsDisplayed()
        assertEquals(1, compose.onAllNodesWithTag("undo-delete").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Deleted “Weekend away”. Undo available.").assertExists()
        compose.onNodeWithTag("undo-delete").performClick()
        assertEquals("undo", asked.last())

        // Closed, the bar is Home's again.
        archiveShown = false
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("undo-delete").fetchSemanticsNodes().size)
    }

    @Test
    fun `the archive's read-only view follows a learned store order`() {
        val milk = ListItem(name = "Milk", category = AisleCategory.DAIRY)
        val bread = ListItem(name = "Bread", category = AisleCategory.BAKERY)
        state = HomeSamples.state(seed = archived(items = listOf(milk, bread)))
        val dairyFirst =
            LearnedStoreLayout("weekend away", listOf(AisleCategory.DAIRY.raw, AisleCategory.BAKERY.raw), 1.0, 4, HomeSamples.now)
        show(actions.copy(learnedLayout = { dairyFirst }))
        row().performClick()
        compose.waitForIdle()
        val titles =
            compose
                .onAllNodes(hasContentDescription("Dairy & Eggs") or hasContentDescription("Bakery"))
                .fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.ContentDescription].single() }
        // Bakery comes before Dairy & Eggs in the default order.
        assertEquals(listOf("Dairy & Eggs", "Bakery"), titles)
    }
}
