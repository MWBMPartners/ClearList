package com.mwbm.clearlist.feature.bills

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillRowContext
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.featureslogic.HadNoneCaption
import com.mwbm.clearlist.core.featureslogic.NoneState
import com.mwbm.clearlist.core.featureslogic.splitRestFacts
import java.util.Locale
import java.util.UUID

/**
 * The sentences the bill screens show: line titles, who has what, totals, who owes whom, the bills list's position and the
 * shared summary (iOS `BillText`'s sentence helpers, UtilitiesBillText.swift:104-190), worded by strings.xml. The rules
 * behind them ([BillNames], [BillRowContext], [BillMath]) are pure and in `:core:features-logic`.
 */
public class BillSentences(
    private val res: Resources,
    public val locale: Locale = Locale.getDefault(),
) {
    /** "You", "Former member", "Guest" and "Member" (for [BillNames]). */
    public val words: BillWords =
        BillWords(
            res.getString(R.string.bill_you),
            res.getString(R.string.bill_former_member),
            res.getString(R.string.bill_guest),
            res.getString(R.string.bill_member),
        )

    public fun money(
        minor: Long,
        currency: String,
    ): String = MinorUnits.text(minor, currency, locale)

    /** "3 × Peroni · £5.50", "3 × Peroni" (no unit price) or "Peroni" (one). */
    public fun lineTitle(
        line: BillSnapshot.Line,
        currency: String,
    ): String {
        if (line.quantity <= 1) return line.name
        val unit = line.displayUnitPriceMinor
        return if (unit != null) {
            res.getString(R.string.bill_line_title, line.quantity.toInt(), line.name, money(unit, currency))
        } else {
            res.getString(R.string.bill_line_title_no_price, line.quantity.toInt(), line.name)
        }
    }

    /** "½ unclaimed". */
    public fun unclaimed(parts: Long): String = res.getString(R.string.bill_line_unclaimed, BillText.units(parts, locale))

    /** TalkBack's state for a line: "You have 1 of 3, 2 unclaimed" (iOS `lineValue`, :331-345). */
    public fun lineValue(
        context: BillRowContext,
        line: BillSnapshot.Line,
        participant: UUID?,
    ): String {
        val parts = participant?.let { context.parts(it, line.id) } ?: 0L
        val who = participant?.let { id -> context.people.firstOrNull { it.id == id } }
        val quantity = line.quantity.toInt()
        var value =
            if (participant != null && context.isMarked(participant, line.id)) {
                // A person who had none of the line (M9.10; iOS :390-393): "You didn't have any", "Sam didn't have any".
                if (who != null &&
                    !who.isMe
                ) {
                    res.getString(R.string.bill_line_none_theirs, who.name)
                } else {
                    res.getString(R.string.bill_line_none_mine)
                }
            } else if (who != null && !who.isMe) {
                res.getString(R.string.bill_line_theirs, who.name, BillText.units(parts, locale), quantity)
            } else {
                res.getString(R.string.bill_line_mine, BillText.units(parts, locale), quantity)
            }
        val rest = context.unclaimedParts(line.id)
        if (rest > 0) value += res.getString(R.string.bill_line_value_unclaimed, BillText.units(rest, locale))
        return value
    }

    /** The row's caption under the claimers: "Didn't have any: You, Jo", or the warning "Nobody had this" (iOS `hadNoneCaption`, :360-366). */
    public fun hadNoneCaption(caption: HadNoneCaption): String =
        if (caption.nobodyHadThis) {
            res.getString(R.string.bill_nobody_had_this)
        } else {
            res.getString(R.string.bill_had_none_caption, caption.names.joinToString(", "))
        }

    /** The menu entry and TalkBack action: "I Didn't Have Any", "Sam Didn't Have Any" (a manager marking a guest) or "Undo Didn't Have Any". */
    public fun noneLabel(state: NoneState): String =
        when {
            state.isOn -> res.getString(R.string.bill_none_undo)
            state.name == null -> res.getString(R.string.bill_none_mine)
            else -> res.getString(R.string.bill_none_theirs, state.name)
        }

    /** Split the Rest's alert: what is shared, whether people who had none are left out, and what stays unclaimed (iOS `splitRestMessage`, :421-439). */
    public fun splitRestMessage(
        bill: BillSnapshot,
        result: BillMath.Result?,
    ): String {
        val facts = BillText.splitRestFacts(bill, result)
        val amount = money(facts.shared, bill.currency)
        val message = if (facts.leavesOut) R.string.bill_split_rest_message_leaving_out else R.string.bill_split_rest_message
        val stays =
            facts.stillUnclaimed.takeIf { it > 0 }?.let {
                " " +
                    res.getString(R.string.bill_split_rest_stays, money(it, bill.currency))
            }
        return res.getString(message, amount) + stays.orEmpty()
    }

    /** "£84.00 of £118.00 claimed". */
    public fun progress(
        result: BillMath.Result,
        currency: String,
    ): String = res.getString(R.string.bill_progress, money(result.claimed, currency), money(result.total, currency))

    public fun cashStep(currency: String): Long = BillMath.cashStep(currency, MinorUnits.exponent(currency))

    /** "Put in £24.50" when the cash-friendly amount differs from [amount]. */
    public fun cashLine(
        amount: Long,
        currency: String,
    ): String? = BillMath.cashSuggestion(amount, cashStep(currency))?.let { res.getString(R.string.bill_put_in, money(it, currency)) }

    /** "Your total £31.20" / "Sam's total £31.20". */
    public fun totalTitle(
        amount: Long,
        currency: String,
        name: String?,
    ): String =
        if (name == null) {
            res.getString(R.string.bill_your_total, money(amount, currency))
        } else {
            res.getString(R.string.bill_their_total, name, money(amount, currency))
        }

    /** What someone owes the payer, or what the payer is owed, in `one_paid`; null otherwise or when nothing is owed (iOS `oweLine`, :146-163). */
    public fun oweLine(
        bill: BillSnapshot,
        result: BillMath.Result,
        person: UUID,
        names: BillNames,
    ): String? {
        val payer = bill.payer
        val share = result.shares[person]
        if (bill.mode != BillMode.ONE_PAID || payer == null || share == null) return null
        val currency = bill.currency
        if (payer.id == person) {
            val others = result.owedTo(payer.id)
            if (others <= 0) return null
            // "you" only when the payer is the device's user; a manager looking at Sam's card reads it about Sam.
            return if (names.isMe(payer)) {
                res.getString(R.string.bill_owed_to_you, money(others, currency))
            } else {
                res.getString(R.string.bill_others_owe, names.name(payer), money(others, currency))
            }
        }
        if (share.total <= 0) return null
        val amount = money(share.total, currency)
        val who = bill.participant(person)
        if (who != null && names.isMe(who)) return res.getString(R.string.bill_you_owe, names.name(payer), amount)
        return res.getString(R.string.bill_owes, names.name(person, bill), names.name(payer), amount)
    }

    /** The bills list's second line, after the date and total: where the device's user stands (iOS `position`, :165-178). */
    public fun position(
        bill: BillSnapshot,
        result: BillMath.Result?,
        me: UUID?,
        names: BillNames,
    ): String? {
        result ?: return null
        val currency = bill.currency
        val payer = bill.payer
        val share = me?.let { result.shares[it] }
        if (bill.mode == BillMode.ONE_PAID && payer != null && me != null && share != null) {
            if (payer.id != me &&
                share.total > 0
            ) {
                return res.getString(R.string.bills_row_owe, names.name(payer), money(share.total, currency))
            }
            if (payer.id == me) {
                val owed = result.owedTo(me)
                if (owed > 0) return res.getString(R.string.bills_row_owed, money(owed, currency))
            }
        }
        if (result.unclaimed.total > 0) return res.getString(R.string.bill_line_unclaimed, money(result.unclaimed.total, currency))
        return res.getString(R.string.bills_row_even)
    }

    /** "7 Nov 2026" for a stored day. */
    public fun dateText(stored: String?): String? = BillDates.text(stored, locale)

    /** The text "Share as Text" sends (iOS `summary`, :189-211). */
    public fun summary(
        bill: BillSnapshot,
        result: BillMath.Result,
        names: BillNames,
    ): String {
        val currency = bill.currency
        var head = bill.merchant ?: res.getString(R.string.bill_untitled)
        dateText(bill.billDate)?.let { head += " · $it" }
        var total = res.getString(R.string.bill_summary_total, money(result.total, currency))
        val payer = bill.payer
        if (bill.mode == BillMode.ONE_PAID && payer != null) {
            total = res.getString(R.string.bill_summary_total_paid_by, money(result.total, currency), names.name(payer))
        }
        val rows = mutableListOf<String>()
        for (person in BillSnapshot.sortedParticipants(bill.participants)) {
            val amount = result.shares[person.id]?.total ?: 0L
            var row = "${names.name(person)} ${money(amount, currency)}"
            if (bill.mode == BillMode.PAY_AT_TABLE) {
                BillMath.cashSuggestion(amount, cashStep(currency))?.let {
                    row +=
                        " " + res.getString(R.string.bill_summary_put_in, money(it, currency))
                }
            }
            rows += row
        }
        if (result.unclaimed.total != 0L) rows += res.getString(R.string.bill_summary_unclaimed, money(result.unclaimed.total, currency))
        val lines = mutableListOf(head, total, "", rows.joinToString("\n"))
        billComplianceRes(bill.source)?.let { lines += listOf("", res.getString(it)) }
        return lines.joinToString("\n")
    }
}

/** The sentences for the current configuration's locale. */
@Composable
public fun rememberBillSentences(): BillSentences {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) { BillSentences(context.resources, configuration.locales[0] ?: Locale.getDefault()) }
}

/** [BillNames] for a screen's members and signed-in user, worded by [sentences]. */
public fun BillSentences.names(
    members: Map<String, String>,
    myUserId: String?,
): BillNames = BillNames(members, myUserId, words)

/**
 * The caution under a bill, by where its lines came from (iOS `BillText.compliance(for:)`, UtilitiesBillText.swift:216-224);
 * null for a quick expense or a recurring bill, which have no receipt and no lines to check.
 */
@StringRes
internal fun billComplianceRes(source: BillSource): Int? =
    when (source) {
        BillSource.SCAN -> R.string.bill_compliance
        BillSource.MANUAL -> R.string.bill_compliance_manual
        BillSource.EXPENSE, BillSource.RECURRING -> null
    }
