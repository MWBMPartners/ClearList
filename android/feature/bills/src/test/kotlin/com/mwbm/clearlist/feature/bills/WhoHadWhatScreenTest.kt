package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.GrocerySplitPrepared
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

internal const val SPLIT_QUALIFIERS = "en-rGB-w402dp-h874dp-hdpi"

private const val SAM = "00000000-0000-4000-8000-0000000000c2"
private const val JO = "00000000-0000-4000-8000-0000000000c3"

/**
 * The iOS UI test's shop: Milk is Sam's, Eggs were added by Jo, Bread is nobody's; Alex (You), Sam and Jo are on it, 2 of 3 lines matched,
 * offline (the adders couldn't be asked).
 */
internal fun splitShopForm(offline: Boolean = true): BillEditorForm {
    val draft =
        BillDraft(
            currency = "GBP",
            source = BillSource.SCAN,
            currencyFromReceipt = true,
            merchant = "Split Shop Tesco",
            billDate = "2026-11-12",
            receiptId = UUID.fromString("00000000-0000-4000-8000-0000000000d1"),
            lines =
                listOf(
                    BillDraft.Line(name = "Milk", quantity = 1, totalMinor = 175, claimants = listOf(BillPerson.Member(SAM))),
                    BillDraft.Line(name = "Eggs", quantity = 1, totalMinor = 325, claimants = listOf(BillPerson.Member(JO))),
                    BillDraft.Line(name = "Bread", quantity = 1, totalMinor = 280),
                ),
            receiptTotalMinor = 780,
        )
    val people = listOf(Person(Person.Key.Me, "You"), Person(Person.Key.Member(SAM), "Sam"), Person(Person.Key.Member(JO), "Jo"))
    return BillEditorForm.of(draft, people, GB, GrocerySplitPrepared.GroceryNote(matchedLines = 2, totalLines = 3, offline = offline))
}

