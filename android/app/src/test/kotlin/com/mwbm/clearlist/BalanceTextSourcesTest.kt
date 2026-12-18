package com.mwbm.clearlist

import com.mwbm.clearlist.core.featureslogic.BalanceLedger
import com.mwbm.clearlist.core.featureslogic.BalanceMath
import com.mwbm.clearlist.core.featureslogic.BalanceNames
import com.mwbm.clearlist.core.featureslogic.BalanceParty
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BalanceText
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.ConvertedPlan
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import com.mwbm.clearlist.core.featureslogic.PendingPayment
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.RecurrenceDates
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The balances' words and rules in `:core:features-logic` against the Swift they port (holiday plan M8,
 * docs/plans/designs/M8-balances.md §2, §9.3–9.4): iOS keeps them as English literals in UtilitiesBalanceText.swift,
 * UtilitiesPaymentLinks.swift, UtilitiesBalances.swift and UtilitiesRecurrence.swift, and so does Android (the module has no
 * resources), as IosBillSourcesTest pins `:core:data`'s refusals. Each Swift text is checked where iOS writes it, and the
 * Kotlin's answer word for word, so a change there fails here until Android follows.
 */
class BalanceTextSourcesTest {
    private fun swift(name: String): String {
        val root = IosSources.inputDir()
        return File(root, "Clearlist/$name").readText()
    }

    private val text by lazy { swift("UtilitiesBalanceText.swift") }
    private val links by lazy { swift("UtilitiesPaymentLinks.swift") }
    private val balances by lazy { swift("UtilitiesBalances.swift") }
    private val recurrence by lazy { swift("UtilitiesRecurrence.swift") }

    private val gb = Locale.forLanguageTag("en-GB")
    private val me = "m:me"
    private val sam = "m:sam"
    private val alex = "m:alex"
    private val names = BalanceNames(me, mapOf("sam" to "Sam", "alex" to "Alex"), onList = setOf("me", "sam"))
    private val ledger = BalanceLedger()

    private fun assertSwift(
        source: String,
        snippet: String,
    ) = assertTrue("iOS writes: $snippet", snippet in source)

    @Test
    fun `the balance sentences are iOS's`() {
        assertSwift(text, "\"You're owed \\(money(net, currency, locale))\"")
        assertEquals("You're owed £10.00", BalanceText.position(1000, "GBP", gb))
        assertSwift(text, "\"You owe \\(money(-net, currency, locale))\"")
        assertEquals("You owe £10.00", BalanceText.position(-1000, "GBP", gb))
        assertSwift(text, "lines.isEmpty ? [allSettled] : lines")
        assertSwift(text, "static let allSettled = \"${BalanceText.ALL_SETTLED}\"")
        assertEquals(listOf("You're all settled up"), BalanceText.summary(ledger, names, gb))

        val table = FxTable("2026-11-12", mapOf("EUR" to 1_000_000L, "GBP" to 500_000L))

        fun position(
            pounds: Long,
            euros: Long,
        ) = BalanceLedger(nets = mapOf("GBP" to mapOf(me to pounds, sam to -pounds), "EUR" to mapOf(me to euros, sam to -euros)))
        assertSwift(text, "\"In total you're owed ≈ \\(money(total, home, locale))\"")
        assertEquals("In total you're owed ≈ £5.00", BalanceText.total(position(1000, -1000), names, "GBP", table, gb))
        assertSwift(text, "\"In total you owe ≈ \\(money(-total, home, locale))\"")
        assertEquals("In total you owe ≈ £5.00", BalanceText.total(position(-1000, 1000), names, "GBP", table, gb))
        assertSwift(text, "return \"In total you're even\"")
        assertEquals("In total you're even", BalanceText.total(position(500, -1000), names, "GBP", table, gb))

        assertSwift(text, "return \"You owe \\(names.name(row.to, in: ledger)) \\(amount)\"")
        assertEquals("You owe Sam £23.40", BalanceText.row(BalanceRow("GBP", me, sam, 2340), names, ledger, gb))
        assertSwift(text, "return \"\\(names.name(row.from, in: ledger)) owes you \\(amount)\"")
        assertEquals("Sam owes you £23.40", BalanceText.row(BalanceRow("GBP", sam, me, 2340), names, ledger, gb))
        assertSwift(text, "return \"\\(names.name(row.from, in: ledger)) owes \\(names.name(row.to, in: ledger)) \\(amount)\"")
        assertEquals("Sam owes Alex £23.40", BalanceText.row(BalanceRow("GBP", sam, alex, 2340), names, ledger, gb))

        assertSwift(text, "\"≈ \\(money(minor, home, locale))\"")
        assertEquals("≈ £8.36", BalanceText.converted(836, "GBP", gb))
        assertSwift(text, "\"about \\(money(minor, home, locale))\"")
        assertEquals("about £8.36", BalanceText.convertedSpoken(836, "GBP", gb))
        assertSwift(text, "static let leftTheList = \"${BalanceText.LEFT_THE_LIST}\"")
        assertSwift(text, "static let everyoneSettled = \"${BalanceText.EVERYONE_SETTLED}\"")
        assertSwift(text, "label += \", \" + convertedSpoken(convertedMinor, home: home, locale: locale)")
        assertSwift(text, "label += \", \" + leftTheList")
        assertEquals(
            "Sam owes Alex £23.40, about £8.36, Left the list",
            BalanceText.rowLabel(BalanceRow("GBP", sam, alex, 2340), names, ledger, 836, "GBP", gb),
        )
        assertSwift(text, "\"\\(prefix)-\\(names.name(row.from, in: ledger))-\\(names.name(row.to, in: ledger))-\\(row.currency)\"")
        assertEquals("balances-settle-Sam-You-GBP", BalanceText.identifier("balances-settle", BalanceRow("GBP", sam, me, 1), names, ledger))
        assertSwift(text, ") sent, waiting for \\(names.name(payment.to, in: ledger)) to confirm\"")
        assertEquals(
            "£23.40 sent, waiting for Sam to confirm",
            BalanceText.pending(PendingPayment("GBP", me, sam, 2340, listOf(UUID(0, 1))), names, ledger, gb),
        )
    }

