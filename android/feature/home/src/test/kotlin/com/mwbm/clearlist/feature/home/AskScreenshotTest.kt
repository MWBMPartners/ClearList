package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ask.AskCardState
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskSessionState
import com.mwbm.clearlist.core.data.ask.AskStage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskDate
import com.mwbm.clearlist.core.featureslogic.AskProposalCard
import com.mwbm.clearlist.core.featureslogic.AskProposalState
import com.mwbm.clearlist.core.featureslogic.AskProposalText
import com.mwbm.clearlist.core.featureslogic.AskReply
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AskResult
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID

/**
 * Ask ClearList in all five styles, light, dark, at twice the text size and right to left
 * (src/test/screenshots/ask/<screen>-<style>-<mode>.png). Made-up words.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class AskScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        screen: String,
        content: @Composable () -> Unit,
    ) {
        if (mode == "large") RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                val direction = if (mode == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/ask/$screen-${style.raw}-$mode.png")
    }

    private fun card(
        index: Int,
        json: String,
        state: AskProposalState = AskProposalState.Ready,
        shared: Boolean = false,
    ): AskCardState {
        val proposal = AskProposal(Json.parseToJsonElement(json).jsonObject)
        val words = AskProposalText.make(proposal) { AskProposalText.Subject("Groceries") }
        return AskCardState(
            AskProposalCard(index, proposal, "token", state),
            if (shared) words.copy(sharedNotice = AskText(AskWord.SHARED_NOTICE)) else words,
            listId = UUID(0, 1),
            canUndo = state is AskProposalState.Done,
        )
    }

    @Test
    fun answer() {
        val cards =
            listOf(
                card(
                    0,
                    """{"action":"item.add","target":{"type":"list","id":"l","revision":"d","shared":true},""" +
                        """"params":{"items":["Plum jam","Rye bread"]},"needsApproval":true}""",
                    shared = true,
                ),
                card(
                    1,
                    """{"action":"item.add","target":{"type":"list","id":"l","revision":"d","shared":false},""" +
                        """"params":{"items":["Oat milk"]},"needsApproval":true}""",
                    state = AskProposalState.Done(AskText(AskWord.DONE)),
                ),
            )
        val reply = AskReply.Proposals(AskResult("r", "action_proposals", ""), cards.map { it.card })
        shoot("answer") {
            AskSheetContent("What should I add for breakfast?", AskSessionState(AskStage.Answered(reply, cards)), AskSheetActions())
        }
    }

    @Test
    fun preview() {
        val plan =
            AskContext.Plan(
                records =
                    listOf(
                        AskContext.Record("r1", "list", "l", "d", false, "Groceries", listOf("Plum jam", "Ring about the delivery")),
                    ),
                picked = listOf("l"),
                shows = listOf("Groceries: 2 items"),
                leftOut = 1,
            )
        shoot("preview") {
            AskSheetContent("What should I add to Groceries?", AskSessionState(AskStage.Preview(plan)), AskSheetActions())
        }
    }

    @Test
    fun card() {
        shoot("card") {
            Column(Modifier.padding(16.dp)) {
                AskCommandCardView(
                    AskCommandCard(
                        AskText.of(AskWord.ADDED, "Plum jam", "Groceries"),
                        buttons =
                            listOf(
                                AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem),
                                AskCommandCard.Button(AskText(AskWord.ADD), AskCommandCard.Press.Lists, prominent = true),
                            ),
                        undo = null,
                    ),
                ) {}
            }
        }
    }

    /** A change to an item names its list, and a booking's move says what the trip's others will see. */
    @Test
    fun booking() {
        val tick =
            AskProposal(
                Json
                    .parseToJsonElement(
                        """{"action":"item.mark","target":{"type":"item","id":"i","revision":"d","shared":true},""" +
                            """"params":{"state":"done"},"needsApproval":true}""",
                    ).jsonObject,
            )
        val words = AskProposalText.make(tick) { AskProposalText.Subject("Plum jam", list = "Groceries") }
        val goes =
            listOf(AskWord.BOOKING_REFERENCE, AskWord.BOOKING_NOTE, AskWord.BOOKING_PRICE, AskWord.BOOKING_TIMES, AskWord.BOOKING_PLACE)
                .map { AskText(it) }
        shoot("booking") {
            Column(Modifier.padding(16.dp)) {
                AskCommandCardView(
                    AskCommandCard(
                        AskText.of(AskWord.BOOKING_TITLE, "Lisbon"),
                        rows =
                            listOf(
                                AskCommandCard.Row(AskText.of(AskWord.BOOKING_NOW_ON, "Hotel Alfama", "To Do")),
                                AskCommandCard.Row(AskText.of(AskWord.BOOKING_OTHERS_SEE_WITH, "Lisbon", goes)),
                            ),
                        buttons =
                            listOf(
                                AskCommandCard.Button(
                                    AskText(AskWord.BOOKING_MOVE),
                                    AskCommandCard.Press.MoveBooking(UUID(0, 2).toString(), UUID(0, 3).toString()),
                                    prominent = true,
                                ),
                            ),
                        undo = null,
                    ),
                ) {}
            }
            AskSheetContent(
                "Tick off the plum jam",
                AskSessionState(
                    AskStage.Answered(
                        AskReply.Proposals(AskResult("r", "action_proposals", ""), emptyList()),
                        listOf(AskCardState(AskProposalCard(0, tick, "token", AskProposalState.Ready), words, UUID(0, 1), false)),
                    ),
                ),
                AskSheetActions(),
            )
        }
    }

    /** Everything one receipt says, as the box on Home answers it. */
    @Test
    fun receiptCard() {
        shootCard(
            "receipt-card",
            AskCommandCard(
                shopDay,
                rows =
                    listOf(
                        AskCommandCard.Row(AskText.of(AskWord.RECEIPTS_QUANTITY, 2, "Oat Milk"), amount = "£3.00"),
                        AskCommandCard.Row(AskText.plain("Extra Mature West Country Cheddar Cheese"), amount = "£4.25"),
                        AskCommandCard.Row(AskText(AskWord.RECEIPTS_TOTAL), amount = "£7.25"),
                        AskCommandCard.Row(AskText.of(AskWord.RECEIPTS_PAID, "Visa")),
                        AskCommandCard.Row(AskText.of(AskWord.RECEIPTS_ADDRESS, "1 Test Street")),
                    ),
                buttons =
                    listOf(
                        AskCommandCard.Button(
                            AskText(AskWord.OPEN_RECEIPT),
                            AskCommandCard.Press.Receipts(receiptId = UUID(0, 1)),
                            prominent = true,
                        ),
                        AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem),
                    ),
                undo = null,
            ),
        )
    }

    /** A sum over several receipts: what was counted, then each receipt, which opens. */
    @Test
    fun receiptsSpent() {
        shootCard(
            "receipts-spent",
            AskCommandCard(
                AskText.of(AskWord.RECEIPTS_ON, AskText.of(AskWord.RECEIPTS_SPENT, "£1,234.50"), "milk"),
                rows =
                    listOf(
                        AskCommandCard.Row(AskText.of(AskWord.RECEIPTS_ADDED_UP, 2)),
                        AskCommandCard.Row(AskText.plain("Semi Skimmed Milk 4 Pints"), amount = "£1,233.00"),
                        AskCommandCard.Row(AskText.plain("Oat Milk"), amount = "£1.50"),
                        AskCommandCard.Row(shopDay, amount = "£1,240.00", receiptId = UUID(0, 1)),
                        AskCommandCard.Row(shopDay, amount = "£9.00", receiptId = UUID(0, 2)),
                    ),
                buttons =
                    listOf(
                        AskCommandCard.Button(AskText(AskWord.OPEN_RECEIPTS), AskCommandCard.Press.Receipts("milk")),
                        AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem),
                    ),
                undo = null,
            ),
        )
    }

    private val shopDay get() = AskText.of(AskWord.RECEIPTS_SHOP_DAY, "Corner Shop", AskDate(Instant.parse("2026-10-27T12:00:00Z")))

    private fun shootCard(
        name: String,
        card: AskCommandCard,
    ) = shoot(name) { Column(Modifier.padding(16.dp)) { AskCommandCardView(card) {} } }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun variants(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                listOf("light", "dark", "large", "rtl").map { arrayOf(style, it) }
            }
    }
}
