package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.designsystem.component.listKindTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * More ▸ Icon & Colour under touch and TalkBack (iOS `ListLookSheet`, ViewsComponentsListKinds.swift:249-334;
 * ViewsListDetailView.swift:985-987), on the gallery's LOML list (Date ideas, Rose): the menu's entry with the list's
 * icon, the sheet's kinds and colours with the chosen ones selected, a pick going straight to the list, and Done.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ListLookScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        ListDetailActions(
            setListKind = { calls += "kind ${it.id}" },
            setListColour = { calls += "colour $it" },
            onImportRecipe = {},
        )
    private var state: ListDetailState by mutableStateOf(Gallery.state(Gallery.loml, Gallery.lomlItems))

    private fun show(initial: ListDetailState = Gallery.state(Gallery.loml, Gallery.lomlItems)) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(state, actions)
                }
            }
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    private val notSelected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, false)

    private fun openLook() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Icon & Colour…") and hasAnyAncestor(isPopup())).performClick()
        compose.waitUntil(5_000) { shows("ICON") && shows("COLOUR") }
    }

    @Test
    fun `More offers Icon & Colour first in its section, then Import Recipe and the budget`() {
        show()
        compose.onNodeWithContentDescription("More options").performClick()
        val entries =
            compose
                .onAllNodes(
                    hasAnyAncestor(isPopup()) and
                        (hasText("Sort By") or hasText("Icon & Colour…") or hasText("Import Recipe…") or hasText("Set Budget…")),
                ).fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.Text].first().text }
        assertEquals(listOf("Sort By", "Icon & Colour…", "Import Recipe…", "Set Budget…"), entries)
    }

    @Test
    fun `the sheet shows the list's kind and colour chosen, and a pick goes straight to the list`() {
        show()
        openLook()
        val dateIdeas = ListKind.all.first { it.id == "date" }
        compose.onNodeWithTag(listKindTag(dateIdeas)).assert(selected)
        compose
            .onNodeWithTag(listKindTag(ListKind.all.first { it.id == "party" }))
            .assert(notSelected)
            .performScrollTo()
            .performClick()
        compose.onNode(hasContentDescription("Rose") and hasClickAction()).assert(selected)
        compose
            .onNode(hasContentDescription("Violet") and hasClickAction())
            .assert(notSelected)
            .performScrollTo()
            .performClick()
        assertEquals(listOf("kind party", "colour #AF52DE"), calls)

        // The list as stored follows: the sheet shows the new choices at once.
        state = Gallery.state(Gallery.loml.copy(emoji = "🎉", accentColorHex = "#AF52DE"), Gallery.lomlItems)
        compose.waitForIdle()
        compose.onNodeWithTag(listKindTag(ListKind.all.first { it.id == "party" })).assert(selected)
        compose.onNode(hasContentDescription("Violet") and hasClickAction()).assert(selected)
    }

    @Test
    fun `Done slides the sheet away`() {
        show()
        openLook()
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { !shows("ICON") }
        compose.onNodeWithContentDescription("More options").assertIsDisplayed()
    }

    @Test
    fun `a view-only copy offers no Icon & Colour`() {
        show(Gallery.state(Gallery.viewerCopy, Gallery.sharedLomlItems))
        compose.onNodeWithContentDescription("More options").performClick()
        assertTrue(compose.onAllNodes(hasText("Icon & Colour…") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
        assertTrue(shows("Sort By"))
    }
}
