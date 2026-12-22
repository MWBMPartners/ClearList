package com.mwbm.clearlist.feature.listdetail

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ProjectSummary
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** A project's page as drawn (iOS `ProjectUITests`): a private link, a view-only copy and the suggestions. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ProjectPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun show(
        canEdit: Boolean = true,
        links: List<ProjectLinkRow> = emptyList(),
        suggestions: List<String> = emptyList(),
        type: String = "dinner_party",
    ) {
        val summary = ProjectSummary.make(null, 0, 86_400, emptyList(), emptyList(), null, emptyList())
        val page =
            ProjectUi(
                list = ClearList(name = "Party", layout = ProjectLayout.PROJECT, projectType = type),
                tasks = emptyList(),
                people = emptyList(),
                summary = summary,
                links = links,
                suggestions = suggestions,
                canEdit = canEdit,
                canAdd = canEdit,
                canEditLinks = canEdit,
                linksUnavailable = false,
                rules = ItemRulesUi.OPEN,
            )
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                ProjectPage(
                    page,
                    error = null,
                    onBack = {},
                    onEdit = {},
                    onShare = {},
                    onOpenAsList = {},
                    onOpenItem = {},
                    onToggle = {},
                    onAssign = { _, _ -> },
                    onSomeoneElse = {},
                    onAdd = {},
                    onAddSuggestion = { calls += "add $it" },
                    onHideSuggestions = { calls += "hide" },
                    onAddLink = { calls += "link" },
                    onOpenLink = { calls += "open" },
                    onRemoveLink = {},
                )
            }
        }
    }

    private fun scrollTo(tag: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))

    @Test
    fun `a private link shows nothing but Private item`() {
        show(links = listOf(ProjectLinkRow(UUID.randomUUID(), ProjectRole.MENU, null, "🔒")))
        scrollTo("project-link-private")
        compose.onNodeWithText("Private item", useUnmergedTree = true).assertExists()
        assertEquals(0, compose.onAllNodesWithText("Menu", substring = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("project-link-private").performClick()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a view-only copy offers no adding or editing`() {
        show(canEdit = false, links = listOf(ProjectLinkRow(UUID.randomUUID(), ProjectRole.MENU, "Food", "🛒")))
        for (tag in listOf("project-add-task", "project-add-link", "project-link-menu-Food")) {
            assertEquals(tag, 0, compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `a suggested task is added only when tapped`() {
        show(suggestions = listOf("Cook"))
        assertEquals(emptyList<String>(), calls)
        scrollTo("project-suggestion-Cook")
        compose.onNodeWithTag("project-suggestion-Cook").performClick()
        scrollTo("project-suggestions-hide")
        compose.onNodeWithTag("project-suggestions-hide").performClick()
        assertEquals(listOf("add Cook", "hide"), calls)
    }

    @Test
    fun `a general project's card is called Overview, as on iOS`() {
        show(type = "general")
        compose.onNodeWithContentDescription("Overview").assertExists()
        assertEquals(0, compose.onAllNodesWithContentDescription("General").fetchSemanticsNodes().size)
    }
}
