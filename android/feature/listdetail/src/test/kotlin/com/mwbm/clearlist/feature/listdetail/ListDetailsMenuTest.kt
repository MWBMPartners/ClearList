package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.ListDetailChoice
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The list menu's "Details": sorting and filtering by a detail (ClearList V2 A12). Made-up data. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h900dp")
class ListDetailsMenuTest : ViewModelTestBase() {
    @get:Rule
    val compose = createComposeRule()

    private fun book(
        n: Int,
        name: String,
        year: Int?,
    ) = ListItem(
        id = id(n),
        name = name,
        sortOrder = n,
        createdAt = t0,
        factsJson = year?.let { """{"v":1,"fields":[{"id":"f1","label":"Year","kind":"number","number":"$it","basis":"you"}]}""" },
    )

    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    private fun menu() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("list-details").performClick()
    }

    @Test
    fun `a list is sorted and narrowed by a detail, says some are hidden, and goes back to usual`() =
        runTest {
            val items = listOf(book(20, "Newer", 2001), book(21, "Older", 1999), book(22, "Undated", null))
            val screen = screen { it.insertList(groceries, items) }
            val extras = screen.vm.extras
            val smart = ListSmartEntry(extras, WhenWhere(prefs, { "test" }, NoPhotoPlaces), {}) {}
            compose.setContent {
                ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = true) {
                    CompositionLocalProvider(LocalNow provides { now }, LocalListSmart provides smart) {
                        ListDetailScreen(Gallery.state(groceries, items), ListDetailActions())
                    }
                }
            }
            menu()
            tap("Sort by Detail")
            tap("Year")
            compose.waitForIdle()

            fun top(text: String) =
                compose
                    .onNodeWithText(text)
                    .fetchSemanticsNode()
                    .positionInRoot.y
            assert(top("Older") < top("Newer") && top("Newer") < top("Undated"))
            assertEquals(ListDetailChoice(sort = "field:Year"), extras.detailChoice(groceries.id))

            menu()
            tap("Reverse Order")
            compose.waitForIdle()
            assert(top("Newer") < top("Older"))

            menu()
            tap("Filter")
            tap("Year")
            tap("1999")
            compose.waitForIdle()
            compose.onAllNodesWithText("Newer").assertCountEquals(0)
            compose.onNodeWithTag("list-details-showing-some").assertIsDisplayed().performClick()
            compose.onNodeWithText("Newer").assertIsDisplayed()

            menu()
            compose.onNodeWithTag("list-details-reset").performClick()
            compose.waitForIdle()
            assert(top("Newer") < top("Older"))
            assertEquals(ListDetailChoice(), extras.detailChoice(groceries.id))
        }

    @Test
    fun `an empty purpose shows the iPhone's example`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            compose.setContent {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                    CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow()) {
                        PurposeSheet(groceries, emptyList(), screen.vm.extras) {}
                    }
                }
            }
            compose.onNodeWithText("For example: places to eat in Lisbon", useUnmergedTree = true).assertIsDisplayed()
        }
}
