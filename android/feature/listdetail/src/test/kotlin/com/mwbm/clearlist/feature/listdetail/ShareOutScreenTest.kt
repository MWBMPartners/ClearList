package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * More ▸ Share Out Items… and Take Turns under touch and TalkBack (iOS ViewsShareOutSheet.swift,
 * ViewsListDetailView.swift:1017-1028), on the gallery's Example list given out in a household of Sam and Jo: the
 * menu's entries, the sheet's cards, segments, switch, preview and button, Cancel, Add Someone, and Take Turns' toast.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ShareOutScreenTest {
    private companion object {
        const val ROBOLECTRIC_DEFAULT_SCREEN = "w320dp-h470dp"
    }

    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun name(id: UUID): String = Gallery.exampleItems.first { it.id == id }.name

    private fun plan(plan: Map<UUID, AssignablePerson>) =
        Gallery.exampleItems.filter { it.id in plan }.joinToString { "${it.name}=${plan.getValue(it.id).name}" }

    private val actions =
        ListDetailActions(
            shareOut = { calls += "share out ${plan(it)}" },
            addPerson = { calls += "add $it" },
            takeTurns = { calls += "take turns" },
            clearAssignments = { calls += "clear assignments" },
        )

    private val example: ListDetailState = Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household)
    private var state: ListDetailState by mutableStateOf(example)

    private fun show(initial: ListDetailState = example) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(state, actions)
                }
            }
        }
    }

    private fun menuEntry(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(isPopup()))

    private fun noMenuEntry(title: String) =
        assertTrue(compose.onAllNodes(hasText(title) and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun openShareOut() {
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Share Out Items…").performClick()
        compose.waitUntil(5_000) { shows("Who's helping?") }
    }

    /** A person's card: the filter bar's chip of the same name, behind the sheet, reads its count as well. */
    private fun card(name: String) =
        compose.onNode(hasText(name) and hasClickAction() and !SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))

    private val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    private val notSelected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, false)

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun `More offers Share Out Items…, Take Turns once two people have items, and Clear, in that order`() {
        show()
        compose.onNodeWithContentDescription("More options").performClick()

        menuEntry("Share Out Items…").assertIsEnabled()
        // Clear is with the clears, last and on its own.
        menuEntry("Clear Who's Getting What").performScrollTo().assertIsDisplayed()
        val titles =
            compose
                .onAllNodes(
                    hasAnyAncestor(isPopup()) and
                        (hasText("Share Out Items…") or hasText("Take Turns") or hasText("Clear Who's Getting What")),
                ).fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.Text].single().text }
        assertEquals(listOf("Share Out Items…", "Take Turns", "Clear Who's Getting What"), titles)
        menuEntry("Take Turns").performScrollTo().performClick()
        assertEquals(listOf("take turns"), calls)
    }

    @Test
    fun `with nothing left to get Share Out Items… is off, and with one person's items there are no turns to take`() {
        show(Gallery.state(Gallery.example, Gallery.exampleItems.map { it.copy(isChecked = true) }, household = Gallery.household))
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Share Out Items…").assertIsNotEnabled()
        // Everyone's items are done, but three people still have them.
        menuEntry("Take Turns").assertIsDisplayed()

        state =
            Gallery.state(
                Gallery.example,
                Gallery.exampleItems.map { if (it.name == "Order the cake") it else it.copy(assignedTo = null) },
                household = Gallery.household,
            )
        compose.waitForIdle()
        menuEntry("Share Out Items…").assertIsEnabled()
        noMenuEntry("Take Turns")
    }

    @Test
    fun `a view-only copy offers no Share Out and no Take Turns`() {
        show(
            Gallery.state(
                Gallery.viewerCopy,
                Gallery.viewerItems.mapIndexed { index, item ->
                    if (index <
                        2
                    ) {
                        item.copy(
                            assignedTo = listOf("Aleesha", "Xavi")[index],
                            assignedToUserId = listOf("aleesha", Gallery.ME)[index],
                        )
                    } else {
                        item
                    }
                },
                members = Gallery.viewerMembers,
            ),
        )
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Sort By").assertIsDisplayed()
        noMenuEntry("Share Out Items…")
        noMenuEntry("Take Turns")
    }

    @Test
    fun `Share Out reads each card and its choice, keeps what people have, and gives out the plan`() {
        show()
        openShareOut()

        compose.onNodeWithText("Share Out").assertIsDisplayed()
        for (person in listOf("You", "Sam", "Jo")) card(person).assert(selected).assert(role(Role.Button))
        button("Add Someone").assertIsDisplayed()
        compose.onNodeWithText("How?").assertIsDisplayed()
        // FL2-L13: the section titles are headings, so TalkBack can jump between them.
        for (title in listOf("Who's helping?", "How?")) {
            compose.onNodeWithText(title).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }
        // A general list's whole groups are categories; the segments read as tabs.
        compose.onNode(hasText("By Category") and hasClickAction()).assert(selected).assert(role(Role.Tab))
        compose.onNode(hasText("Evenly") and hasClickAction()).assert(notSelected)
        compose.onNodeWithText("Each person takes whole categories, so nobody crosses the shop.").assertIsDisplayed()
        val keep = compose.onNode(hasText("Keep what people already have", substring = true) and hasClickAction())
        keep.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)).assert(role(Role.Switch))
        compose.onNodeWithText("2 items are already someone's").assertIsDisplayed()
        compose.onNodeWithText("Preview").performScrollTo().assertIsDisplayed()
        assertEquals(2, compose.onAllNodesWithText("0 new items, 1 kept").fetchSemanticsNodes().size)
        compose.onNodeWithText("1 item").performScrollTo().assertIsDisplayed()

        button("Share Out 1 Item").assertIsEnabled().performClick()
        assertEquals(listOf("share out Balloons=Jo"), calls)
        compose.waitUntil(5_000) { !shows("Who's helping?") }
    }

    @Test
    fun `Evenly without keeping claims deals every open item out, one each`() {
        show()
        openShareOut()

        compose.onNode(hasText("Evenly") and hasClickAction()).performClick()
        compose.onNode(hasText("Evenly") and hasClickAction()).assert(selected)
        compose.onNodeWithText("Items are dealt out one at a time, so everyone gets the same number.").assertIsDisplayed()
        val keep = compose.onNode(hasText("Keep what people already have", substring = true) and hasClickAction())
        keep.performClick()
        keep.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        assertEquals(3, compose.onAllNodesWithText("1 item").fetchSemanticsNodes().size)

        button("Share Out 3 Items").performClick()
        assertEquals(listOf("share out Book the hall=You, Order the cake=Sam, Balloons=Jo"), calls)
    }

    @Test
    fun `leaving people out until one helps hides How and the preview, asks for two, and turns the button off`() {
        show()
        openShareOut()

        card("Sam").performClick()
        card("Sam").assert(notSelected)
        // Two still help: Balloons goes to whoever of You and Jo has least.
        compose.onNodeWithText("Choose at least two people.").assertDoesNotExist()
        card("Jo").performClick()
        compose.onNodeWithText("Choose at least two people.").assertIsDisplayed()
        assertTrue(!shows("How?") && !shows("Preview") && !shows("Keep what people already have"))
        compose.onNode(hasText("Share Out") and hasClickAction()).assertIsNotEnabled()

        card("Jo").performClick()
        compose.onNodeWithText("How?").assertIsDisplayed()
        button("Share Out 1 Item").performClick()
        assertEquals(listOf("share out Balloons=Jo"), calls)
    }

    @Test
    fun `Cancel closes Share Out without giving anything out`() {
        show()
        openShareOut()

        button("Cancel").performClick()
        compose.waitUntil(5_000) { !shows("Who's helping?") }
        assertTrue(calls.isEmpty())
    }

    /** On Robolectric's default screen, as the other alerts with a text field: there Compose goes idle. */
    @Test
    @Config(qualifiers = ROBOLECTRIC_DEFAULT_SCREEN)
    fun `Add Someone asks for a name, in iOS's words, and adds them`() {
        show()
        openShareOut()

        button("Add Someone").performClick()
        compose.onNode(hasText("Add Someone") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("For someone without ClearList, like a child. Everyone on the list sees the name.").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and !hasTestTag("add-item")).performTextInput("Lily")
        compose.onNode(hasText("Add") and hasAnyAncestor(isDialog())).performClick()

        assertEquals(listOf("add Lily"), calls)
        // The sheet stays open.
        compose.onNodeWithText("Who's helping?").assertIsDisplayed()
    }

    @Test
    fun `Take Turns' toast shows above the add bar, announced politely`() {
        show(example.copy(toast = ListToast(ListToast.Kind.TOOK_TURNS)))

        compose
            .onNode(hasText("Everyone's moved on to the next person's items"), useUnmergedTree = true)
            .assertIsDisplayed()
        compose
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasText("Everyone's moved on to the next person's items"),
            ).assertIsDisplayed()
    }
}
