package com.mwbm.clearlist.core.featureslogic

import java.lang.Long.compareUnsigned
import java.security.MessageDigest
import java.util.UUID

/**
 * The split of one bill (holiday plan M7, docs/plans/designs/M7-bills.md §2): who owes what, in integer minor units, from
 * the lines, the claims on them and the extras. A port of iOS `BillMath` (UtilitiesBillMath.swift:67-556), the same
 * function on every tier, so a shared bill adds up to the same pennies on every phone. The shared vectors are iOS's
 * ClearlistTests/BillVectors.json ([BillMathTest]).
 *
 * Every amount is a [Long] number of minor units (pence, cents, yen) in the bill's one currency, never a Double.
 * Products are [Math.multiplyExact], so a broken bound throws, as Swift's arithmetic traps, instead of wrapping.
 */
public object BillMath {
    /**
     * One unit of a line, in parts: `BillMath.partsPerUnit = 720_720 = lcm(1…16)` (UtilitiesBillMath.swift:69-71). A unit
     * shared by any group of up to 16 people is exact, and the largest claim, 999 × 720,720, fits a Postgres `integer`.
     */
    public const val PARTS_PER_UNIT: Long = 720_720L

    /**
     * The largest amount, and the largest gross total, Σ lines + service + tip + tax (`ServerBounds.billMaxMinor`; M8 §2.9,
     * UtilitiesBillMath.swift:72-74).
     */
    public const val MAX_MINOR: Long = 1_000_000_000L

    /** The largest quantity on a line (`ServerBounds.billMaxQuantity`). */
    public const val MAX_QUANTITY: Long = 999L

    /** A line as the maths sees it: [totalMinor] is what's shared (UtilitiesBillMath.swift:78-84). */
    public data class Line(
        public val id: UUID,
        public val position: Int,
        public val quantity: Long,
        public val totalMinor: Long,
    )

    /** How much of one line one participant had, in parts (`quantity × PARTS_PER_UNIT` is all of it). */
    public data class Claim(
        public val lineId: UUID,
        public val participantId: UUID,
        public val parts: Long,
    )

    /** One person's place on one line: the key of a claim, and of an "I didn't have any" mark (M9.10; iOS `LinePerson`). */
    public data class LinePerson(
        public val lineId: UUID,
        public val participantId: UUID,
    )

    /** Service, tip, tax added on top, or the discount (UtilitiesBillMath.swift:99-106). */
    public data class Extra(
        public val amountMinor: Long,
        public val split: BillSplit,
    ) {
        public companion object {
            /** Nothing added (or taken off). */
            public val ZERO: Extra = Extra(0, BillSplit.PRO_RATA)
        }
    }

    /** One bill's values: participants and lines that aren't deleted, in any order (UtilitiesBillMath.swift:108-145). */
    public data class Input(
        public val billId: UUID,
        public val participants: List<UUID>,
        public val lines: List<Line>,
        public val claims: List<Claim>,
        public val service: Extra = Extra.ZERO,
        public val tip: Extra = Extra.ZERO,
        public val tax: Extra = Extra.ZERO,
        public val discount: Extra = Extra.ZERO,
        /** The total printed on the receipt, for [Problem.TotalMismatch] only. */
        public val receiptTotalMinor: Long? = null,
        /**
         * "I didn't have any" marks (M9.10): Split the Rest Evenly leaves each marked person out of that line. Only marks
         * without a claim on the pair count ([countedHadNone]); they never move money.
         */
        public val hadNone: Set<LinePerson> = emptySet(),
    ) {
        /**
         * These claims written over the input's, as absolute parts per (line, participant); parts of 0 or less remove the
         * claim. Claim actions return such claims. A claim (parts > 0) also clears the pair's mark, as the server does;
         * removing a claim leaves a mark alone.
         */
        public fun applying(changes: List<Claim>): Input {
            val claims = this.claims.toMutableList()
            val marks = hadNone.toMutableSet()
            for (change in changes) {
                val index = claims.indexOfFirst { it.lineId == change.lineId && it.participantId == change.participantId }
                when {
                    index >= 0 && change.parts > 0 -> claims[index] = claims[index].copy(parts = change.parts)
                    index >= 0 -> claims.removeAt(index)
                    change.parts > 0 -> claims.add(change)
                }
                if (change.parts > 0) marks.remove(LinePerson(change.lineId, change.participantId))
            }
            return copy(claims = claims, hadNone = marks)
        }
    }

