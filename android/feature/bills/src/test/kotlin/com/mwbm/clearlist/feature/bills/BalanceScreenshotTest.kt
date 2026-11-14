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
import com.mwbm.clearlist.core.data.PaymentHandles
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.QuickSplit
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.Locale
import java.util.UUID

private const val QUALIFIERS = "en-rGB-w402dp-h874dp-hdpi"

private val list = UUID.fromString("00000000-0000-4000-8000-0000000000f1")
private val rates = FxTable.parse("""{"base":"EUR","date":"2026-11-12","rates":{"EUR":"1","GBP":"0.83595"}}""")

private fun id(n: Int) = UUID.fromString("00000000-0000-4000-8000-%012x".format(n))

/** A closed bill with one line shared by the people in [parts] (member ids, or null for a former member), paid by [payer]. */
private fun shared(
    n: Int,
    merchant: String,
    currency: String,
    total: Long,
    payer: Int,
    people: List<String?>,
    source: BillSource = BillSource.EXPENSE,
    claimed: Boolean = true,
    paid: Boolean = true,
): BillSnapshot {
    val places = people.indices.map { id(n * 10 + it) }
    val line = id(n * 10 + 9)
    val parts = QuickSplit.parts(people.map { 1L })
    return BillSnapshot(
        id = id(n),
        listId = list,
        source = source,
        payerParticipantId = if (paid) places[payer] else null,
        currency = currency,
        merchant = merchant,
        status = BillStatus.CLOSED,
        createdAt = Instant.parse("2026-11-0${n}T19:00:00Z"),
        participants =
            people.mapIndexed { i, user ->
                BillSnapshot.Participant(
                    places[i],
                    if (user == null) BillSnapshot.Participant.Kind.Former else BillSnapshot.Participant.Kind.Member(user),
                    null,
                    i,
                )
            },
        lines = listOf(BillSnapshot.Line(line, merchant, 1, null, total, 0)),
        claims = if (claimed) places.zip(parts).map { (p, n2) -> BillMath.Claim(line, p, n2) } else emptyList(),
    )
}

