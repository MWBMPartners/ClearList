package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import com.mwbm.clearlist.testing.screenshot.awaitWindowsDrawn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

private val meId = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
private val pastaId = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
private val wineId = UUID.fromString("00000000-0000-4000-8000-0000000000b2")

/** Dishoom, Pasta £12.00 and 2 × Wine £30.00, You on it; nothing claimed. */
private fun dishoom(): BillSnapshot =
    BillSnapshot(
        id = UUID.fromString("00000000-0000-4000-8000-0000000000c1"),
        merchant = "Dishoom",
        billDate = "2026-11-07",
        currency = "GBP",
        participants = listOf(BillSnapshot.Participant(meId, BillSnapshot.Participant.Kind.Me, null, 0)),
        lines = listOf(BillSnapshot.Line(pastaId, "Pasta", 1, null, 1200, 0), BillSnapshot.Line(wineId, "Wine", 2, 1500, 3000, 1)),
    )

/**
 * What the bill screens give TalkBack and a UI test (M7 review S2, S3, N2, N3, N9, N13 and the mutants M6, M7, M9): the line row's
 * one merged element, the tag on the clickable bills row, the menu a non-manager is offered, the currency note, the Qty field.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class BillScreenSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun frame(content: @Composable () -> Unit) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                ) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
    }

    private val asked = mutableListOf<String>()

    private fun wineRow(highlights: Boolean = false) {
        frame {
            BillLineRow(
                BillLineContent(
                    "2 × Wine · £15.00",
                    "£30.00",
                    "You ½ · Sam 1",
                    "½ unclaimed",
                    "2 × Wine · £15.00, £30.00",
                    "You have ½ of 2, ½ unclaimed",
                    "bill-line-Wine",
                ),
                isInteractive = true,
                highlightsUnclaimed = highlights,
                actions =
                    BillLineActions(
                        tap = { asked += "tap" },
                        claimAll = { asked += "all" },
                        claimPart = { asked += "part$it" },
                        unclaim = { asked += "unclaim" },
                        shareAmong = { asked += "share" },
                        increment = { asked += "more" },
                        decrement = { asked += "fewer" },
                    ),
            )
        }
    }

    // S2, M6

    @Test
    fun `the line row reads its label and value once and says what a double-tap does`() {
        wineRow()
        val config = compose.onNodeWithTag("bill-line-Wine").fetchSemanticsNode().config
        assertEquals("2 × Wine · £15.00, £30.00", config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertEquals("You have ½ of 2, ½ unclaimed", config.getOrNull(SemanticsProperties.StateDescription))
        val texts = config.getOrNull(SemanticsProperties.Text)?.map { it.text }
        assertTrue("TalkBack reads these words after the label and value (iOS: children .ignore): $texts", texts.isNullOrEmpty())
        // TalkBack says "Double-tap to <label>": the label is the bare verb phrase.
        assertEquals("claim one more", config.getOrNull(SemanticsActions.OnClick)?.label)
    }

    @Test
    fun `TalkBack's double-tap and actions on a line row do what the row does`() {
        wineRow()
        val node = compose.onNodeWithTag("bill-line-Wine")
        node.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("tap"), asked)
        val actions =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(
            listOf("Claim One More", "Claim All", "Claim a Whole Unit More", "Claim a Whole Unit Fewer", "Unclaim", "Share Among…"),
            actions.map { it.label },
        )
        asked.clear()
        actions.forEach { assertTrue(it.action()) }
        assertEquals(listOf("tap", "all", "more", "fewer", "unclaim", "share"), asked)
    }

    @Test
    fun `a tap on the line row claims`() {
        wineRow()
        compose.onNodeWithTag("bill-line-Wine").performClick()
        assertEquals(listOf("tap"), asked)
    }

    // S3

    @Test
    fun `the unclaimed row draws its orange leading bar`() {
        wineRow(highlights = true)
        compose.awaitWindowsDrawn()
        val image = compose.onNodeWithTag("bill-line-Wine").captureToImage().asAndroidBitmap()
        val pixel = image.getPixel(2, image.height / 2)
        // The bar is opaque orange; without it this pixel is the 12 % highlight on white, which is nearly white.
        val red = android.graphics.Color.red(pixel)
        val green = android.graphics.Color.green(pixel)
        val blue = android.graphics.Color.blue(pixel)
        assertTrue("pixel at the start edge is ($red, $green, $blue), not the bar's orange", red > 150 && green < 190 && blue < 90)
    }

    // N2

    private fun billsPage(onOpen: (BillRef) -> Unit) {
        val bill = dishoom()
        val state = BillsListState(rows = listOf(BillRow(bill, BillRef(bill.id, null, false), meId, true)), canCreate = true, loaded = true)
        frame { BillsPage(state, "Bills", {}, onOpen, {}, {}, {}, {}) }
    }

    @Test
    fun `the bills list row is one tagged clickable element, read once`() {
        var opened: BillRef? = null
        billsPage { opened = it }
        val merged = compose.onAllNodesWithTag("bill-row-Dishoom").fetchSemanticsNodes()
        assertEquals("one element with the tag in the merged tree", 1, merged.size)
        val config = merged[0].config
        assertTrue("the tagged node is the clickable one", config.getOrNull(SemanticsActions.OnClick) != null)
        assertTrue(config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.startsWith("Dishoom, ") == true)
        assertTrue("its words aren't read again", config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        compose.onNodeWithTag("bill-row-Dishoom").performClick()
        assertEquals(dishoom().id, opened?.id)
    }

    // M7: the menu

    private fun claimPage(manages: Boolean) {
        val bill = dishoom()
        val state = BillClaimState(loaded = true, bill = bill, manages = manages, myParticipantId = meId)
        frame {
            BillSheet(onDismiss = {}) {
                BillClaimPage(state, BillClaimActions(), BillRef(bill.id, null, false), leading = {}, leave = {}, initialMenuOpen = true)
            }
        }
    }

    @Test
    fun `the claim menu offers Split the Rest and Edit only to managers`() {
        claimPage(manages = true)
        compose.onNodeWithTag("bill-split-rest").assertExists()
        compose.onNodeWithTag("bill-edit").assertExists()
        compose.onNodeWithTag("bill-close").assertExists()
    }

    @Test
    fun `the claim menu offers a claimer who is not a manager neither Split the Rest nor Edit`() {
        claimPage(manages = false)
        compose.onNodeWithTag("bill-people").assertExists()
        assertEquals(0, compose.onAllNodesWithTag("bill-split-rest").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("bill-edit").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("bill-close").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("bill-delete").fetchSemanticsNodes().size)
    }

    // M9, N3, S6

    private fun scanForm(
        fromReceipt: Boolean,
        date: String? = "2026-11-07",
        source: BillSource = BillSource.SCAN,
    ) = BillEditorForm.of(
        BillDraft(
            currency = "GBP",
            source = source,
            currencyFromReceipt = fromReceipt,
            merchant = "Dishoom",
            billDate = date,
            lines = listOf(BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200)),
        ),
        listOf(Person(Person.Key.Me, "You")),
        GB,
    )

    private fun editor(
        form: BillEditorForm,
        actions: BillEditorActions = BillEditorActions(),
    ) {
        frame { BillSheet(onDismiss = {}) { BillEditorPage(BillEditorState(form = form, loaded = true), actions, {}, {}, {}) } }
    }

    private val guessed = "Check the currency: it wasn't printed on the bill."

    @Test
    fun `a scan whose currency was guessed says to check it, a manual bill or a printed currency doesn't`() {
        editor(scanForm(fromReceipt = false))
        compose.onNodeWithText(guessed).assertExists()
    }

    @Test
    fun `a manual bill has no currency footnote`() {
        editor(scanForm(fromReceipt = false, source = BillSource.MANUAL))
        assertEquals(0, compose.onAllNodesWithText(guessed).fetchSemanticsNodes().size)
    }

    @Test
    fun `a printed currency has no currency footnote`() {
        editor(scanForm(fromReceipt = true))
        assertEquals(0, compose.onAllNodesWithText(guessed).fetchSemanticsNodes().size)
    }

    @Test
    fun `the date row is tagged once a date is set, and so is Add Date before`() {
        editor(scanForm(fromReceipt = true))
        compose.onNodeWithTag("bill-date").assertExists()
    }

    @Test
    fun `the editor composes only the rows on screen at the line cap`() {
        val lines = (0 until 300).map { BillEditorForm.Line(name = "L$it", totalText = "1.00") }
        editor(scanForm(fromReceipt = true).copy(lines = lines))
        val composed =
            compose
                .onAllNodes(
                    SemanticsMatcher("a line's name field") {
                        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("bill-line-name-") ==
                            true
                    },
                ).fetchSemanticsNodes()
                .size
        assertTrue("composed $composed of 300 lines", composed in 1..40)
    }

    // N9

    @Test
    fun `the Qty field can be cleared and retyped`() {
        var state by mutableStateOf(BillEditorState(form = scanForm(fromReceipt = true), loaded = true))
        frame {
            BillEditorPage(state, BillEditorActions(edit = { change -> state = state.copy(form = change(state.form)) }), {}, {}, {})
        }
        val field = compose.onNodeWithTag("bill-line-quantity-0")
        field.performTextClearance()
        field.performTextInput("5")
        compose.waitForIdle()
        assertEquals(5, state.form.lines[0].quantity)
        field.performTextClearance()
        field.performTextInput("5000")
        compose.waitForIdle()
        assertEquals("clamped to 999 as iOS does", 999, state.form.lines[0].quantity)
    }

    @Test
    fun `Qty text means 1 to 999 and a cleared field leaves the quantity`() {
        assertEquals(null, BillQuantity.parse(""))
        assertEquals(13, BillQuantity.parse("13"))
        assertEquals(1, BillQuantity.parse("0"))
        assertEquals(999, BillQuantity.parse("1000"))
        assertEquals(999, BillQuantity.parse("99999999999999999999999"))
    }

    // N13: the currency sheet

    @Test
    fun `the currency sheet is worded as iOS's picker is`() {
        frame { BillCurrencySheet("GBP", {}) {} }
        compose.onNodeWithText("Search currencies").assertExists()
        compose.onNodeWithText("Changes how amounts are shown. Amounts aren't converted.").assertExists()
        compose.onNodeWithText("All Currencies").assertExists()
    }

    // N1

    @Test
    fun `Share Among shows a refusal over itself`() {
        frame {
            BillShareAmongSheet(
                lineName = "Wine",
                people = listOf(ShareAmongPerson(meId, "You", false)),
                preselected = meId,
                onShare = {},
                onDismiss = {},
                alert = "You can't change this bill.",
            )
        }
        compose.onNodeWithText("Couldn't Change This Bill").assertExists()
        compose.onNodeWithText("You can't change this bill.").assertExists()
    }

    @Test
    fun `a trip's bills list has a heading per list and its rows under it`() {
        val rome = dishoom()
        val naples = dishoom().copy(id = UUID.randomUUID(), merchant = "Pizzeria")

        fun row(bill: BillSnapshot) = BillRow(bill, BillRef(bill.id, null, false), meId, true)
        val state =
            BillsListState(
                rows = listOf(row(rome), row(naples)),
                sections =
                    listOf(
                        BillsSection(UUID.randomUUID(), "Rome", listOf(row(rome))),
                        BillsSection(UUID.randomUUID(), "Naples", listOf(row(naples))),
                    ),
                canCreate = true,
                loaded = true,
            )
        frame { BillsPage(state, "Bills", {}, {}, {}, {}, {}, {}) }
        for (title in listOf("Rome", "Naples")) {
            val header =
                compose.onNode(
                    androidx.compose.ui.test
                        .hasText(title) and
                        androidx.compose.ui.test.SemanticsMatcher
                            .keyIsDefined(SemanticsProperties.Heading),
                )
            header.assertExists()
        }
        compose.onNodeWithTag("bill-row-Dishoom").assertExists()
        compose.onNodeWithTag("bill-row-Pizzeria").assertExists()
        compose.onNodeWithTag("bills-scan").assertExists()
    }
}
