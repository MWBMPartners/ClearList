package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.SwiftText
import java.util.Locale

// The sentences of the Balances screen and the Settle Up sheet (holiday plan M8, docs/plans/designs/M8-balances.md §9.3,
// §9.4, §9.9) from a ledger, the people's names and the home currency. A port of iOS's UtilitiesBalanceText.swift, whose
// words are English literals there too; :app's BalanceTextSourcesTest pins each against the Swift. Money is
// `MinorUnits.text`, the platform's currency words ("£23.40"), as iOS's `MinorUnits.text`.

/**
 * Who is who in a balance (iOS `BalanceNames`, UtilitiesBalanceText.swift:12-51): "You" for the device's user; a member by
 * the list's name for them, else the newest name stamped on their bills, else "Member"; a guest by their spelling; "Former
 * members" pooled.
 */
public class BalanceNames(
    /** The device's user's key: `m:<my id>` on shared scopes, `me` on personal ones. */
    public val myKey: String,
    members: Map<String, String> = emptyMap(),
    onList: Set<String>? = null,
) {
    /**
     * The list's (trip root's) members' names, by lowercase user id (`BillNames`'s; the first of two ids that differ only by
     * case wins).
     */
    public val members: Map<String, String> =
        LinkedHashMap<String, String>().also { map -> members.forEach { (id, name) -> map.putIfAbsent(SwiftText.lowercased(id), name) } }

    /** The lowercase user ids still on the list, or null when unknown (then nobody reads "Left the list"). */
    public val onList: Set<String>? = onList?.mapTo(HashSet(), SwiftText::lowercased)

    public fun isMe(key: String): Boolean = key == myKey || key == PartyKey.ME

    /** The name to show for [key]. */
    public fun name(
        key: String,
        ledger: BalanceLedger,
    ): String {
        if (isMe(key)) return "You"
        if (key == PartyKey.FORMER) return "Former members"
        val userId = PartyKey.userId(key)
        if (userId != null) {
            members[userId]?.let(::nonEmpty)?.let { return it }
            return ledger.parties[key]?.name?.let(::nonEmpty) ?: "Member"
        }
        return ledger.parties[key]?.name?.let(::nonEmpty) ?: "Guest"
    }

    /** A member who's no longer on the list ("Left the list"); never me or a guest. */
    public fun hasLeft(key: String): Boolean {
        if (isMe(key)) return false
        val userId = PartyKey.userId(key) ?: return false
        val onList = onList ?: return false
        return userId !in onList
    }

    private fun nonEmpty(text: String): String? = SwiftText.trimmed(text).takeIf { it.isNotEmpty() }
}

/** iOS `BalanceText` (UtilitiesBalanceText.swift:53-237). */
public object BalanceText {
    private fun money(
        minor: Long,
        currency: String,
        locale: Locale,
    ): String = MinorUnits.text(minor, currency, locale)

    // Summary (§9.3 item 1)

    /** "You're owed £10.00" / "You owe £10.00" for my net in one currency (null when it's 0). */
    public fun position(
        net: Long,
        currency: String,
        locale: Locale = Locale.getDefault(),
    ): String? =
        when {
            net > 0 -> "You're owed ${money(net, currency, locale)}"
            net < 0 -> "You owe ${money(-net, currency, locale)}"
            else -> null
        }

    /** My position in every currency where it isn't 0, by currency code; [ALL_SETTLED] when none. */
    public fun summary(
        ledger: BalanceLedger,
        names: BalanceNames,
        locale: Locale = Locale.getDefault(),
    ): List<String> {
        val lines =
            ledger
                .position(names.myKey)
                .entries
                .sortedWith(compareBy(PartyKey.ORDER) { it.key })
                .mapNotNull { position(it.value, it.key, locale) }
        return lines.ifEmpty { listOf(ALL_SETTLED) }
    }

    public const val ALL_SETTLED: String = "You're all settled up"

    /**
     * The converted total of my position: "In total you're owed ≈ £x" / "In total you owe ≈ £x" / "In total you're even".
     * Null unless I'm owed or owe in at least two currencies and every one of them converts to [home].
     */
    public fun total(
        ledger: BalanceLedger,
        names: BalanceNames,
        home: String,
        table: FxTable?,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val mine = ledger.position(names.myKey)
        if (mine.size < 2 || table == null) return null
        val converted = FxMath.total(mine, home, table)
        if (converted.missing.isNotEmpty()) return null
        val total = converted.total ?: return null
        return when {
            total > 0 -> "In total you're owed ≈ ${money(total, home, locale)}"
            total < 0 -> "In total you owe ≈ ${money(-total, home, locale)}"
            else -> "In total you're even"
        }
    }

