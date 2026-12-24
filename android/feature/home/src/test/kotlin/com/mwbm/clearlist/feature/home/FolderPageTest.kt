package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.feature.groups.GroupPage
import com.mwbm.clearlist.feature.groups.GroupPageState
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import java.util.UUID

/**
 * A folder's page with the rows Lists has (docs/groups/DESIGN.md D47), in each style: light, dark and right to left
 * (src/test/screenshots/folder-page/page-<style>-<mode>.png); Lists without the lists that are in folders; and the
 * Move to Folder sheet's "New Folder…".
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class FolderPageTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private val folder =
        ClearList(
            id = UUID.fromString("00000000-0000-4000-8000-000000000a01"),
            name = "Holiday",
            emoji = "🏖️",
            accentColorHex = "#FF9500",
            layout = GroupLayout.GROUP,
            createdAt = HomeSamples.seededAt,
            updatedAt = HomeSamples.seededAt,
        )

    private val seed = HomeSamples.seed()

    /** The first two lists that aren't pinned: the ones in the folder. */
    private val inside = seed.lists.filter { !it.isPinned && !it.isArchived }.take(2)

    private fun state(
        query: String = "",
        filed: Set<UUID> = inside.mapTo(HashSet()) { it.id },
    ): HomeState {
        val lists = seed.lists.map { if (it.id in filed) it.copy(folderId = folder.id) else it } + folder
        return HomeSamples.state(query, seed = seed.copy(lists = lists))
    }

    @Composable
    private fun Page(
        state: HomeState,
        actions: HomeActions,
    ) {
        ListRowsHost(state, actions) { rows ->
            GroupPage(
                GroupPageState(folder, lists = listOf(inside[0].id), own = listOf(inside[1].id), rulesPresetName = "Everyday"),
                onDone = {},
                onNewList = {},
                onAddLists = {},
                onPeople = {},
                onRules = {},
                onShare = {},
                listRows = rows,
            )
        }
    }

    private fun show(
        dark: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun shoot(
        mode: String,
        dark: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        show(dark, direction) { Page(state(), HomeActions()) }
        compose.captureRoot("src/test/screenshots/folder-page/page-${style.raw}-$mode.png")
    }

    @Test
    fun light() = shoot("light")

    @Test
    fun dark() = shoot("dark", dark = true)

    @Test
    fun rightToLeft() = shoot("rtl", direction = LayoutDirection.Rtl)

    @Test
    fun aRowOnTheFolderPageHasTheActionsAListHas() {
        val moved = mutableListOf<UUID>()
        show { Page(state(), HomeActions(onMoveToGroup = { _, _ -> }, onRemoveFromGroup = { moved += it.id })) }
        compose.onNodeWithTag(listTag(inside[0].name)).performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Archive", substring = true).assertExists()
        compose.onNodeWithText("Delete").assertExists()
        compose.onNodeWithText("Move to Folder…").assertExists()
        compose.onNodeWithText("Remove from Folder").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(listOf(inside[0].id), moved)
    }

    @Test
    fun listsShowsNeitherTheFolderNorWhatIsInIt() {
        show { HomeFrame(state()) }
        for (list in inside) compose.onNodeWithTag(listTag(list.name)).assertDoesNotExist()
        compose.onNodeWithText(folder.name).assertDoesNotExist()
    }

    @Test
    fun aSearchStillFindsAListInAFolder() {
        show { HomeFrame(state(query = inside[0].name)) }
        compose.onNodeWithTag(listTag(inside[0].name)).assertExists()
    }

    @Test
    fun withEveryListInAFolderListsSaysSo() {
        val everything = seed.lists.filter { !it.isArchived }.mapTo(HashSet()) { it.id }
        show { HomeFrame(state(filed = everything)) }
        compose.onNodeWithText("All Your Lists Are in Folders").assertExists()
        compose.onNodeWithText("Open the Folders tab to see them, or make a new list here.").assertExists()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}
