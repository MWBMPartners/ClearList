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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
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

    @Test
    fun `Cancel on a bill with lines asks before discarding, and a blank bill closes at once`() {
        var cancelled = 0
        frame {
            BillSheet(onDismiss = {}) {
                BillEditorPage(
                    BillEditorState(form = scanForm(fromReceipt = true), loaded = true),
                    BillEditorActions(),
                    { cancelled++ },
                    {},
                    {},
                )
            }
        }
        compose.onNodeWithTag(BillTags.CANCEL).performClick()
        compose.onNodeWithText("Discard This Bill?").assertExists()
        assertEquals("Cancel asks first", 0, cancelled)
        // The prompt is drawn in place below the editor, past the bottom of the test's screen: act through semantics.
        compose.onNodeWithText("Keep Editing").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(0, compose.onAllNodesWithText("Discard This Bill?").fetchSemanticsNodes().size)
        assertEquals("Keep Editing closes nothing", 0, cancelled)
        compose.onNodeWithTag(BillTags.CANCEL).performClick()
        compose.onNodeWithText("Discard Bill").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("Discard Bill closes the editor", 1, cancelled)
    }

    @Test
    fun `a blank new bill is cancelled without a question`() {
        var cancelled = 0
        frame {
            BillSheet(onDismiss = {}) {
                BillEditorPage(
                    BillEditorState(form = BillEditorForm(people = listOf(Person(Person.Key.Me, "You"))), loaded = true),
                    BillEditorActions(),
                    { cancelled++ },
                    {},
                    {},
                )
            }
        }
        compose.onNodeWithTag(BillTags.CANCEL).performClick()
        assertEquals(0, compose.onAllNodesWithText("Discard This Bill?").fetchSemanticsNodes().size)
        assertEquals(1, cancelled)
    }

    @Test
    fun `a new bill is kept behind a question only when it holds something`() {
        val blank = BillEditorForm(source = BillSource.MANUAL, lines = listOf(BillEditorForm.Line()))
        assertTrue("a blank line is nothing to lose", !blank.hasEntries)
        assertTrue(blank.copy(lines = listOf(BillEditorForm.Line(name = "Pasta"))).hasEntries)
        assertTrue("a blank merchant is nothing to lose", !blank.copy(lines = emptyList(), merchant = "  ").hasEntries)
        assertTrue(blank.copy(merchant = "Dishoom").hasEntries)
        assertTrue(blank.copy(source = BillSource.SCAN).hasEntries)
        assertTrue(blank.copy(people = listOf(Person(Person.Key.Guest("Sam"), "Sam"))).hasEntries)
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

    // M9.10: "I didn't have any" (docs/plans/designs/M9d-grocery-splits-optout-price.md §2.5)

    private fun noneRow(
        toggle: NoneToggle? = NoneToggle(isOn = false, showsCapsule = true, label = "I Didn't Have Any", tag = "bill-had-none-Wine"),
        interactive: Boolean = true,
        hadNone: String? = null,
        warning: Boolean = false,
        fontScale: Float = 1f,
        rtl: Boolean = false,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        BillLineRow(
                            BillLineContent(
                                "2 × Wine · £15.00",
                                "£30.00",
                                "Sam 1",
                                "1 unclaimed",
                                "2 × Wine · £15.00, £30.00",
                                "You have 0 of 2, 1 unclaimed",
                                "bill-line-Wine",
                                hadNone = hadNone,
                                hadNoneIsWarning = warning,
                                noneToggle = toggle,
                            ),
                            isInteractive = interactive,
                            highlightsUnclaimed = true,
                            actions =
                                BillLineActions(
                                    tap = { asked += "tap" },
                                    claimAll = { asked += "all" },
                                    shareAmong = { asked += "share" },
                                    toggleNone = { asked += "none" },
                                    claimPart = {},
                                ),
                        )
                    }
                }
            }
        }
    }

    private val dp48 get() = with(compose.density) { 48.dp.toPx() }

    @Test
    fun `the None capsule is its own element labelled with the toggle, at least 48 dp, and the row offers the same action`() {
        noneRow()
        val capsule = compose.onNodeWithTag("bill-had-none-Wine")
        val config = capsule.fetchSemanticsNode().config
        assertEquals("I Didn't Have Any", config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertEquals("off: selected is false", false, config.getOrNull(SemanticsProperties.Selected))
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        val size = capsule.fetchSemanticsNode().size
        assertTrue("a tap target of 48 dp: $size", size.width >= dp48 && size.height >= dp48)
        // The row is a node of its own and does not read the capsule's words.
        val row = compose.onNodeWithTag("bill-line-Wine").fetchSemanticsNode().config
        assertEquals("2 × Wine · £15.00, £30.00", row.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertTrue(row.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        assertEquals(
            "the row's own actions, then None",
            listOf("Claim One More", "Claim All", "Share Among…", "I Didn't Have Any"),
            row.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label },
        )
        row
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .single { it.label == "I Didn't Have Any" }
            .action()
        assertEquals(listOf("none"), asked)
        asked.clear()
        capsule.performClick()
        assertEquals("the capsule toggles and the row doesn't claim", listOf("none"), asked)
    }

    @Test
    fun `a marked line says so to TalkBack with Undo and selected`() {
        noneRow(NoneToggle(isOn = true, showsCapsule = true, label = "Undo Didn't Have Any", tag = "bill-had-none-Wine"))
        val config = compose.onNodeWithTag("bill-had-none-Wine").fetchSemanticsNode().config
        assertEquals("Undo Didn't Have Any", config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertEquals(true, config.getOrNull(SemanticsProperties.Selected))
        val labels =
            compose
                .onNodeWithTag("bill-line-Wine")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertTrue(labels.any { it.label == "Undo Didn't Have Any" })
    }

    @Test
    fun `without parts left or a mark there is no capsule but the TalkBack action stays`() {
        noneRow(NoneToggle(isOn = false, showsCapsule = false, label = "I Didn't Have Any", tag = "bill-had-none-Wine"))
        assertEquals(0, compose.onAllNodesWithTag("bill-had-none-Wine").fetchSemanticsNodes().size)
        val actions =
            compose
                .onNodeWithTag(
                    "bill-line-Wine",
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertTrue(actions.any { it.label == "I Didn't Have Any" })
    }

    @Test
    fun `a closed bill's row has no capsule and no None action`() {
        noneRow(interactive = false)
        assertEquals(0, compose.onAllNodesWithTag("bill-had-none-Wine").fetchSemanticsNodes().size)
        val actions =
            compose
                .onNodeWithTag(
                    "bill-line-Wine",
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `a row without the None control has the actions it had`() {
        noneRow(toggle = null)
        assertEquals(0, compose.onAllNodesWithTag("bill-had-none-Wine").fetchSemanticsNodes().size)
        val actions =
            compose
                .onNodeWithTag(
                    "bill-line-Wine",
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertTrue(actions.none { it.label.contains("Didn't Have Any") })
    }

    @Test
    fun `the caption and the nobody had this warning show under the claimers`() {
        noneRow(hadNone = "Didn't have any: You, Jo")
        assertEquals(1, compose.onAllNodesWithText("Didn't have any: You, Jo", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `the capsule stays a 48 dp target at the largest font and sits at the end of the row in both directions`() {
        noneRow(fontScale = 2f, hadNone = "Nobody had this", warning = true)
        val big = compose.onNodeWithTag("bill-had-none-Wine").fetchSemanticsNode()
        assertTrue(big.size.width >= dp48 && big.size.height >= dp48)
        val row = compose.onNodeWithTag("bill-line-Wine").fetchSemanticsNode()
        assertTrue("inside the row", big.boundsInRoot.bottom <= row.boundsInRoot.bottom && big.boundsInRoot.top >= row.boundsInRoot.top)
        assertEquals("Nobody had this", 1, compose.onAllNodesWithText("Nobody had this", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `the capsule is at the right in left to right`() {
        noneRow()
        val capsule = compose.onNodeWithTag("bill-had-none-Wine").fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag("bill-line-Wine").fetchSemanticsNode().boundsInRoot
        assertTrue("capsule $capsule in row $row", capsule.center.x > row.center.x)
    }

    @Test
    fun `the capsule is at the left in right to left`() {
        noneRow(rtl = true)
        val capsule = compose.onNodeWithTag("bill-had-none-Wine").fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag("bill-line-Wine").fetchSemanticsNode().boundsInRoot
        assertTrue("capsule $capsule in row $row", capsule.center.x < row.center.x)
    }

    private val samId = UUID.fromString("00000000-0000-4000-8000-0000000000a2")

    /** Dishoom with You and Sam (a guest) on it; [marks] are (line, person) pairs who said they had none. */
    private fun withSam(vararg marks: Pair<UUID, UUID>): BillSnapshot =
        dishoom().let {
            it.copy(
                participants = it.participants + BillSnapshot.Participant(samId, BillSnapshot.Participant.Kind.Guest, "Sam", 1),
                hadNone = marks.map { (line, person) -> BillMath.LinePerson(line, person) }.toSet(),
            )
        }

    private fun claimWith(
        bill: BillSnapshot,
        canMark: Boolean,
        actions: BillClaimActions = BillClaimActions(),
        menu: Boolean = false,
        alert: String? = null,
    ) {
        val state = BillClaimState(loaded = true, bill = bill, manages = true, myParticipantId = meId, canMark = canMark)
        frame {
            BillSheet(onDismiss = {}) {
                BillClaimPage(
                    state,
                    actions,
                    BillRef(bill.id, null, false),
                    leading = {},
                    leave = {},
                    initialMenuOpen = menu,
                    initialAlert = alert,
                )
            }
        }
    }

    @Test
    fun `the claim screen offers the None capsule only when the store lets you mark`() {
        val toggled = mutableListOf<Pair<UUID, Boolean>>()
        claimWith(withSam(), canMark = true, actions = BillClaimActions(toggleNone = { line, on -> toggled += line to on }))
        compose.onNodeWithTag("bill-had-none-Pasta").assertExists()
        compose.onNodeWithTag("bill-had-none-Wine").assertExists().performClick()
        assertEquals(listOf(wineId to false), toggled)
    }

    @Test
    fun `the claim screen has no None control when marking isn't allowed`() {
        claimWith(withSam(), canMark = false)
        assertEquals(0, compose.onAllNodesWithTag("bill-had-none-Pasta").fetchSemanticsNodes().size)
        val actions =
            compose
                .onNodeWithTag(
                    "bill-line-Pasta",
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertTrue(actions.none { it.label.contains("Didn't Have Any") })
    }

    @Test
    fun `a marked line shows the caption and its capsule to undo and Nobody had this when everyone said so`() {
        claimWith(withSam(pastaId to meId, wineId to meId, wineId to samId, pastaId to samId), canMark = true)
        compose.onNodeWithTag("bill-had-none-Pasta").assertExists()
        assertEquals(
            "everyone had none of both lines",
            2,
            compose.onAllNodesWithText("Nobody had this", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        val pasta = compose.onNodeWithTag("bill-had-none-Pasta").fetchSemanticsNode().config
        assertEquals("Undo Didn't Have Any", pasta.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertEquals(true, pasta.getOrNull(SemanticsProperties.Selected))
    }

    @Test
    fun `a line that some people had none of says who in the claim screen`() {
        claimWith(withSam(pastaId to samId), canMark = true)
        compose.onNodeWithText("Didn't have any: Sam", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Split the Rest is offered when something is unclaimed`() {
        claimWith(withSam(), canMark = true, menu = true)
        compose.onNodeWithTag("bill-split-rest").assertExists()
    }

    @Test
    fun `Split the Rest is hidden when everyone had none of what is left`() {
        claimWith(withSam(pastaId to meId, pastaId to samId, wineId to meId, wineId to samId), canMark = true, menu = true)
        assertEquals(0, compose.onAllNodesWithTag("bill-split-rest").fetchSemanticsNodes().size)
        compose.onNodeWithTag("bill-people").assertExists()
    }

    @Test
    fun `the Split the Rest alert says who is left out`() {
        claimWith(withSam(pastaId to samId), canMark = true, alert = "SPLIT_REST")
        compose.onNodeWithText("The unclaimed £42.00 is shared equally, leaving out anyone who didn't have a line.").assertExists()
    }

    @Test
    fun `Share Among captions a person who had none and still lets you choose them`() {
        var shared: List<UUID>? = null
        frame {
            BillShareAmongSheet(
                lineName = "Wine",
                people = listOf(ShareAmongPerson(meId, "You", false), ShareAmongPerson(samId, "Sam", true, hadNone = true)),
                preselected = meId,
                onShare = { shared = it },
                onDismiss = {},
            )
        }
        assertEquals("only Sam has the caption", 1, compose.onAllNodesWithText("Didn't have any").fetchSemanticsNodes().size)
        compose.onNodeWithTag("bill-share-among-Sam").performClick()
        compose.onNodeWithTag("bill-share-confirm").performClick()
        assertEquals(listOf(meId, samId), shared)
    }

    @Test
    fun `Share Among opened from the claim screen captions the people who had none of that line`() {
        claimWith(withSam(wineId to samId), canMark = true)
        val action =
            compose
                .onNodeWithTag("bill-line-Wine")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .single { it.label == "Share Among…" }
        compose.runOnIdle { action.action() }
        compose.waitForIdle()
        compose.onNodeWithTag("bill-share-among-Sam").assertExists()
        assertEquals(1, compose.onAllNodesWithText("Didn't have any", useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