/**
 * The balances screens (holiday plan M8, docs/plans/designs/M8-balances.md §10): Balances with transfers, former members, notes and
 * a payment; with Waiting to Be Confirmed (one to answer, one waiting, one declined); empty; Settle Up per currency, converted, as
 * Mark as Sent with pay buttons; Add Expense equally and by shares; Recurring Bills' list and editor. Native light unless the
 * name says, as src/test/screenshots/bills/<name>.png.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = QUALIFIERS)
class BalanceScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Composable
    private fun Frame(
        dark: Boolean = false,
        rtl: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
            CompositionLocalProvider(
                LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                LocalPromptWindow provides InPlacePrompts,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) { Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() } }
        }
    }

    private fun shoot(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        Locale.setDefault(Locale.UK)
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { Frame(dark, rtl, content) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/$name.png")
    }

    /** What the balances show: I owe Sam, Alex owes Sam, a former member owes me, a EUR bill (so ≈ and rates show), and the notes. */
    private val full: BalancesState
        get() {
            val bills =
                listOf(
                    shared(1, "Taxi", "GBP", 3000, 1, listOf(Ids.ME, Ids.SAM, Ids.ALEX)),
                    shared(2, "Dishoom", "GBP", 1200, 0, listOf(Ids.ME, null), BillSource.SCAN),
                    shared(3, "Trattoria", "EUR", 4800, 0, listOf(Ids.ME, Ids.OLIVE)),
                    shared(4, "Market", "GBP", 500, 0, listOf(Ids.ME, Ids.SAM), claimed = false),
                    shared(5, "Kiosk", "GBP", 800, 0, listOf(Ids.ME, Ids.SAM), paid = false),
                )
            val paid = payment(Ids.SAM, Ids.ME, 1000, list, at = 86_400, status = BillSettlementStatus.CONFIRMED)
            return balancesState(bills = bills, live = listOf(paid), list = list, table = rates, pulled = emptySet())
        }

    @Test
    fun balances() = shoot("balances") { BillSheet(onDismiss = {}) { BalancesPage(full, BalancesActions()) } }

    @Test
    fun balancesDark() = shoot("balances-dark", dark = true) { BillSheet(onDismiss = {}) { BalancesPage(full, BalancesActions()) } }

    @Test
    fun balancesRightToLeft() = shoot("balances-rtl", rtl = true) { BillSheet(onDismiss = {}) { BalancesPage(full, BalancesActions()) } }

    @Test
    fun balancesWaitingToBeConfirmed() {
        val group = UUID.randomUUID()
        val state =
            balancesState(
                bills = listOf(shared(1, "Taxi", "GBP", 3000, 1, listOf(Ids.ME, Ids.SAM, Ids.ALEX))),
                live =
                    listOf(
                        // Alex says they paid me; I recorded a payment to Sam; Vera paid Paula; a converted settle-up from Olive.
                        payment(Ids.ALEX, Ids.ME, 2340, list, at = 300),
                        payment(Ids.ME, Ids.SAM, 1000, list, at = 200),
                        payment(Ids.VERA, Ids.PAULA, 2340, list, at = 100, by = Ids.VERA),
                        payment(Ids.OLIVE, Ids.ME, 2340, list, group = group, by = Ids.OLIVE, paid = 2799L to "GBP", at = 400),
                        payment(
                            Ids.ME,
                            Ids.OLIVE,
                            1000,
                            list,
                            currency = "EUR",
                            group = group,
                            by = Ids.OLIVE,
                            paid = 2799L to "GBP",
                            at = 400,
                        ),
                    ),
                declined = listOf(payment(Ids.ME, Ids.SAM, 500, list, at = 50)),
                list = list,
            )
        shoot("balances-pending") { BillSheet(onDismiss = {}) { BalancesPage(state, BalancesActions()) } }
    }

    @Test
    fun balancesEmpty() =
        shoot("balances-empty") { BillSheet(onDismiss = {}) { BalancesPage(balancesState(list = list), BalancesActions()) } }

    // Settle Up

    private fun owing(vararg rows: BalanceRow) =
        checkNotNull(
            balancesState(
                bills = listOf(shared(1, "Taxi", "GBP", 3000, 1, listOf(Ids.ME, Ids.SAM, Ids.ALEX))),
                list = list,
                table = rates,
            ).context,
        ).copy(rows = rows.toList())

    private val iOweSam = BalanceRow("GBP", PartyKey.member(Ids.ME), PartyKey.member(Ids.SAM), 1000)
    private val samOwesMe = BalanceRow("EUR", PartyKey.member(Ids.SAM), PartyKey.member(Ids.ME), 1500)

    @Test
    fun settleUp() {
        val sam = PaymentHandles(monzo = "sam-smith", paypal = "samsmith", revolut = "samsmith1")
        shoot("settle-up") {
            SettleUpContent(owing(iOweSam, samOwesMe), iOweSam, mapOf(Ids.SAM to sam), true, true, record = {}, onDismiss = {})
        }
    }

    @Test
    fun settleUpConverted() {
        val sam = PaymentHandles(monzo = "sam-smith")
        shoot("settle-up-converted") {
            SettleUpContent(
                owing(iOweSam, samOwesMe),
                iOweSam,
                mapOf(Ids.SAM to sam),
                true,
                true,
                record = {},
                onDismiss = {},
                initialConvert = true,
            )
        }
    }

    @Test
    fun settleUpNoLinks() =
        shoot("settle-up-no-links") {
            SettleUpContent(owing(iOweSam), iOweSam, mapOf(Ids.SAM to PaymentHandles()), true, true, record = {}, onDismiss = {})
        }

    // Add Expense

    private fun taxi(byShares: Boolean): QuickExpenseState {
        var form =
            ExpenseForm("Taxi", "30.00", "GBP", "2026-11-12", people = listOf(ExpenseForm.Person(BillPerson.Me, "You")), locale = Locale.UK)
        form =
            form
                .addingGuest("Sam")
                .first
                .addingGuest("Alex")
                .first
        if (byShares) {
            form =
                form.copy(
                    byShares = true,
                    amountText = "100.00",
                    people =
                        form.people.mapIndexed { i, p ->
                            p.copy(
                                shares =
                                    if (i ==
                                        0
                                    ) {
                                        2
                                    } else {
                                        1
                                    },
                            )
                        },
                )
        }
        return QuickExpenseState(form = form)
    }

    @Test
    fun addExpenseEqually() =
        shoot("add-expense") { BillSheet(onDismiss = {}) { QuickExpensePage(taxi(false), QuickExpenseActions(), onCancel = {}) } }

    @Test
    fun addExpenseByShares() =
        shoot("add-expense-shares") { BillSheet(onDismiss = {}) { QuickExpensePage(taxi(true), QuickExpenseActions(), onCancel = {}) } }

    // Recurring Bills

    private fun rent(paused: Boolean = false) =
        RecurrenceSnapshot(
            id = id(70),
            listId = list,
            createdBy = Ids.SAM,
            name = "Rent",
            currency = "GBP",
            amountMinor = 120_000,
            repeats = "monthly",
            anchorDate = "2026-11-01",
            payer = RecurrenceSnapshot.Payer.Member(Ids.SAM),
            shares = listOf(RecurrenceSnapshot.Share(Ids.ME, null, 1, 360_360), RecurrenceSnapshot.Share(Ids.SAM, null, 1, 360_360)),
            paused = paused,
            nextDue = "2026-12-01",
        )

    @Test
    fun recurringBills() {
        val state =
            RecurringBillsState(
                listOf(rent(), rent(paused = true).copy(id = id(71), name = "Cleaner", repeats = "biweekly", amountMinor = 4_000)),
                canCreate = true,
                loaded = true,
            )
        shoot("recurring-list") { RecurringBillsContent(state, null, {}, {}, {}, {}) }
    }

    @Test
    fun recurringBillsEmpty() =
        shoot("recurring-empty") { RecurringBillsContent(RecurringBillsState(canCreate = true, loaded = true), null, {}, {}, {}, {}) }

    @Test
    fun recurringEditor() {
        var form =
            ExpenseForm(
                "Rent",
                "1200.00",
                "GBP",
                "2026-11-01",
                people = listOf(ExpenseForm.Person(BillPerson.Me, "You"), ExpenseForm.Person(BillPerson.Member(Ids.SAM), "Sam")),
                locale = Locale.UK,
            )
        form = form.copy(payer = BillPerson.Member(Ids.SAM))
        val state =
            RecurringEditorState(
                form = form,
                repeats = "monthly",
                canEdit = true,
                isNew = false,
                problems = emptyList<RecurrenceDraft.Problem>(),
            )
        shoot("recurring-editor") {
            BillSheet(onDismiss = {}) { RecurringEditorPage(state, RecurringEditorActions(), "2026-11-12", onCancel = {}) }
        }
    }
}

/** Balances at the largest font scale: the rows stack, the footer wraps. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = QUALIFIERS, fontScale = 2.0f)
class BalanceLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun balancesAtFontScale2() {
        Locale.setDefault(Locale.UK)
        val bills =
            listOf(
                shared(1, "Taxi", "GBP", 3000, 1, listOf(Ids.ME, Ids.SAM, Ids.ALEX)),
                shared(3, "Trattoria", "EUR", 4800, 0, listOf(Ids.ME, Ids.OLIVE)),
            )
        val state = balancesState(bills = bills, list = list, table = rates, pulled = emptySet())
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp), LocalPromptWindow provides InPlacePrompts) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                        BillSheet(onDismiss = {}) { BalancesPage(state, BalancesActions()) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/balances-font-2.png")
    }
}
