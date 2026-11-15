package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.LinkPreview
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Which item rows are drawn again as the list screen's state changes (AND-E01). Each row asks [LocalZone] for the
 * phone's zone once as it composes (for its due dates), so counting the asks counts the rows composed; the clock stands
 * still. Groceries, its Collected group open: Milk, then Sourdough, Bananas and Eggs, all on screen.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ItemRowRecompositionTest {
    @get:Rule
    val compose = createComposeRule()

    private var composed = 0
    private var state by mutableStateOf(Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true))

    /** Made once, as the screen's route remembers its actions. */
    private val actions = ListDetailActions()

    /** The rows' zone, counting each ask. */
    private val zone: () -> ZoneId = {
        composed++
        ZoneOffset.UTC
    }

    @Before
    fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalZone provides zone) {
                    ListDetailScreen(state, actions)
                }
            }
        }
        compose.waitForIdle()
        // Every row on screen composed once.
        assertEquals(4, rowsShown())
        assertEquals(4, recomposed())
    }

    /** The rows composed since the last call. */
    private fun recomposed(): Int {
        compose.waitForIdle()
        return composed.also { composed = 0 }
    }

    private val itemCheckbox =
        SemanticsMatcher("an item's checkbox") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("item-toggle-") == true
        }

    private fun rowsShown(): Int =
        compose
            .onAllNodes(itemCheckbox, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .size

    @Test
    fun `a toast doesn't recompose the item rows`() {
        state = state.copy(toast = ListToast(ListToast.Kind.TEMPLATE_SAVED, "Groceries"))
        compose.onNodeWithText("Saved Groceries as a template").assertIsDisplayed()
        assertEquals(0, recomposed())

        state = state.copy(toast = null)
        assertEquals(0, recomposed())
    }

    @Test
    fun `a keystroke in Find a Place, or a preview of a link on no row, doesn't recompose the item rows`() {
        state = state.copy(placeSearch = PlaceSearch.State(query = "Sagra"))
        assertEquals(0, recomposed())
        state = state.copy(placeSearch = PlaceSearch.State(query = "Sagrada"))
        assertEquals(0, recomposed())

        state = state.copy(linkPreviews = mapOf("https://example.com/pesto" to LinkPreview("Pesto")))
        assertEquals(0, recomposed())
    }

    @Test
    fun `an item that changes, or a collaborator's change to it, recomposes its own row alone`() {
        val milk = Gallery.groceryItems.first { it.name == "Milk" }
        // A collaborator changed Milk: its row glows.
        state = state.copy(recentlyChanged = setOf(milk.id))
        assertEquals(1, recomposed())
        state = state.copy(recentlyChanged = emptySet())
        assertEquals(1, recomposed())

        // The rows read again, as Room reads them (new copies of each), Milk with a note: only Milk's row is drawn again.
        state =
            Gallery.state(
                Gallery.groceries,
                Gallery.groceryItems.map { if (it.id == milk.id) it.copy(notes = "Semi-skimmed") else it.copy() },
                expanded = true,
            )
        compose.onNodeWithText("Semi-skimmed", substring = true).assertIsDisplayed()
        assertEquals(1, recomposed())

        // An edit on this phone also marks the list updated: still only the edited row.
        state =
            Gallery.state(
                Gallery.groceries.copy(updatedAt = Gallery.NOW),
                Gallery.groceryItems.map { if (it.id == milk.id) it.copy(notes = "Oat") else it.copy() },
                expanded = true,
            )
        compose.onNodeWithText("Oat", substring = true).assertIsDisplayed()
        assertEquals(1, recomposed())
    }
}