    /** What's wrong with an input, in the order [problems] reports them (UtilitiesBillMath.swift:147-161). */
    public sealed interface Problem {
        /**
         * An amount outside 0…[MAX_MINOR], a gross total (Σ lines + service + tip + tax) above [MAX_MINOR], or a quantity
         * outside 1…[MAX_QUANTITY]. [split] returns null; the editor won't save.
         */
        public data object TooLarge : Problem

        /** The line's claims add up to more than all of it (stale local state); the maths treats the line as unclaimed. */
        public data class Overclaimed(
            public val lineId: UUID,
        ) : Problem

        /** The discount is more than the lines; the maths uses the lines' sum. */
        public data object DiscountExceedsItems : Problem

        /** The receipt's printed total isn't the computed one (a warning only). */
        public data class TotalMismatch(
            public val printed: Long,
            public val computed: Long,
        ) : Problem

        /** Nobody is on the bill: everything stays unclaimed. */
        public data object NoParticipants : Problem
    }

    /** One bucket's amounts: a participant's, or the unclaimed bucket's (UtilitiesBillMath.swift:163-176). */
    public data class Share(
        public val items: Long = 0,
        public val service: Long = 0,
        public val tip: Long = 0,
        public val tax: Long = 0,
        /** Positive: what comes off. */
        public val discount: Long = 0,
        /** The bucket's amount of each line it was given more than 0 of. */
        public val lines: Map<UUID, Long> = emptyMap(),
    ) {
        /** items + service + tip + tax − discount. Negative only through an equal discount (a credit). */
        public val total: Long get() = items + service + tip + tax - discount
    }

    /** A bill's split; every participant's total plus the unclaimed total is exactly [total] (UtilitiesBillMath.swift:178-193). */
    public data class Result(
        public val shares: Map<UUID, Share>,
        public val unclaimed: Share,
        /** The bill total: Σ lines + service + tip + tax − min(discount, Σ lines). */
        public val total: Long,
    ) {
        public val claimed: Long get() = total - unclaimed.total

        /** The progress bar's fraction, claimed of total; 1 for a bill of 0. */
        public val claimedFraction: Double get() = if (total == 0L) 1.0 else claimed.toDouble() / total.toDouble()

        /** What everyone but [payer] owes them in `one_paid` (a negative share is the payer owing). */
        public fun owedTo(payer: UUID): Long = shares.entries.sumOf { (id, share) -> if (id == payer) 0L else share.total }
    }

    // Validation (§2.2)

    /** Every problem with [input], in the order of the [Problem] cases (UtilitiesBillMath.swift:198-212). */
    public fun problems(input: Input): List<Problem> {
        val found = mutableListOf<Problem>()
        val tooLarge = isTooLarge(input)
        if (tooLarge) found += Problem.TooLarge
        val claims = countedClaims(input)
        for (line in stepOrder(input.lines)) {
            if (hasValidQuantity(line) && claimedParts(claims[line.id]) > capacity(line)) found += Problem.Overclaimed(line.id)
        }
        if (input.discount.amountMinor > linesSum(input.lines)) found += Problem.DiscountExceedsItems
        val printed = input.receiptTotalMinor
        val computed = billTotal(input)
        if (!tooLarge && printed != null && computed != null && printed != computed) {
            found += Problem.TotalMismatch(printed, computed)
        }
        if (input.participants.isEmpty()) found += Problem.NoParticipants
        return found
    }

    /** Σ lines + service + tip + tax − min(discount, Σ lines), never below 0; null when too large. */
    public fun billTotal(input: Input): Long? {
        if (isTooLarge(input)) return null
        val items = linesSum(input.lines)
        return items + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor -
            minOf(input.discount.amountMinor, items)
    }

    private fun isTooLarge(input: Input): Boolean {
        val amounts =
            listOf(input.service, input.tip, input.tax, input.discount).map { it.amountMinor } + listOfNotNull(input.receiptTotalMinor)
        if (amounts.any { it !in 0..MAX_MINOR }) return true
        var sum = 0L
        for (line in input.lines) {
            if (line.totalMinor !in 0..MAX_MINOR || !hasValidQuantity(line)) return true
            sum += line.totalMinor
            if (sum > MAX_MINOR) return true
        }
        // The gross total (M8 §2.9, UtilitiesBillMath.swift:232-234): every share, and every one-bill debt, then fits a
        // settlement row. The discount doesn't count; each term is at most MAX_MINOR here, so the sum can't overflow.
        return sum + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor > MAX_MINOR
    }

