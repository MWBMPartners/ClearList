package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.RecipeImportForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * More ▸ Import Recipe under touch and TalkBack (iOS ViewsRecipeImportSheet.swift, ViewsListDetailView.swift:988-990):
 * the menu's entry, the URL view, the reason in red, the ingredients to choose, Add, and the sheet closing.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class RecipeImportScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var dismissed = 0
    private var state: RecipeImportState by mutableStateOf(RecipeImportState(list = Gallery.groceries))

    private val actions =
        RecipeImportActions(
            typeUrl = { calls += "type $it" },
            importRecipe = { calls += "import" },
            toggle = { calls += "toggle $it" },
            toggleAll = { calls += "toggle all" },
            add = { calls += "add" },
        )

    private fun show(initial: RecipeImportState) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow()) {
                    RecipeImportSheet(state, actions) { dismissed++ }
                }
            }
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    private val disabled = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)

    @Test
    fun `the URL view asks for a link, and Import Recipe answers only once something is typed`() {
        show(RecipeImportState(list = Gallery.groceries))
        compose.onNodeWithText("Paste a link to a recipe to import its ingredients").assertIsDisplayed()
        compose.onNodeWithText("https://example.com/recipe").assertIsDisplayed()
        button("Import Recipe").assert(disabled).performClick()
        assertTrue(calls.isEmpty())

        compose.onNodeWithTag(RECIPE_URL_TAG).performTextInput("example.com/pesto")
        assertEquals(listOf("type example.com/pesto"), calls)
        state = state.copy(form = RecipeImportForm(urlText = "example.com/pesto"))
        compose.waitForIdle()
        button("Import Recipe").assert(!disabled).performClick()
        assertEquals("import", calls.last())

        // While it fetches the button gives way to a spinner; then the reason shows in red.
        state = state.copy(form = state.form.loading())
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Import Recipe") and hasClickAction()).fetchSemanticsNodes().isEmpty())
        state = state.copy(form = state.form.failed("No recipe found on this page."))
        compose.waitForIdle()
        compose.onNodeWithText("No recipe found on this page.").assertIsDisplayed()
        button("Import Recipe").assertIsDisplayed()
    }

    /** FL2-L8: the placeholder is an example, so the field is named; the spinner that replaces the button says what it is. */
    @Test
    fun `the link field is named Recipe link, and the spinner says Importing`() {
        show(RecipeImportState(list = Gallery.groceries))
        compose
            .onNodeWithTag(RECIPE_URL_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Recipe link")))
        state = state.copy(form = RecipeImportForm(urlText = "example.com/pesto", isLoading = true))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Importing").assertIsDisplayed()
    }

    /** FL2-L6: Select All / Deselect All is 48 dp to hit, though its words stay small. */
    @Test
    fun `Select All has a 48 dp target`() {
        show(RecipeImportState(list = Gallery.groceries, form = RecipeImportForm().found(Gallery.pesto)))
        button("Deselect All").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `a recipe read shows its ingredients to choose, each a checkbox, and Add names the list`() {
        show(RecipeImportState(list = Gallery.groceries, form = RecipeImportForm().found(Gallery.pesto)))
        compose.onNodeWithText("Pesto pasta").assertIsDisplayed()
        compose.onNodeWithText("Prep: 10m").assertIsDisplayed()
        compose.onNodeWithText("Cook: 15m").assertIsDisplayed()
        compose.onNodeWithText("6 of 6 selected").assertIsDisplayed()
        button("Add 6 Items to Groceries").assertIsEnabled()

        val checkbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        compose
            .onNodeWithTag(recipeIngredientTag(1))
            .assert(checkbox)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .performClick()
        button("Deselect All").performClick()
        assertEquals(listOf("toggle 1", "toggle all"), calls)

        state = state.copy(form = state.form.toggling(1).toggling(4))
        compose.waitForIdle()
        compose.onNodeWithText("4 of 6 selected").assertIsDisplayed()
        button("Select All").assertIsDisplayed()
        compose
            .onNodeWithTag(
                recipeIngredientTag(1),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        button("Add 4 Items to Groceries").performClick()
        assertEquals("add", calls.last())

        state = state.copy(form = state.form.togglingAll().togglingAll())
        compose.waitForIdle()
        button("Add 0 Items to Groceries").assertIsNotEnabled()
    }

    @Test
    fun `the sheet slides away once the ingredients are in`() {
        show(RecipeImportState(list = Gallery.groceries, form = RecipeImportForm().found(Gallery.pesto)))
        compose.waitForIdle()
        assertEquals(0, dismissed)
        state = state.copy(added = true)
        compose.waitForIdle()
        compose.waitUntil(5_000) { dismissed == 1 }
    }

    @Test
    fun `the sheet slides away when the list goes`() {
        show(RecipeImportState(list = Gallery.groceries))
        compose.waitForIdle()
        state = state.copy(isGone = true, list = null)
        compose.waitForIdle()
        compose.waitUntil(5_000) { dismissed == 1 }
    }

    @Test
    fun `Cancel slides the sheet away`() {
        show(RecipeImportState(list = Gallery.groceries))
        button("Cancel").performClick()
        compose.waitUntil(5_000) { dismissed == 1 }
    }

    @Test
    fun `More offers Import Recipe beside the budget, not on a view-only copy`() {
        var opened = 0
        val menuActions = ListDetailActions(onImportRecipe = { opened++ })
        var screen by mutableStateOf(Gallery.state(Gallery.groceries, Gallery.groceryItems))
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(screen, menuActions)
                }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        val entries =
            compose
                .onAllNodes(hasAnyAncestor(isPopup()) and (hasText("Sort By") or hasText("Import Recipe…") or hasText("Set Budget…")))
                .fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.Text].first().text }
        assertEquals(listOf("Sort By", "Import Recipe…", "Set Budget…"), entries)
        compose.onNode(hasText("Import Recipe…") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(1, opened)

        screen = Gallery.state(Gallery.viewerCopy, Gallery.sharedLomlItems)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("More options").performClick()
        assertTrue(compose.onAllNodes(hasText("Import Recipe…") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
        assertTrue(shows("Sort By"))
    }
}
