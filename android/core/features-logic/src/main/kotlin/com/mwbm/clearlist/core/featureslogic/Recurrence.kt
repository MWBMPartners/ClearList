package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import java.math.BigInteger
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

// Quick expenses and recurring shared bills (holiday plan M8, docs/plans/designs/M8-balances.md §2.7, §2.8, §6, §7): shares
// as parts of one unit, the dates a template's bills fall on, and the value types. A port of iOS's UtilitiesRecurrence.swift.

// Shares as parts (§2.7)

/** iOS `QuickSplit` (UtilitiesRecurrence.swift:14-32). */
public object QuickSplit {
    /**
     * One unit ([BillMath.PARTS_PER_UNIT] = 720,720) shared by [weights] with the largest-remainder method, the leftover
     * parts one each to the largest remainders, ties to the lower position. The parts add up to exactly one unit, so nothing
     * is left unclaimed. Weights of 0 or less take no part; with none above 0, every part is 0. Equal shares are weights of
     * 1. BigInteger where iOS uses Int128.
     */
    public fun parts(weights: List<Long>): List<Long> {
        val unit = BigInteger.valueOf(BillMath.PARTS_PER_UNIT)
        val counted = weights.map { BigInteger.valueOf(maxOf(0L, it)) }
        val whole = counted.fold(BigInteger.ZERO, BigInteger::add)
        if (whole.signum() <= 0) return weights.map { 0L }
        val parts = counted.map { it * unit / whole }.toMutableList()
        val remainders = counted.map { it * unit % whole }
        val leftover = (unit - parts.fold(BigInteger.ZERO, BigInteger::add)).toInt()
        val order =
            counted.indices
                .filter { counted[it].signum() > 0 }
                .sortedWith(compareByDescending<Int> { remainders[it] }.thenBy { it })
        for (index in order.take(leftover)) parts[index] += BigInteger.ONE
        // Each part is at most one unit. (`longValueExact` is API 31 on Android.)
        return parts.map { it.toLong() }
    }
}

// Recurrence dates (§2.8)

/** iOS `RecurrenceDates` (UtilitiesRecurrence.swift:36-90). */
public object RecurrenceDates {
    /** `RecurringInterval`'s raw values (`core/model` Trips.kt); no case is ever added. */
    public val REPEATS_VALUES: List<String> = listOf("weekly", "biweekly", "monthly")

    /**
     * The [index]-th date of a template ("yyyy-MM-dd"): weekly + 7·index days, biweekly + 14·index, monthly + index months,
     * always counted from the anchor and clamped to the month's last day (31 Jan, 28 Feb, 31 Mar), as Postgres
     * `anchor + make_interval(months => index)` and Swift's Gregorian calendar do (`LocalDate.plusMonths`). Null for a date
     * that isn't real, an unknown [repeats] or a negative index.
     */
    public fun date(
        anchor: String,
        repeats: String,
        index: Int,
    ): String? {
        if (index < 0) return null
        val start = BillDates.date(anchor) ?: return null
        val next =
            try {
                when (repeats) {
                    "weekly" -> start.plusDays(7L * index)
                    "biweekly" -> start.plusDays(14L * index)
                    "monthly" -> start.plusMonths(index.toLong())
                    else -> return null
                }
            } catch (_: DateTimeException) {
                return null
            }
        return if (next.year <= 9999) string(next) else null
    }

    /** Whether a bill dated [nextDue] is due on the device's own calendar date [today]: today ≥ nextDue. */
    public fun isDue(
        nextDue: String,
        today: String,
    ): Boolean {
        if (BillDates.date(nextDue) == null || BillDates.date(today) == null) return false
        return today >= nextDue
    }