    // Settle Up rows (§9.3 item 2)

    /** "You owe Sam £23.40" / "Sam owes you £23.40" / "Sam owes Alex £23.40". */
    public fun row(
        row: BalanceRow,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): String {
        val amount = money(row.amount, row.currency, locale)
        if (names.isMe(row.from)) return "You owe ${names.name(row.to, ledger)} $amount"
        if (names.isMe(row.to)) return "${names.name(row.from, ledger)} owes you $amount"
        return "${names.name(row.from, ledger)} owes ${names.name(row.to, ledger)} $amount"
    }

    /** "≈ £8.36": an amount converted to the home currency. */
    public fun converted(
        minor: Long,
        home: String,
        locale: Locale = Locale.getDefault(),
    ): String = "≈ ${money(minor, home, locale)}"

    /** "about £8.36": the converted amount as TalkBack reads it (never "≈"). */
    public fun convertedSpoken(
        minor: Long,
        home: String,
        locale: Locale = Locale.getDefault(),
    ): String = "about ${money(minor, home, locale)}"

    public const val LEFT_THE_LIST: String = "Left the list"
    public const val EVERYONE_SETTLED: String = "Everyone's settled up."

    /** The row's accessibility label (§9.9): its text, then ", about £8.36" and ", Left the list" when they apply. */
    public fun rowLabel(
        row: BalanceRow,
        names: BalanceNames,
        ledger: BalanceLedger,
        convertedMinor: Long?,
        home: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        var label = this.row(row, names, ledger, locale)
        if (convertedMinor != null) label += ", " + convertedSpoken(convertedMinor, home, locale)
        if (names.hasLeft(row.from) || names.hasLeft(row.to)) label += ", $LEFT_THE_LIST"
        return label
    }

    /** "balances-transfer-Sam-You-GBP" ([prefix] "balances-transfer" or "balances-settle"): names as displayed. */
    public fun identifier(
        prefix: String,
        row: BalanceRow,
        names: BalanceNames,
        ledger: BalanceLedger,
    ): String = "$prefix-${names.name(row.from, ledger)}-${names.name(row.to, ledger)}-${row.currency}"

    /**
     * "£23.40 sent, waiting for Sam to confirm": my payment that its recipient hasn't confirmed. Null for someone else's
     * (their wording comes with the design's strings).
     */
    public fun pending(
        payment: PendingPayment,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (!names.isMe(payment.from)) return null
        return "${money(payment.amount, payment.currency, locale)} sent, waiting for ${names.name(payment.to, ledger)} to confirm"
    }

    // Former members (§9.3 item 3)

    /**
     * "Former members owe you £7.00" / "You owe former members £7.00" / "Former members owe Sam £7.00" / "Sam owes former
     * members £7.00"; [amount] as in [BalanceLedger.former] (positive: they owe the party).
     */
    public fun former(
        key: String,
        amount: Long,
        currency: String,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): String {
        val text = money(if (amount == Long.MIN_VALUE) Long.MAX_VALUE else Math.abs(amount), currency, locale)
        if (names.isMe(key)) return if (amount > 0) "Former members owe you $text" else "You owe former members $text"
        val name = names.name(key, ledger)
        return if (amount > 0) "Former members owe $name $text" else "$name owes former members $text"
    }

    public const val FORMER_FOOTER: String = "Their accounts were deleted, so this can't be settled in ClearList."

    // Notes (§9.3 item 4)

    /** "£5.00 still unclaimed isn't counted." */
    public fun unclaimed(
        minor: Long,
        currency: String,
        locale: Locale = Locale.getDefault(),
    ): String = "${money(minor, currency, locale)} still unclaimed isn't counted."

    /** The notes, unclaimed per currency (by code) then the bills without a payer. */
    public fun notes(
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): List<String> =
        ledger.unclaimed.entries
            .sortedWith(compareBy(PartyKey.ORDER) { it.key })
            .map { unclaimed(it.value, it.key, locale) } + listOfNotNull(noPayer(ledger.noPayer))

    /** "One bill has no payer, so it isn't counted." / "3 bills have no payer, so they aren't counted." */
    public fun noPayer(count: Int): String? {
        if (count <= 0) return null
        return if (count == 1) "One bill has no payer, so it isn't counted." else "$count bills have no payer, so they aren't counted."
    }