    @Test
    fun `the former members, notes, payments and footer are iOS's`() {
        assertSwift(text, "\"Former members owe you \\(text)\"")
        assertEquals("Former members owe you £7.00", BalanceText.former(me, 700, "GBP", names, ledger, gb))
        assertSwift(text, "\"You owe former members \\(text)\"")
        assertEquals("You owe former members £7.00", BalanceText.former(me, -700, "GBP", names, ledger, gb))
        assertSwift(text, "\"Former members owe \\(name) \\(text)\"")
        assertEquals("Former members owe Sam £7.00", BalanceText.former(sam, 700, "GBP", names, ledger, gb))
        assertSwift(text, "\"\\(name) owes former members \\(text)\"")
        assertEquals("Sam owes former members £7.00", BalanceText.former(sam, -700, "GBP", names, ledger, gb))
        assertSwift(text, "static let formerFooter = \"${BalanceText.FORMER_FOOTER}\"")
        assertSwift(text, "\"\\(money(minor, currency, locale)) still unclaimed isn't counted.\"")
        assertEquals("£5.00 still unclaimed isn't counted.", BalanceText.unclaimed(500, "GBP", gb))
        assertSwift(text, "\"One bill has no payer, so it isn't counted.\"")
        assertEquals("One bill has no payer, so it isn't counted.", BalanceText.noPayer(1))
        assertSwift(text, "\"\\(count) bills have no payer, so they aren't counted.\"")
        assertEquals("2 bills have no payer, so they aren't counted.", BalanceText.noPayer(2))

        fun paid(
            from: String,
            to: String,
        ) = BillSettlementSnapshot(
            UUID(0, 1),
            null,
            null,
            BillSettlementSnapshot.Party.Member(from),
            BillSettlementSnapshot.Party.Member(to),
            2340,
            "GBP",
        )
        assertSwift(text, "return \"You paid \\(names.name(to, in: ledger)) \\(amount)\"")
        assertEquals("You paid Sam £23.40", BalanceText.payment(paid("me", "sam"), names, ledger, gb))
        assertSwift(text, "return \"\\(names.name(from, in: ledger)) paid you \\(amount)\"")
        assertEquals("Sam paid you £23.40", BalanceText.payment(paid("sam", "me"), names, ledger, gb))
        assertSwift(text, "return \"\\(names.name(from, in: ledger)) paid \\(names.name(to, in: ledger)) \\(amount)\"")
        assertEquals("Sam paid Alex £23.40", BalanceText.payment(paid("sam", "alex"), names, ledger, gb))
        assertSwift(text, "\"Settled together as \\(money(minor, currency, locale))\"")
        assertEquals(
            "Settled together as £27.99",
            BalanceText.settledTogether(paid("me", "sam").copy(paidMinor = 2799, paidCurrency = "GBP"), gb),
        )
        assertSwift(text, "static let compliance = \"${BalanceText.COMPLIANCE}\"")
        assertSwift(text, "\"Rates from the European Central Bank, \\(BillText.dateText(table.date, locale: locale) ?? table.date)\"")
        assertEquals(
            "Rates from the European Central Bank, 12 Nov 2026",
            BalanceText.rates(FxTable("2026-11-12", mapOf("EUR" to 1_000_000L)), gb),
        )
        assertSwift(text, "\"No exchange rate for \\(codes.sorted().joined(separator: \", \")).\"")
        assertEquals("No exchange rate for AED, KWD.", BalanceText.noRate(listOf("KWD", "AED")))
    }