    private fun hasValidQuantity(line: Line): Boolean = line.quantity in 1..MAX_QUANTITY

    /** q × [PARTS_PER_UNIT]; only for a quantity in 1…[MAX_QUANTITY]. */
    private fun capacity(line: Line): Long = Math.multiplyExact(line.quantity, PARTS_PER_UNIT)

    /** a + b, saturating instead of overflowing. */
    private fun saturatingAdd(
        a: Long,
        b: Long,
    ): Long {
        val sum = a + b
        val overflow = ((a xor sum) and (b xor sum)) < 0
        return if (!overflow) {
            sum
        } else if (b > 0) {
            Long.MAX_VALUE
        } else {
            Long.MIN_VALUE
        }
    }

    /** Σ of the lines' totals, saturating instead of overflowing on input that's too large anyway. */
    private fun linesSum(lines: List<Line>): Long = lines.fold(0L) { sum, line -> saturatingAdd(sum, line.totalMinor) }

    /** The sum of one line's counted claims, saturating above any capacity. */
    private fun claimedParts(claims: Map<UUID, Long>?): Long = claims.orEmpty().values.fold(0L, ::saturatingAdd)

    /**
     * The claims the maths counts, by line then participant: parts > 0, on a known line, by a known participant. A repeated
     * pair (which the stores never produce) counts once, with its largest parts, so the order of the claims never matters.
     */
    private fun countedClaims(input: Input): Map<UUID, Map<UUID, Long>> {
        val lineIds = input.lines.mapTo(HashSet()) { it.id }
        val people = input.participants.toHashSet()
        val counted = HashMap<UUID, HashMap<UUID, Long>>()
        for (claim in input.claims) {
            if (claim.parts <= 0 || claim.lineId !in lineIds || claim.participantId !in people) continue
            val line = counted.getOrPut(claim.lineId) { HashMap() }
            line[claim.participantId] = maxOf(line[claim.participantId] ?: 0L, claim.parts)
        }
        return counted
    }

    /**
     * The "I didn't have any" marks that count (M9.10), as line to people: on a known line, by a known participant who holds
     * no counted claim on it. A claim always wins, so a stale mark beside one is void (iOS `countedHadNone`).
     */
    public fun countedHadNone(input: Input): Map<UUID, Set<UUID>> {
        if (input.hadNone.isEmpty()) return emptyMap()
        val lineIds = input.lines.mapTo(HashSet()) { it.id }
        val people = input.participants.toHashSet()
        val claims = countedClaims(input)
        val counted = HashMap<UUID, MutableSet<UUID>>()
        for (mark in input.hadNone) {
            if (mark.lineId in lineIds && mark.participantId in people && claims[mark.lineId]?.get(mark.participantId) == null) {
                counted.getOrPut(mark.lineId) { HashSet() }.add(mark.participantId)
            }
        }
        return counted
    }

    /** Lines in step order: position, then the id's lowercase string (UtilitiesBillMath.swift:290-292). */
    public fun stepOrder(lines: List<Line>): List<Line> = lines.sortedWith(compareBy<Line> { it.position }.thenBy { it.id.toString() })

    // Ranks (§2.3, tie key 3)