    // Payments (§9.3 item 5)

    /** "You paid Sam £23.40" / "Sam paid you £23.40" / "Sam paid Alex £23.40". */
    public fun payment(
        settlement: BillSettlementSnapshot,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): String {
        val from = PartyKey.of(settlement.from)
        val to = PartyKey.of(settlement.to)
        val amount = money(settlement.amountMinor, settlement.currency, locale)
        if (names.isMe(from)) return "You paid ${names.name(to, ledger)} $amount"
        if (names.isMe(to)) return "${names.name(from, ledger)} paid you $amount"
        return "${names.name(from, ledger)} paid ${names.name(to, ledger)} $amount"
    }

    /** "Settled together as £27.99" for a converted group's row; null otherwise. */
    public fun settledTogether(
        settlement: BillSettlementSnapshot,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val minor = settlement.paidMinor ?: return null
        val currency = settlement.paidCurrency ?: return null
        return "Settled together as ${money(minor, currency, locale)}"
    }

    // Footer (§9.3 item 6)

    public const val COMPLIANCE: String = "Calculated from the receipts; check before paying."

    /**
     * The footer's caution (iOS `BalanceText.complianceText(sources:)`, UtilitiesBalanceText.swift:190-193): quick expenses and
     * recurring bills have no receipt, so when they are all there is, it says "bills".
     */
    public fun complianceText(sources: List<BillSource>): String {
        val receiptless = sources.isNotEmpty() && sources.all { it == BillSource.EXPENSE || it == BillSource.RECURRING }
        return if (receiptless) "Calculated from the bills; check before paying." else COMPLIANCE
    }

    /** "Rates from the European Central Bank, 12 Nov 2026". */
    public fun rates(
        table: FxTable,
        locale: Locale = Locale.getDefault(),
    ): String = "Rates from the European Central Bank, ${BillDates.text(table.date, locale) ?: table.date}"

    /** "No exchange rate for AED, KWD." (null for none). */
    public fun noRate(codes: List<String>): String? =
        if (codes.isEmpty()) null else "No exchange rate for ${codes.sortedWith(PartyKey.ORDER).joinToString(", ")}."

    // Settle Up sheet (§9.4)

    /** The sheet's header: "You owe Sam" / "Sam owes you" / "Sam owes Alex". */
    public fun settleTitle(
        from: String,
        to: String,
        names: BalanceNames,
        ledger: BalanceLedger,
    ): String {
        if (names.isMe(from)) return "You owe ${names.name(to, ledger)}"
        if (names.isMe(to)) return "${names.name(from, ledger)} owes you"
        return "${names.name(from, ledger)} owes ${names.name(to, ledger)}"
    }

    /** "Enter an amount up to £23.40." */
    public fun amountLimit(
        minor: Long,
        currency: String,
        locale: Locale = Locale.getDefault(),
    ): String = "Enter an amount up to ${money(minor, currency, locale)}."

    /** "Settle Everything in GBP". */
    public fun convertToggle(home: String): String = "Settle Everything in $home"

    /** One currency's part of a converted plan: "€10.00 ≈ £8.36"; an opposite-direction part with a minus sign. */
    public fun part(
        plan: ConvertedPlan,
        currency: String,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val own = plan.amounts[currency] ?: return null
        val home = plan.parts[currency] ?: return null
        // Signed from the payer's side, so the parts read as what the payer pays.
        val (ownSigned, homeSigned) = if (plan.payer == plan.me) own to home else -own to -home
        return "${signed(ownSigned, currency, locale)} ≈ ${signed(homeSigned, plan.paidCurrency, locale)}"
    }

    /** "Total £27.99". */
    public fun planTotal(
        plan: ConvertedPlan,
        locale: Locale = Locale.getDefault(),
    ): String = "Total ${money(plan.paid, plan.paidCurrency, locale)}"

    /**
     * The Settle Everything switch's state description (§9.9; iOS `convertValue`): its state, then the total ("On, Total £27.99").
     * A state description replaces TalkBack's own On/Off, so the state is said first (the M8 milestone review).
     */
    public fun convertValue(
        plan: ConvertedPlan,
        isOn: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String = "${if (isOn) "On" else "Off"}, ${planTotal(plan, locale)}"

    private fun signed(
        minor: Long,
        currency: String,
        locale: Locale,
    ): String = if (minor < 0) "−" + money(-minor, currency, locale) else money(minor, currency, locale)
}