    /**
     * The device's own calendar date in [zone], "yyyy-MM-dd": the Gregorian (ISO) date, whatever calendar the device shows
     * (iOS reads `Calendar.current`'s components, which a Buddhist or Japanese calendar would number differently).
     */
    public fun today(
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = string(now.atZone(zone).toLocalDate())

    /** "%04d-%02d-%02d" in ASCII digits, whatever the locale. */
    internal fun string(date: LocalDate): String =
        date.year.toString().padStart(4, '0') + "-" + date.monthValue.toString().padStart(2, '0') + "-" +
            date.dayOfMonth.toString().padStart(2, '0')
}

// Quick expense (§6)

/**
 * "I paid £40 for the taxi, split between Sam, Alex and me": a bill with one line, split equally or by shares, created
 * closed (iOS `QuickExpense`, UtilitiesRecurrence.swift:94-156).
 */
public data class QuickExpense(
    val name: String,
    val amountMinor: Long,
    val currency: String,
    /** The day, "yyyy-MM-dd". */
    val date: String,
    val payer: BillPerson?,
    /** The split, in order. */
    val people: List<BillPerson>,
    /** One weight per person (1–99), or null to split equally. */
    val weights: List<Long>?,
    /** The one line's id, so the same expense always makes the same draft. */
    val lineId: UUID = UUID.randomUUID(),
    /**
     * The id a new expense is saved under: the bill Add Expense previewed its pennies with (§9.5), so the stores give its places
     * the ids the preview used ([ExpenseForm.placeId]) and a tied penny lands where it showed (iOS `billID`).
     */
    val billId: UUID? = null,
) {
    /** What stops it being saved, in [validate]'s order. */
    public enum class Problem {
        /** The name is empty once bounded (1–200). */
        NAME,

        /** The amount isn't 1…1,000,000,000. */
        AMOUNT,

        /** Nobody is in the split. */
        PEOPLE,

        /** Nobody paid. */
        PAYER,

        /** A share isn't 1–99, or there isn't one per person. */
        SHARES,
    }

    /** Each person's parts of the line, in [people]'s order ([QuickSplit.parts]). */
    public fun parts(): List<Long> = QuickSplit.parts(weights ?: people.map { 1L })

    /**
     * The bill as a bounded draft: source `expense`, the name as its merchant and its one line (quantity 1, total = the
     * amount), no extras.
     */
    public fun draft(): BillDraft =
        BillDraft(
            currency = currency,
            source = BillSource.EXPENSE,
            merchant = name,
            billDate = date,
            lines = listOf(BillDraft.Line(id = lineId, name = name, quantity = 1, unitPriceMinor = null, totalMinor = amountMinor)),
        ).bounded()

    /** What stops it being saved, in the order of the [Problem] cases. */
    public fun validate(): List<Problem> {
        val problems = mutableListOf<Problem>()
        if (ServerBounds.billText(name, ServerBounds.BILL_MERCHANT_LENGTH) == null) problems += Problem.NAME
        if (amountMinor !in 1..BillMath.MAX_MINOR) problems += Problem.AMOUNT
        if (people.isEmpty()) problems += Problem.PEOPLE
        if (payer == null) problems += Problem.PAYER
        if (weights != null && (weights.size != people.size || weights.any { it !in 1..MAX_SHARES })) problems += Problem.SHARES
        return problems
    }

    public companion object {
        /** The editor's share steps (`ServerBounds.expenseMaxShares`). */
        public const val MAX_SHARES: Long = ServerBounds.EXPENSE_MAX_SHARES
    }
}

// Recurring templates (§7)

/** A `bill_recurrences` row as the device holds it (iOS `RecurrenceSnapshot`, UtilitiesRecurrence.swift:160-202). */
public data class RecurrenceSnapshot(
    val id: UUID,
    val listId: UUID,
    val createdBy: String?,
    val name: String,
    val currency: String,
    val amountMinor: Long,
    /** `RecurringInterval`'s raw value: weekly, biweekly or monthly. */
    val repeats: String,
    /** The first bill's date, "yyyy-MM-dd". */
    val anchorDate: String,
    val payer: Payer?,
    val shares: List<Share>,
    val paused: Boolean = false,
    /** Server-owned: how many bills it has made, and the next one's date. */
    val nextIndex: Int = 0,
    val nextDue: String,
    val lastBillId: UUID? = null,
    val updatedAt: Instant? = null,
) {
    public data class Share(
        /** A member's lowercase user id, or null for a guest. */
        val userId: String?,
        /** A guest's name, or null for a member. */
        val name: String?,
        /** 1–1000 (the editor offers 1–99). */
        val weight: Long,
        /** [QuickSplit.parts] of the weights; the shares' parts add up to 720,720. */
        val parts: Long,
    )

    public sealed interface Payer {
        public data class Member(
            val userId: String,
        ) : Payer

        public data class Guest(
            val name: String,
        ) : Payer
    }

    /** The [index]-th bill's date. */
    public fun date(index: Int): String? = RecurrenceDates.date(anchorDate, repeats, index)

    /** Whether its next bill is due on the device's date [today] (never while paused). */
    public fun isDue(today: String): Boolean = !paused && RecurrenceDates.isDue(nextDue, today)
}

/**
 * A recurring template as the editor makes it (§9.7): what `SharedBills.createRecurrence` and `updateRecurrence` send. People
 * are members or guests; "You" is the device's member (iOS `RecurrenceDraft`, UtilitiesRecurrence.swift:135-234).
 */
public data class RecurrenceDraft(
    val name: String,
    val amountMinor: Long,
    val currency: String,
    /** `RecurringInterval`'s raw value. */
    val repeats: String,
    /** The first bill's date, "yyyy-MM-dd". */
    val anchorDate: String,
    val payer: BillPerson?,
    /** Who shares it, in order. */
    val people: List<BillPerson>,
    /** One weight per person (1-1000; the editor offers 1-99), or null to share equally. */
    val weights: List<Long>? = null,
    val paused: Boolean = false,
) {
    public enum class Problem {
        /** The name is empty once bounded (1-200). */
        NAME,

        /** The amount isn't 1...1,000,000,000, or the currency isn't a code. */
        AMOUNT,

        /** Not weekly, every 2 weeks or monthly. */
        REPEATS,

        /** The first bill isn't a real date from 62 days ago to 366 days ahead ("Choose a first date within a year"). */
        DATE,

        /** Nobody shares it, or more than 50 people would be on its bills. */
        PEOPLE,

        /** Nobody pays it (allowed only while paused). */
        PAYER,

        /** A weight isn't 1-1000, or there isn't one per person. */
        SHARES,
    }

    /** Each person's parts of one unit, in [people]'s order ([QuickSplit.parts]). */
    public fun parts(): List<Long> = QuickSplit.parts(weights ?: people.map { 1L })

    /** Whether saving this over [template] keeps its schedule (the same `repeats` and first date): an edit in place. */
    public fun keepsScheduleOf(template: RecurrenceSnapshot?): Boolean =
        template != null && template.repeats == repeats && template.anchorDate == anchorDate

    /**
     * What stops it being saved on the device's date [today] ("yyyy-MM-dd"), in the order of the [Problem] cases. Editing
     * [template] without changing its schedule keeps its first date, however long ago: the server checks the first date's window
     * only when a template is made or its date moves (`bill_recurrences_guard`), so a rent that started months ago can still have
     * its amount, people or pause changed (iOS `validate(today:editing:)`, UtilitiesRecurrence.swift, T8 review finding 1).
     */
    public fun validate(
        today: String,
        editing: RecurrenceSnapshot? = null,
    ): List<Problem> {
        val problems = mutableListOf<Problem>()
        if (ServerBounds.billText(name, ServerBounds.BILL_MERCHANT_LENGTH) == null) problems += Problem.NAME
        if (amountMinor !in 1..BillMath.MAX_MINOR || BillDraft.validCurrency(currency) != currency) problems += Problem.AMOUNT
        if (repeats !in RecurrenceDates.REPEATS_VALUES) problems += Problem.REPEATS
        val earliest = shift(today, EARLIEST_DAYS)
        val latest = shift(today, LATEST_DAYS)
        val outsideWindow = earliest?.let { anchorDate < it } != false || latest?.let { anchorDate > it } != false
        if (BillDraft.validDate(anchorDate) == null || (outsideWindow && !keepsScheduleOf(editing))) {
            problems += Problem.DATE
        }
        val outside = payer?.let { it !in people } ?: false
        if (people.isEmpty() || people.size + (if (outside) 1 else 0) > ServerBounds.BILL_MAX_PEOPLE) problems += Problem.PEOPLE
        if (payer == null && !paused) problems += Problem.PAYER
        if (weights != null && (weights.size != people.size || weights.any { it !in 1..ServerBounds.RECURRENCE_MAX_WEIGHT })) {
            problems += Problem.SHARES
        }
        return problems
    }

    public companion object {
        /** The first bill's earliest and latest day, from the device's date (the server allows -62...+366 in UTC). */
        public const val EARLIEST_DAYS: Int = -62
        public const val LATEST_DAYS: Int = 366

        /** The template as the editor opens it (members by id, guests by name; iOS `init(_ template:)`). */
        public fun of(template: RecurrenceSnapshot): RecurrenceDraft =
            RecurrenceDraft(
                name = template.name,
                amountMinor = template.amountMinor,
                currency = template.currency,
                repeats = template.repeats,
                anchorDate = template.anchorDate,
                payer =
                    template.payer?.let { payer ->
                        when (payer) {
                            is RecurrenceSnapshot.Payer.Member -> BillPerson.Member(payer.userId)
                            is RecurrenceSnapshot.Payer.Guest -> BillPerson.Guest(payer.name)
                        }
                    },
                people =
                    template.shares.map { share ->
                        share.userId?.let { BillPerson.Member(it) }
                            ?: BillPerson.Guest(share.name.orEmpty())
                    },
                weights = template.shares.map { it.weight },
                paused = template.paused,
            )

        /** [day] moved by [days] ("yyyy-MM-dd", UTC days); null when it isn't a real day. */
        private fun shift(
            day: String,
            days: Int,
        ): String? {
            if (BillDraft.validDate(day) == null) return null
            val moved = BillDates.date(day)?.plusDays(days.toLong()) ?: return null
            return RecurrenceDates.string(moved)
        }
    }
}