/**
 * Who Had What as TalkBack and a tap reach it (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.2; iOS
 * `assignRow`, ViewsBillEditorView.swift:305-349): one element per line, the menu, the footer's lines and the split sheet's own states.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SPLIT_QUALIFIERS)
class WhoHadWhatScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var form by mutableStateOf(splitShopForm())
    private var scale by mutableStateOf<Float?>(null)
    private val calls = mutableListOf<String>()

    private fun show(
        fontScale: Float? = null,
        content: @Composable () -> Unit = {
            BillEditorPage(
                BillEditorState(form = form, loaded = true),
                BillEditorActions(edit = { change -> form = change(form) }),
                onCancel = {},
                onSaved = {},
                onSavedClose = {},
            )
        },
    ) {
        scale = fontScale
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                val density = LocalDensity.current
                val fontScale = scale
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                    LocalDensity provides if (fontScale != null) Density(density.density, fontScale) else density,
                ) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.waitForIdle()
    }

    private fun reveal(tag: String) {
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasScrollToNodeAction(),
            ).performScrollToNode(hasTestTag(tag))
        compose.waitForIdle()
    }

    private fun row(index: Int) = compose.onNodeWithTag(GrocerySplitTags.assign(index))

    @Test
    fun `a grocery split's editor is titled Split Receipt and has Who Had What after Lines`() {
        show()
        compose.onNodeWithText("Split Receipt").assertIsDisplayed()
        reveal(GrocerySplitTags.assign(0))
        compose.onNodeWithText("Who Had What").assertIsDisplayed()
    }

    @Test
    fun `any other bill is titled New Bill and has no Who Had What`() {
        form = splitShopForm().copy(receiptId = null, grocery = null)
        show()
        compose.onNodeWithText("New Bill").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Who Had What")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasTestTag(GrocerySplitTags.assign(0))).fetchSemanticsNodes().size)
    }

    @Test
    fun `each line is one element read as its name, who had it, and a hint to choose`() {
        show()
        reveal(GrocerySplitTags.assign(2))
        val read =
            (0..2).map { i ->
                val config = row(i).fetchSemanticsNode().config
                Triple(
                    config.getOrNull(SemanticsProperties.ContentDescription)?.single(),
                    config.getOrNull(SemanticsProperties.StateDescription),
                    config.getOrNull(SemanticsActions.OnClick)?.label,
                )
            }
        assertEquals(
            listOf(
                Triple("Milk", "Sam", "choose who had it"),
                Triple("Eggs", "Jo", "choose who had it"),
                Triple("Bread", "Unclaimed", "choose who had it"),
            ),
            read,
        )
        // The words are in the row's label and value, so they aren't read a third time.
        assertTrue(
            row(0)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .isNullOrEmpty(),
        )
    }

    @Test
    fun `the menu offers Unclaimed, each person on the bill and Everyone, and choosing Everyone shares the line`() {
        show()
        reveal(GrocerySplitTags.assign(2))
        row(2).performClick()
        for (entry in listOf("Unclaimed", "You", "Sam", "Jo", "Everyone")) {
            assertTrue("$entry is offered", compose.onAllNodes(hasText(entry)).fetchSemanticsNodes().isNotEmpty())
        }
        compose.onNode(hasText("Everyone")).performClick()
        compose.waitForIdle()
        assertEquals("Shared by 3", row(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        // And one person: Sam alone.
        row(2).performClick()
        compose
            .onNode(
                hasText("Sam") and
                    androidx.compose.ui.test
                        .hasAnyAncestor(
                            androidx.compose.ui.test
                                .isPopup(),
                        ),
            ).performClick()
        compose.waitForIdle()
        assertEquals("Sam", row(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        // TalkBack's own double-tap opens the menu too.
        row(1)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action
            ?.invoke()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Everyone")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `someone taken off the bill leaves their lines Unclaimed in the rows`() {
        show()
        reveal(GrocerySplitTags.assign(0))
        form = form.copy(people = form.people.mapIndexed { i, p -> if (i == 1) p.copy(included = false) else p })
        compose.waitForIdle()
        assertEquals("Unclaimed", row(0).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        form = form.copy(people = form.people.map { it.copy(included = true) })
        compose.waitForIdle()
        assertEquals("Sam", row(0).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun `the footer says how many lines matched and, offline, that names were used`() {
        show()
        reveal(GrocerySplitTags.OFFLINE)
        assertEquals(
            listOf("2 of 3 lines matched to the list."),
            compose
                .onNodeWithTag(GrocerySplitTags.MATCHED)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .map { it.text },
        )
        compose
            .onNodeWithText(
                "Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.",
            ).assertIsDisplayed()
        compose.onNodeWithTag(GrocerySplitTags.OFFLINE).assertIsDisplayed()
        compose.onNodeWithText("You're offline, so items are matched to who added them by name.").assertIsDisplayed()
    }

    @Test
    fun `online there is no offline line`() {
        form = splitShopForm(offline = false)
        show()
        reveal(GrocerySplitTags.MATCHED)
        compose.onNodeWithTag(GrocerySplitTags.MATCHED).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasTestTag(GrocerySplitTags.OFFLINE)).fetchSemanticsNodes().size)
    }

    @Test
    fun `at accessibility font sizes the who goes under the name, and below them it stays beside it`() {
        // Beside the name, the row is one line tall; under it, two. The switch is at 1.5, as the claim rows' is.
        show(fontScale = 1.49f)
        reveal(GrocerySplitTags.assign(0))
        val beside = row(0).fetchSemanticsNode().boundsInRoot.height
        scale = 1.5f
        compose.waitForIdle()
        reveal(GrocerySplitTags.assign(0))
        val under = row(0).fetchSemanticsNode().boundsInRoot.height
        assertTrue("under $under should be taller than beside $beside", under > beside * 1.3f)
    }

    // The split sheet's own states

    private val target = ClearList(name = "Split shop", isSharedRemotely = true)

    @Test
    fun `while the items are matched the sheet says so and Cancel closes it`() {
        show {
            GrocerySplitContent(
                GrocerySplitRequest(target, GrocerySplitRequest.Kind.Open(UUID.randomUUID())),
                GrocerySplitState(),
                onSaved = {},
                onAlreadySplit = {},
                onOpenSplit = {},
                onDismissAlreadySplit = {},
                onClosed = { calls += "closed" },
            )
        }
        compose.onNodeWithTag(GrocerySplitTags.MATCHING).assertIsDisplayed()
        compose.onNodeWithText("Matching items to people…").assertIsDisplayed()
        compose.onNodeWithText("Split Receipt").assertIsDisplayed()
        compose.onNodeWithTag(BillTags.CANCEL).performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf("closed"), calls)
    }

    @Test
    fun `already split offers Open Split and OK over the sheet`() {
        show {
            GrocerySplitContent(
                GrocerySplitRequest(target, GrocerySplitRequest.Kind.Open(UUID.randomUUID())),
                GrocerySplitState(alreadySplit = true),
                onSaved = {},
                onAlreadySplit = {},
                onOpenSplit = { calls += "open" },
                onDismissAlreadySplit = { calls += "dismiss" },
                onClosed = { calls += "closed" },
            )
        }
        compose.onNodeWithText("Receipt Already Split").assertIsDisplayed()
        compose.onNodeWithText("This receipt has a split on this list. Open it to see who had what.").assertIsDisplayed()
        compose.onNodeWithTag(GrocerySplitTags.OPEN_SPLIT).performClick()
        assertEquals(listOf("open"), calls)
        compose.onNodeWithText("OK").performClick()
        assertTrue(calls.first() == "open" && "dismiss" in calls)
    }
}