    /**
     * The participant's rank on this bill: the first 8 bytes of SHA-256(UTF-8("<billId>:<participantId>")), both ids
     * lowercase ([UUID.toString]), as an unsigned big-endian integer: compare it with [java.lang.Long.compareUnsigned] and
     * print it with [java.lang.Long.toUnsignedString]. Lower ranks win ties; the bill id reshuffles them on every bill.
     * UtilitiesBillMath.swift:301-304.
     */
    public fun rank(
        billId: UUID,
        participantId: UUID,
    ): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest("$billId:$participantId".toByteArray(Charsets.UTF_8))
        var rank = 0L
        for (index in 0 until 8) rank = (rank shl 8) or (digest[index].toLong() and 0xFF)
        return rank
    }

    /** [participants] in rank order on this bill (rank, then the id string); UtilitiesBillMath.swift:307-310. */
    public fun rankOrder(
        participants: List<UUID>,
        billId: UUID,
    ): List<UUID> =
        participants
            .distinct()
            .map { it to rank(billId, it) }
            .sortedWith { first, second ->
                compareUnsigned(first.second, second.second).takeIf { it != 0 } ?: first.first.toString().compareTo(second.first.toString())
            }.map { it.first }

    // The split (§2.3, normative)

    private sealed interface Bucket {
        data class Person(
            val id: UUID,
        ) : Bucket

        data object Unclaimed : Bucket
    }

    private enum class StepKind {
        /** Lines, service, tip, tax: lower burden wins a tie, and a winner's burden goes up. */
        CHARGE,

        /** The discount: higher burden wins a tie, and a winner's burden goes down. */
        DISCOUNT,
    }

    /** The running state of one split: ranks and burdens (UtilitiesBillMath.swift:326-374). */
    private class Ledger(
        private val ranks: Map<UUID, Long>,
    ) {
        private val burden = HashMap<UUID, Long>()

        /**
         * Shares [amount] among buckets with weights by the largest-remainder method, the leftover going one each in tie
         * order, and updates the burdens. Weights of 0 take no part.
         */
        fun allocate(
            amount: Long,
            weights: List<Pair<Bucket, Long>>,
            kind: StepKind,
        ): Map<Bucket, Long> {
            val taking = weights.filter { it.second > 0 }
            if (amount <= 0 || taking.isEmpty()) return emptyMap()
            val whole = taking.fold(0L) { sum, weight -> Math.addExact(sum, weight.second) }
            val amounts = HashMap<Bucket, Long>()
            val remainders = HashMap<Bucket, Long>()
            var leftover = amount
            for ((bucket, weight) in taking) {
                // amount × weight ≤ 10⁹ × 999·720720 for lines and 10⁹ × 10⁹ for extras: below 2⁶³.
                val product = Math.multiplyExact(amount, weight)
                amounts[bucket] = product / whole
                remainders[bucket] = product % whole
                leftover -= product / whole
            }
            val order = taking.map { it.first }.sortedWith { first, second -> compare(first, second, remainders, kind) }
            for (bucket in order.take(leftover.toInt())) {
                amounts[bucket] = amounts.getValue(bucket) + 1
                if (bucket is Bucket.Person) burden[bucket.id] = (burden[bucket.id] ?: 0L) + if (kind == StepKind.CHARGE) 1 else -1
            }
            return amounts
        }

        /**
         * Tie order: larger remainder; then burden (lower on charges, higher on the discount); then lower rank, unsigned;
         * then the id string. The unclaimed bucket comes after every participant at the keys after the remainder.
         */
        private fun compare(
            first: Bucket,
            second: Bucket,
            remainders: Map<Bucket, Long>,
            kind: StepKind,
        ): Int {
            val byRemainder = (remainders[second] ?: 0L).compareTo(remainders[first] ?: 0L)
            if (byRemainder != 0) return byRemainder
            if (first !is Bucket.Person) return if (second is Bucket.Person) 1 else 0
            if (second !is Bucket.Person) return -1
            val (b1, b2) = (burden[first.id] ?: 0L) to (burden[second.id] ?: 0L)
            if (b1 != b2) return if (kind == StepKind.CHARGE) b1.compareTo(b2) else b2.compareTo(b1)
            val byRank = compareUnsigned(ranks[first.id] ?: 0L, ranks[second.id] ?: 0L)
            if (byRank != 0) return byRank
            return first.id.toString().compareTo(second.id.toString())
        }
    }

    /** A bucket's amounts while they're added up. */
    private class Tally {
        var items = 0L
        var service = 0L
        var tip = 0L
        var tax = 0L
        var discount = 0L
        val lines = LinkedHashMap<UUID, Long>()

        fun share(): Share = Share(items, service, tip, tax, discount, lines.toMap())
    }

    private enum class ExtraField { SERVICE, TIP, TAX }

    /**
     * The bill's split, or null when it's too large ([Problem.TooLarge]). Over-claimed lines count as unclaimed, and a
     * discount above the lines comes off as the lines' sum. UtilitiesBillMath.swift:378-429.
     */
    public fun split(input: Input): Result? {
        val total = billTotal(input) ?: return null
        val people = input.participants.distinct()
        val ledger = Ledger(people.associateWith { rank(input.billId, it) })
        val tallies = people.associateWith { Tally() }
        val unclaimed = Tally()

        fun tally(bucket: Bucket): Tally =
            when (bucket) {
                is Bucket.Person -> tallies.getValue(bucket.id)
                Bucket.Unclaimed -> unclaimed
            }

        // 1. Lines, in step order. An over-claimed line is all unclaimed.
        val claims = countedClaims(input)
        for (line in stepOrder(input.lines)) {
            val whole = capacity(line)
            val lineClaims = claims[line.id].orEmpty().takeIf { claimedParts(it) <= whole }.orEmpty()
            val weights: List<Pair<Bucket, Long>> =
                lineClaims.map { (person, parts) -> Bucket.Person(person) to parts } +
                    (Bucket.Unclaimed to whole - claimedParts(lineClaims))
            for ((bucket, amount) in ledger.allocate(line.totalMinor, weights, StepKind.CHARGE)) {
                if (amount <= 0) continue
                tally(bucket).items += amount
                tally(bucket).lines[line.id] = amount
            }
        }

        // 2. Service, tip, tax; 3. the discount, at most the lines' sum.
        val itemsSum = linesSum(input.lines)

        fun weights(split: BillSplit): List<Pair<Bucket, Long>> =
            when {
                split == BillSplit.PRO_RATA && itemsSum > 0 ->
                    tallies.map { (id, tally) -> Bucket.Person(id) to tally.items } + (Bucket.Unclaimed to unclaimed.items)
                people.isEmpty() -> listOf(Bucket.Unclaimed to 1L)
                else -> people.map { Bucket.Person(it) to 1L }
            }
        for ((extra, field) in listOf(input.service to ExtraField.SERVICE, input.tip to ExtraField.TIP, input.tax to ExtraField.TAX)) {
            if (extra.amountMinor <= 0) continue
            for ((bucket, amount) in ledger.allocate(extra.amountMinor, weights(extra.split), StepKind.CHARGE)) {
                when (field) {
                    ExtraField.SERVICE -> tally(bucket).service += amount
                    ExtraField.TIP -> tally(bucket).tip += amount
                    ExtraField.TAX -> tally(bucket).tax += amount
                }
            }
        }
        val discount = minOf(input.discount.amountMinor, itemsSum)
        if (discount > 0) {
            for ((bucket, amount) in ledger.allocate(discount, weights(input.discount.split), StepKind.DISCOUNT)) {
                tally(bucket).discount += amount
            }
        }
        return Result(tallies.mapValues { it.value.share() }, unclaimed.share(), total)
    }

    // Claim actions (§2.5): each returns new absolute parts

    /** The parts [participant] holds on the line (0 when none). */
    public fun parts(
        participant: UUID,
        lineId: UUID,
        input: Input,
    ): Long = countedClaims(input)[lineId]?.get(participant) ?: 0L

    /** available(t) = q × [PARTS_PER_UNIT] − the other participants' parts on the line, never below 0. */
    public fun available(
        participant: UUID,
        lineId: UUID,
        input: Input,
    ): Long {
        val line = input.lines.firstOrNull { it.id == lineId }?.takeIf(::hasValidQuantity) ?: return 0L
        val others = countedClaims(input)[lineId].orEmpty() - participant
        return maxOf(0L, capacity(line) - claimedParts(others))
    }

    /** A tap: up to the next whole unit while there's more available, else back to none (UtilitiesBillMath.swift:447-450). */
    public fun nextTapParts(
        current: Long,
        available: Long,
    ): Long = if (current < available) minOf((current / PARTS_PER_UNIT + 1) * PARTS_PER_UNIT, available) else 0L

    /** Claim All: everything the others haven't claimed. */
    public fun claimAllParts(available: Long): Long = maxOf(0L, available)

    /** Claim Part (½, ⅓, ¼ for [divisor] 2, 3, 4): one unit's share, at most what's available. */
    public fun claimPartParts(
        divisor: Long,
        available: Long,
    ): Long = minOf(PARTS_PER_UNIT / maxOf(1L, divisor), maxOf(0L, available))

    /** TalkBack's increment: up to the next whole unit, never cycling back. */
    public fun nextWholeUnitParts(
        current: Long,
        available: Long,
    ): Long = if (current < available) nextTapParts(current, available) else current

    /** TalkBack's decrement: down to the previous whole unit, or 0. */
    public fun previousWholeUnitParts(current: Long): Long = if (current <= 0) 0L else (current - 1) / PARTS_PER_UNIT * PARTS_PER_UNIT

    /**
     * Share Among (managers): what the people outside [group] haven't claimed, shared evenly by the group, the leftover
     * parts one each in rank order. Returns one claim per member of the group who's on the bill, in rank order, replacing
     * theirs; everyone else keeps theirs. UtilitiesBillMath.swift:473-484.
     */
    public fun shareAmong(
        group: List<UUID>,
        lineId: UUID,
        input: Input,
    ): List<Claim> {
        val line = input.lines.firstOrNull { it.id == lineId }?.takeIf(::hasValidQuantity) ?: return emptyList()
        val people = input.participants.toHashSet()
        val members = rankOrder(group.filter { it in people }, input.billId)
        if (members.isEmpty()) return emptyList()
        val outside = countedClaims(input)[lineId].orEmpty().filterKeys { it !in members }
        val pool = maxOf(0L, capacity(line) - claimedParts(outside))
        val count = members.size.toLong()
        return members.mapIndexed { index, member -> Claim(lineId, member, pool / count + if (index < pool % count) 1 else 0) }
    }

    /**
     * Split the Rest Evenly (managers): on every line with parts left, each participant who didn't say they had none of it
     * ([countedHadNone]) gets an even share of them, the leftover parts one each in rank order. A line every participant had
     * none of is skipped: it stays unclaimed. Returns the claims that change, lines in step order and people in rank order.
     * Running it again changes nothing. UtilitiesBillMath.swift:491-513.
     */
    public fun splitTheRestEvenly(input: Input): List<Claim> {
        val people = rankOrder(input.participants, input.billId)
        if (people.isEmpty()) return emptyList()
        val claims = countedClaims(input)
        val marks = countedHadNone(input)
        val changes = mutableListOf<Claim>()
        for (line in stepOrder(input.lines)) {
            if (!hasValidQuantity(line)) continue
            val held = claims[line.id].orEmpty()
            val rest = capacity(line) - claimedParts(held)
            if (rest <= 0) continue
            val skipped = marks[line.id].orEmpty()
            val takers = people.filter { it !in skipped }
            if (takers.isEmpty()) continue
            val count = takers.size.toLong()
            takers.forEachIndexed { index, person ->
                val added = rest / count + if (index < rest % count) 1 else 0
                if (added > 0) changes += Claim(line.id, person, (held[person] ?: 0L) + added)
            }
        }
        return changes
    }

    /**
     * A grocery split's pre-filled claims (M9.9): each line in [groups] is shared evenly by its group, as [shareAmong] shares
     * it. Lines in step order, people in rank order; a line or a person that isn't on the bill is left out.
     */
    public fun prefilledClaims(
        groups: Map<UUID, List<UUID>>,
        input: Input,
    ): List<Claim> = stepOrder(input.lines).flatMap { line -> groups[line.id]?.let { shareAmong(it, line.id, input) }.orEmpty() }

    // Cash at the table (§2.4)

    /**
     * The cash-friendly step for [code]: 50 for GBP, EUR and CHF; 100 for JPY, ISK and CLP; 1,000 for KRW, PYG and UGX;
     * 10,000 for VND; otherwise one major unit, 10^[exponent] (pass `MinorUnits.exponent(code)`). UtilitiesBillMath.swift:529-537.
     */
    public fun cashStep(
        code: String,
        exponent: Int,
    ): Long =
        when (code.uppercase()) {
            "GBP", "EUR", "CHF" -> 50L
            "JPY", "ISK", "CLP" -> 100L
            "KRW", "PYG", "UGX" -> 1000L
            "VND" -> 10000L
            else -> (0 until maxOf(0, exponent)).fold(1L) { value, _ -> value * 10 }
        }

    /** [amount] rounded up to a multiple of [step]; 0 for nothing owed or a credit. */
    public fun cash(
        amount: Long,
        step: Long,
    ): Long = if (amount <= 0) 0L else (amount + step - 1) / step * step

    /**
     * The "Put in" amount to show, or null when there's nothing to suggest: a step of 1, nothing owed, or an amount that's
     * already cash-friendly.
     */
    public fun cashSuggestion(
        amount: Long,
        step: Long,
    ): Long? = cash(amount, step).takeIf { step > 1 && amount > 0 && it != amount }

    /**
     * "Rounded up for cash: x over the bill": Σ over the people of their cash amount minus Σ of their totals. With nothing
     * unclaimed that's Σ cash − the bill total.
     */
    public fun cashOver(
        result: Result,
        step: Long,
    ): Long = result.shares.values.sumOf { cash(it.total, step) - it.total }
}