    @Test
    fun `the settle up sheet and the names are iOS's`() {
        assertSwift(text, "return \"You owe \\(names.name(to, in: ledger))\"")
        assertEquals("You owe Sam", BalanceText.settleTitle(me, sam, names, ledger))
        assertSwift(text, "return \"\\(names.name(from, in: ledger)) owes you\"")
        assertEquals("Sam owes you", BalanceText.settleTitle(sam, me, names, ledger))
        assertSwift(text, "return \"\\(names.name(from, in: ledger)) owes \\(names.name(to, in: ledger))\"")
        assertEquals("Sam owes Alex", BalanceText.settleTitle(sam, alex, names, ledger))
        assertSwift(text, "\"Enter an amount up to \\(money(minor, currency, locale)).\"")
        assertEquals("Enter an amount up to £23.40.", BalanceText.amountLimit(2340, "GBP", gb))
        assertSwift(text, "\"Settle Everything in \\(home)\"")
        assertEquals("Settle Everything in GBP", BalanceText.convertToggle("GBP"))
        assertSwift(text, "\"\\(signed(ownSigned, currency, locale)) ≈ \\(signed(homeSigned, plan.paidCurrency, locale))\"")
        assertSwift(text, "minor < 0 ? \"−\" + money(-minor, currency, locale) : money(minor, currency, locale)")
        val plan = ConvertedPlan(me, sam, mapOf("EUR" to -1000L), mapOf("EUR" to -836L), sam, 836, "GBP", "2026-11-12", emptyList())
        assertEquals("€10.00 ≈ £8.36", BalanceText.part(plan, "EUR", gb))
        assertEquals("−€10.00 ≈ −£8.36", BalanceText.part(plan.copy(payer = me), "EUR", gb))
        assertSwift(text, "\"Total \\(money(plan.paid, plan.paidCurrency, locale))\"")
        assertEquals("Total £8.36", BalanceText.planTotal(plan, gb))
        // The toggle's spoken value keeps its state (the M8 milestone review).
        assertSwift(text, "\"\\(isOn ? \"On\" : \"Off\"), \\(planTotal(plan, locale: locale))\"")
        assertEquals("On, Total £8.36", BalanceText.convertValue(plan, true, gb))
        assertEquals("Off, Total £8.36", BalanceText.convertValue(plan, false, gb))
        // The names: "You", "Former members", the list's name, the stamped one, "Member", "Guest".
        assertSwift(text, "if isMe(key) { return \"You\" }")
        assertSwift(text, "if key == PartyKey.former { return \"Former members\" }")
        assertSwift(text, "return ledger.parties[key]?.name.flatMap(Self.nonEmpty) ?? \"Member\"")
        assertSwift(text, "return ledger.parties[key]?.name.flatMap(Self.nonEmpty) ?? \"Guest\"")
        val parties =
            mapOf(
                "g:x" to BalanceParty("g:x", BalanceParty.Kind.Guest, " Kim "),
                "m:z" to BalanceParty("m:z", BalanceParty.Kind.Member("z")),
            )
        val named = BalanceLedger(parties = parties)
        assertEquals(
            listOf("You", "You", "Former members", "Sam", "Member", "Kim", "Guest"),
            listOf(me, PartyKey.ME, PartyKey.FORMER, sam, "m:z", "g:x", "g:y").map { names.name(it, named) },
        )
    }

    @Test
    fun `the payment links and the maths' bounds are iOS's`() {
        for (provider in PaymentProvider.entries) {
            val case = "case .${provider.raw}: return"
            assertSwift(links, "case ${provider.raw}\n")
            assertSwift(links, "$case \"${provider.displayName}\"")
            assertSwift(links, "$case \"${provider.domain}\"")
            assertSwift(links, "$case \"${provider.rule}\"")
        }
        assertSwift(links, "for scheme in [\"https://\", \"http://\"] where text.hasPrefix(scheme) {")
        assertSwift(links, "if text.hasPrefix(\"www.\") { text.removeFirst(4) }")
        assertSwift(links, "(provider == .paypal ? [\"paypal.com/paypalme/\"] : [])")
        assertSwift(links, "func isOffered(currency: String) -> Bool { self != .monzo || currency == \"GBP\" }")
        assertSwift(links, "var carriesAmount: Bool { self != .revolut }")
        assertSwift(links, "let prefix = \"https://\" + provider.domain + \"/\"")
        assertSwift(balances, "static let me = \"${PartyKey.ME}\"")
        assertSwift(balances, "static let former = \"${PartyKey.FORMER}\"")
        assertSwift(balances, "\"m:\" + userID.lowercased()")
        assertSwift(balances, "return \"g:\" + digest.map { String(format: \"%02x\", \$0) }.joined()")
        assertSwift(balances, "static let exactLimit = ${BalanceMath.EXACT_LIMIT}")
        assertSwift(balances, "static let maxRow: Int64 = 1_000_000_000")
        assertEquals(1_000_000_000L, BalanceMath.MAX_ROW)
        assertSwift(balances, "static let maxRows = ${BalanceMath.MAX_ROWS}")
        assertSwift(recurrence, "static let maxShares: Int64 = ${QuickExpense.MAX_SHARES}")
        assertSwift(recurrence, "static let repeatsValues = ${RecurrenceDates.REPEATS_VALUES.joinToString(", ", "[", "]") { "\"$it\"" }}")
        // The converted plan's status (dcb8b23a): the other party's, whichever way the net goes.
        assertSwift(balances, "status: status(recipient: converted.other, recorder: recorder))")
        assertSwift(balances, "status: status(recipient: row.to, recorder: recorder))")
    }
}
