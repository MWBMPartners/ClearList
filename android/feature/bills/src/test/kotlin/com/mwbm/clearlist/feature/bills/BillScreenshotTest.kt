package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID

private const val QUALIFIERS = "en-rGB-w402dp-h874dp-hdpi"

private val me = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
private val sam = UUID.fromString("00000000-0000-4000-8000-0000000000a2")
private val pasta = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
private val wine = UUID.fromString("00000000-0000-4000-8000-0000000000b2")

/** The iOS screenshots' bill (m7-shots-fix): Pasta £12.00, 2 × Wine £30.00; You and Sam (a guest); You paid. */
private fun shotBill(
    claimed: Boolean = false,
    closed: Boolean = false,
): BillSnapshot =
    BillSnapshot(
        id = UUID.fromString("00000000-0000-4000-8000-0000000000c1"),
        merchant = "Dishoom",
        billDate = "2026-11-07",
        currency = "GBP",
        payerParticipantId = me,
        createdAt = Instant.parse("2026-11-07T19:00:00Z"),
        status = if (closed) BillStatus.CLOSED else BillStatus.OPEN,
        participants =
            listOf(
                BillSnapshot.Participant(me, BillSnapshot.Participant.Kind.Me, null, 0),
                BillSnapshot.Participant(sam, BillSnapshot.Participant.Kind.Guest, "Sam", 1),
            ),
        lines = listOf(BillSnapshot.Line(pasta, "Pasta", 1, null, 1200, 0), BillSnapshot.Line(wine, "Wine", 2, 1500, 3000, 1)),
        claims =
            if (claimed) {
                listOf(
                    BillMath.Claim(pasta, me, BillMath.PARTS_PER_UNIT),
                    BillMath.Claim(wine, sam, BillMath.PARTS_PER_UNIT),
                    BillMath.Claim(
                        wine,
                        me,
                        BillMath.PARTS_PER_UNIT / 2,
                    ),
                )
            } else {
                emptyList()
            },
    )

@Composable
private fun Frame(
    rtl: Boolean = false,
    content: @Composable () -> Unit,
) {
    ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
        CompositionLocalProvider(
            LocalSheetWindow provides inPlaceSheetWindow(62.dp),
            LocalPromptWindow provides InPlacePrompts,
            LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
        }
    }
}

@Composable
private fun Claim(
    bill: BillSnapshot,
    manages: Boolean = true,
) {
    val state = BillClaimState(loaded = true, bill = bill, manages = manages, myParticipantId = me)
    BillSheet(onDismiss = {}) { close ->
        BillClaimPage(
            state,
            BillClaimActions(),
            BillRef(bill.id, null, false),
            leading = {},
            leave = {},
            done = {
                com.mwbm.clearlist.core.designsystem.component
                    .SheetButton("Done", barButtonText(), onClick = close)
            },
        )
    }
}

/**
 * The bill screens (holiday plan M7 §6, iOS m7-shots-fix): the claim screen open and closed, at font scale 2.0 and right to left,
 * the editor and the bills list, Native light, as src/test/screenshots/bills/<name>.png.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = QUALIFIERS)
class BillScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        rtl: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { Frame(rtl, content) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/$name.png")
    }

    @Test
    fun claimOpen() = shoot("claim-open") { Claim(shotBill()) }

    @Test
    fun claimPartlyClaimed() = shoot("claim-claimed") { Claim(shotBill(claimed = true)) }

    @Test
    fun claimClosed() = shoot("claim-closed") { Claim(shotBill(claimed = true, closed = true)) }

    @Test
    fun claimRightToLeft() = shoot("claim-rtl", rtl = true) { Claim(shotBill()) }

    @Test
    fun editor() =
        shoot("editor") {
            val draft =
                BillDraft(
                    currency = "GBP",
                    source = BillSource.SCAN,
                    merchant = "Dishoom",
                    billDate = "2026-11-07",
                    lines =
                        listOf(
                            BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200),
                            BillDraft.Line(name = "Wine", quantity = 2, unitPriceMinor = 1500, totalMinor = 3000),
                        ),
                    service = BillMath.Extra(420, com.mwbm.clearlist.core.featureslogic.BillSplit.EQUAL),
                    receiptTotalMinor = 4620,
                )
            val form = BillEditorForm.of(draft, listOf(Person(Person.Key.Me, "You"), Person(Person.Key.Guest("Sam"), "Sam")), GB)
            BillSheet(onDismiss = {}) { close ->
                BillEditorPage(BillEditorState(form = form, loaded = true), BillEditorActions(), close, {}, {})
            }
        }

    @Test
    fun billsList() =
        shoot("bills-list") {
            val bills =
                listOf(
                    shotBill(),
                    shotBill(
                        claimed = true,
                        closed = true,
                    ).copy(id = UUID.randomUUID(), merchant = "Pizza Pilgrims", billDate = "2026-10-30"),
                )
            val state =
                BillsListState(
                    rows = bills.map { BillRow(it, BillRef(it.id, null, false), me, true) },
                    canCreate = true,
                    loaded = true,
                    myUserId = null,
                )
            BillSheet(onDismiss = {}) { close ->
                BillsPage(state, "Bills", {}, {}, {}, {}, {}, {}, done = {
                    com.mwbm.clearlist.core.designsystem.component
                        .SheetButton("Done", barButtonText(), onClick = close)
                })
            }
        }

    /** A trip's bills (seams review S1; iOS trip-bills-by-stop): a section headed by the stop's name. */
    @Test
    fun tripBillsByStop() =
        shoot("trip-bills-by-stop") {
            val bill = shotBill().copy(merchant = "Trattoria", billDate = null, claims = emptyList())
            val row = BillRow(bill, BillRef(bill.id, null, false), me, true)
            val state =
                BillsListState(
                    rows = listOf(row),
                    sections = listOf(BillsSection(UUID.randomUUID(), "Rome", listOf(row))),
                    canCreate = true,
                    loaded = true,
                )
            BillSheet(onDismiss = {}) { close ->
                BillsPage(state, "Bills", {}, {}, {}, {}, {}, {}, done = {
                    com.mwbm.clearlist.core.designsystem.component
                        .SheetButton("Done", barButtonText(), onClick = close)
                })
            }
        }
}

/** The claim screen at the largest font scale: the rows stack, the total card scrolls. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = QUALIFIERS, fontScale = 2.0f)
class BillLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun claimAtFontScale2() {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { Frame { Claim(shotBill(claimed = true)) } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/claim-font-2.png")
    }
}
