package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

// Balances (holiday plan M8, docs/plans/designs/M8-balances.md §1–§2): who owes whom across a scope's bills and settlements,
// per currency, and the fewest payments that clear it. A balance is never stored: every phone derives it from the rows it
// already holds. A port of iOS's UtilitiesBalances.swift, pure; the shared vectors are iOS's ClearlistTests/BalanceVectors.json
// ([BalanceMathTest]).
//
// Where Swift wraps (`&+`), Kotlin's Long does the same; where Swift's plain arithmetic would trap, this uses
// `Math.*Exact`, which throws (as BillMath does). Keys and currency codes order by their UTF-8 bytes ([PartyKey.precedes]).

// Parties (§1.2)

/**
 * A party's key (iOS `PartyKey`, UtilitiesBalances.swift:16-68). Keys order everything, on both platforms, by the plain byte
 * order of their UTF-8 ([precedes]).
 */
public object PartyKey {
    /** The device's user on personal bills and settlements. */
    public const val ME: String = "me"

    /** Every former member (a deleted account), pooled. */
    public const val FORMER: String = "f"

    /** "m:" + the lowercase user id. */
    public fun member(userId: String): String = "m:" + SwiftText.lowercased(userId)

    /** "g:" + the lowercase hex SHA-256 of UTF-8([guestNorm] of [name]), so "Sam" and "sam" are one person. */
    public fun guest(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(guestNorm(name).toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(2 + 2 * digest.size).append("g:")
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            hex.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return hex.toString()
    }

    /**
     * NFC, then Swift's lowercase (per scalar, so a final capital sigma is σ, not Kotlin's ς), as `bill_settlements_guard`
     * compares guests. Stored names are already trimmed and bounded.
     */
    public fun guestNorm(name: String): String = SwiftText.lowercased(SwiftText.canonical(name))

    /** A bill participant's key: a guest without a name (never produced) counts as a former member. */
    public fun of(participant: BillSnapshot.Participant): String =
        when (val kind = participant.kind) {
            BillSnapshot.Participant.Kind.Me -> ME
            is BillSnapshot.Participant.Kind.Member -> member(kind.userId)
            BillSnapshot.Participant.Kind.Guest -> participant.name?.takeIf { it.isNotEmpty() }?.let(::guest) ?: FORMER
            BillSnapshot.Participant.Kind.Former -> FORMER
        }

    /** A settlement party's key. */
    public fun of(party: BillSettlementSnapshot.Party): String =
        when (party) {
            BillSettlementSnapshot.Party.Me -> ME
            is BillSettlementSnapshot.Party.Member -> member(party.userId)
            is BillSettlementSnapshot.Party.Guest -> if (party.name.isEmpty()) FORMER else guest(party.name)
            BillSettlementSnapshot.Party.Former -> FORMER
        }

    /** The member's lowercase user id, for an "m:" key. */
    public fun userId(key: String): String? = if (key.startsWith("m:")) key.substring(2) else null

    public fun isGuest(key: String): Boolean = key.startsWith("g:")

    /**
     * Whether [first] comes before [second] in the byte order of their UTF-8 (Swift `utf8.lexicographicallyPrecedes`), which
     * is their code points' order: Kotlin's `compareTo` orders UTF-16 units, which differs past U+FFFF.
     */
    public fun precedes(
        first: String,
        second: String,
    ): Boolean = compare(first, second) < 0

    /** The byte order of the keys' UTF-8 ([precedes]), as a comparator. */
    public val ORDER: Comparator<String> = Comparator(::compare)

    private fun compare(
        first: String,
        second: String,
    ): Int {
        var i = 0
        var j = 0
        while (i < first.length && j < second.length) {
            val a = first.codePointAt(i)
            val b = second.codePointAt(j)
            if (a != b) return a.compareTo(b)
            i += Character.charCount(a)
            j += Character.charCount(b)
        }
        return (first.length - i).compareTo(second.length - j)
    }

    private const val HEX = "0123456789abcdef"
}

/** Who a party is, with the spelling to show (iOS `BalanceParty`, UtilitiesBalances.swift:70-85). */
public data class BalanceParty(
    val key: String,
    val kind: Kind,
    /**
     * A guest's spelling: the earliest bill in scope that names them (bills by `createdAt` ascending, null first, then the
     * id string; people by position, then id), else the earliest settlement's. A member's newest stamped participant name
     * (the last in that order). Null for "me" and former members.
     */
    val name: String? = null,
) {
    public sealed interface Kind {
        public data object Me : Kind

        public data class Member(
            val userId: String,
        ) : Kind

        public data object Guest : Kind

        public data object Former : Kind
    }
}

// The ledger (§2.2)

/** "from owes to amount": one payment that clears part of a currency's nets (iOS `Transfer`). */
public data class Transfer(
    val from: String,
    val to: String,
    /** Always > 0. */
    val amount: Long,
)

/** A transfer with its currency: a row of the Balances screen (§2.4; iOS `BalanceRow`, UtilitiesBalances.swift:97-119). */
public data class BalanceRow(
    val currency: String,
    val from: String,
    val to: String,
    val amount: Long,
) {
    public constructor(currency: String, transfer: Transfer) : this(currency, transfer.from, transfer.to, transfer.amount)

    val transfer: Transfer get() = Transfer(from, to, amount)

    /** 0 = from [myKey], 1 = to [myKey], 2 = between others. */
    public fun group(myKey: String): Int =
        when (myKey) {
            from -> 0
            to -> 1
            else -> 2
        }
}

/**
 * Payments their payer has sent and their recipient hasn't confirmed, for one pair and currency: "£23.40 sent, waiting for
 * Sam to confirm". They don't net; the debt they'd settle stays in the transfers (iOS `PendingPayment`).
 */
public data class PendingPayment(
    val currency: String,
    /** Who said they've sent it. */
    val from: String,
    /** Who's to confirm it (always a member: a guest or a former member can't, so theirs are confirmed). */
    val to: String,
    /** Σ of the pending settlements' amounts. */
    val amount: Long,
    /** The pending settlements, by id string. */
    val settlementIds: List<UUID>,
)

/** One former-member amount of [BalanceLedger.formerRows]. */
public data class FormerRow(
    val currency: String,
    val key: String,
    val amount: Long,
)

/** A scope's balances (§1.3–1.5; iOS `BalanceLedger`, UtilitiesBalances.swift:135-182). Positive nets are owed to the party. */
public data class BalanceLedger(
    /** currency → key → net, zero entries and empty currencies removed; each currency sums to 0. */
    val nets: Map<String, Map<String, Long>> = emptyMap(),
    /** [BalanceMath.simplify] of each currency's nets. */
    val transfers: Map<String, List<Transfer>> = emptyMap(),
    /** currency → key → amount: positive, former members owe that party; negative, it owes them. */
    val former: Map<String, Map<String, Long>> = emptyMap(),
    /** What nobody has claimed on counted bills, per currency (only > 0). Owed by nobody. */
    val unclaimed: Map<String, Long> = emptyMap(),
    /** `one_paid` bills without a payer (not counted). */
    val noPayer: Int = 0,
    /** Bills [BillMath.split] refuses (not counted; impossible past the gross cap). */
    val tooLarge: Int = 0,
    /** Everyone on a bill or a settlement in scope, by key. */
    val parties: Map<String, BalanceParty> = emptyMap(),
    /** Pending settlements per (from, to, currency), by currency, then from, then to. Not in the nets. */
    val pending: List<PendingPayment> = emptyList(),
) {
    /**
     * What [from] has sent [to] in [currency] that's waiting to be confirmed (0 when nothing is), so a screen doesn't offer to
     * pay that debt a second time.
     */
    public fun pendingAmount(
        from: String,
        to: String,
        currency: String,
    ): Long = pending.firstOrNull { it.from == from && it.to == to && it.currency == currency }?.amount ?: 0L

    /** [key]'s net per currency, only where it isn't 0. */
    public fun position(key: String): Map<String, Long> =
        buildMap { for ((currency, amounts) in nets) amounts[key]?.let { put(currency, it) } }

    /**
     * Every currency's transfers, ordered by group (from me, to me, others), currency code, amount descending, then the from
     * and to keys (§2.4).
     */
    public fun rows(myKey: String): List<BalanceRow> =
        transfers
            .flatMap { (currency, list) -> list.map { BalanceRow(currency, it) } }
            .sortedWith(BalanceMath.rowOrder(myKey))

    /** The former-member amounts that aren't 0, by currency then key. */
    val formerRows: List<FormerRow>
        get() =
            former
                .flatMap { (currency, amounts) -> amounts.map { (key, amount) -> FormerRow(currency, key, amount) } }
                .sortedWith { first, second ->
                    if (first.currency != second.currency) {
                        PartyKey.ORDER.compare(first.currency, second.currency)
                    } else {
                        PartyKey.ORDER.compare(first.key, second.key)
                    }
                }

    /** Nothing counted, nothing reported. */
    val isEmpty: Boolean
        get() = nets.isEmpty() && former.isEmpty() && unclaimed.isEmpty() && noPayer == 0 && tooLarge == 0 && pending.isEmpty()
}

// The maths

/** iOS `BalanceMath` (UtilitiesBalances.swift:186-482). */
public object BalanceMath {
    /** Up to this many non-zero parties in a currency, the transfers are exactly the fewest (§2.3). */
    public const val EXACT_LIMIT: Int = 15

    /** The largest settlement row (`bill_settlements.amount_minor`, [BillMath.MAX_MINOR]). */
    public const val MAX_ROW: Long = 1_000_000_000L

    /** The most rows one payment chunks into (`ServerBounds.settlementMaxRows`). */
    public const val MAX_ROWS: Int = 20

    // Ledger (§1.3–1.5, §2.2)

    /**
     * The balances of [bills] and [settlements] (live ones; tombstones are already out). The result never depends on the
     * order of either, or of the participants inside a bill (UtilitiesBalances.swift:196-278).
     */
    public fun ledger(
        bills: List<BillSnapshot>,
        settlements: List<BillSettlementSnapshot>,
    ): BalanceLedger {
        val nets = HashMap<String, HashMap<String, Long>>()
        val former = HashMap<String, HashMap<String, Long>>()
        val parties = HashMap<String, BalanceParty>()
        val unclaimed = HashMap<String, Long>()
        var noPayer = 0
        var tooLarge = 0

        fun add(
            map: HashMap<String, HashMap<String, Long>>,
            currency: String,
            key: String,
            amount: Long,
        ) {
            val amounts = map.getOrPut(currency) { HashMap() }
            amounts[key] = (amounts[key] ?: 0L) + amount
        }

        // "debtor owes creditor amount" (§1.5). Wrapping sums, as Swift's `&+`; unreachable in practice.
        fun book(
            debtor: String,
            creditor: String,
            amount: Long,
            currency: String,
        ) {
            if (debtor == creditor || amount == 0L) return
            when {
                debtor == PartyKey.FORMER -> add(former, currency, creditor, amount)
                creditor == PartyKey.FORMER -> add(former, currency, debtor, 0L - amount)
                else -> {
                    add(nets, currency, creditor, amount)
                    add(nets, currency, debtor, 0L - amount)
                }
            }
        }

        for (bill in bills.sortedWith(BILL_ORDER)) {
            val people = uniquePeople(bill)
            noteParties(people, parties)
            // 1. Everyone paid their own share at the table.
            if (bill.mode != BillMode.ONE_PAID) continue
            // 2. Nobody paid (or the payer isn't on the bill).
            val payerId = bill.payerParticipantId
            val payer = people.firstOrNull { it.id == payerId }
            if (payerId == null || payer == null) {
                noPayer += 1
                continue
            }
            // 3. Too large to split.
            val result = BillMath.split(bill.input)
            if (result == null) {
                tooLarge += 1
                continue
            }
            // 4. Everyone else owes the payer their share; a credit (an equal discount) makes the payer owe.
            val payerKey = PartyKey.of(payer)
            for (person in people) {
                if (person.id == payer.id) continue
                val share = result.shares[person.id]?.total ?: 0L
                if (share > 0) {
                    book(PartyKey.of(person), payerKey, share, bill.currency)
                } else if (share < 0) {
                    book(payerKey, PartyKey.of(person), 0L - share, bill.currency)
                }
            }
            // 5. Unclaimed money is owed by nobody; it's reported.
            if (result.unclaimed.total > 0) unclaimed[bill.currency] = (unclaimed[bill.currency] ?: 0L) + result.unclaimed.total
        }

        // A confirmed "F paid T a" is booked as "T owes F a" (§1.4); a pending one is only reported.
        val pending = mutableListOf<PendingPayment>()
        for (settlement in settlements.sortedWith(SETTLEMENT_ORDER)) {
            noteParty(settlement.from, parties)
            noteParty(settlement.to, parties)
            val from = PartyKey.of(settlement.from)
            val to = PartyKey.of(settlement.to)
            if (isPending(settlement)) {
                val index = pending.indexOfFirst { it.from == from && it.to == to && it.currency == settlement.currency }
                if (index >= 0) {
                    val payment = pending[index]
                    pending[index] =
                        payment.copy(
                            amount = payment.amount + settlement.amountMinor,
                            settlementIds = payment.settlementIds + settlement.id,
                        )
                } else {
                    pending += PendingPayment(settlement.currency, from, to, settlement.amountMinor, listOf(settlement.id))
                }
                continue
            }
            book(to, from, settlement.amountMinor, settlement.currency)
        }

        val keptNets = nonZero(nets)
        return BalanceLedger(
            nets = keptNets,
            transfers = keptNets.mapValues { (_, amounts) -> simplify(amounts) },
            former = nonZero(former),
            unclaimed = unclaimed,
            noPayer = noPayer,
            tooLarge = tooLarge,
            parties = parties,
            pending =
                pending
                    .map { payment ->
                        payment.copy(settlementIds = payment.settlementIds.sortedWith(compareBy(PartyKey.ORDER) { it.toString() }))
                    }.sortedWith(PENDING_ORDER),
        )
    }

    /**
     * Whether a settlement waits for its recipient: pending, to a member. A guest, a former member or the device's user on a
     * personal scope has no account to confirm with, so a payment to them is confirmed (UtilitiesBalances.swift:280-284).
     */
    public fun isPending(settlement: BillSettlementSnapshot): Boolean =
        settlement.status == BillSettlementStatus.PENDING && PartyKey.userId(PartyKey.of(settlement.to)) != null

    private fun <T> byCreatedThenId(
        createdAt: (T) -> Instant?,
        id: (T) -> UUID,
    ): Comparator<T> =
        Comparator { first, second ->
            val (a, b) = createdAt(first) to createdAt(second)
            when {
                a != b && a == null -> -1
                a != b && b == null -> 1
                a != b -> a!!.compareTo(b)
                else -> PartyKey.ORDER.compare(id(first).toString(), id(second).toString())
            }
        }

    /** Bills by `createdAt` ascending (null first), then the lowercase id string. */
    private val BILL_ORDER: Comparator<BillSnapshot> = byCreatedThenId({ it.createdAt }, { it.id })

    private val SETTLEMENT_ORDER: Comparator<BillSettlementSnapshot> = byCreatedThenId({ it.createdAt }, { it.id })

    private val PENDING_ORDER: Comparator<PendingPayment> =
        Comparator { first, second ->
            when {
                first.currency != second.currency -> PartyKey.ORDER.compare(first.currency, second.currency)
                first.from != second.from -> PartyKey.ORDER.compare(first.from, second.from)
                else -> PartyKey.ORDER.compare(first.to, second.to)
            }
        }

    /** The bill's people by position, then id, each id once. */
    private fun uniquePeople(bill: BillSnapshot): List<BillSnapshot.Participant> {
        val seen = HashSet<UUID>()
        return bill.participants
            .sortedWith(compareBy<BillSnapshot.Participant> { it.position }.thenBy(PartyKey.ORDER) { it.id.toString() })
            .filter { seen.add(it.id) }
    }

    /** Records the bill's people: a guest keeps the first spelling seen, a member the last stamped name. */
    private fun noteParties(
        people: List<BillSnapshot.Participant>,
        parties: HashMap<String, BalanceParty>,
    ) {
        for (person in people) {
            val key = PartyKey.of(person)
            when (val kind = person.kind) {
                BillSnapshot.Participant.Kind.Me -> parties.putIfAbsent(key, BalanceParty(key, BalanceParty.Kind.Me))
                BillSnapshot.Participant.Kind.Former -> parties.putIfAbsent(key, BalanceParty(key, BalanceParty.Kind.Former))
                is BillSnapshot.Participant.Kind.Member -> {
                    val stamped = person.name?.takeIf { it.isNotEmpty() }
                    val earlier = parties[key]?.name
                    parties[key] = BalanceParty(key, BalanceParty.Kind.Member(SwiftText.lowercased(kind.userId)), stamped ?: earlier)
                }
                BillSnapshot.Participant.Kind.Guest ->
                    if (key == PartyKey.FORMER) {
                        parties.putIfAbsent(key, BalanceParty(key, BalanceParty.Kind.Former))
                    } else {
                        parties.putIfAbsent(key, BalanceParty(key, BalanceParty.Kind.Guest, person.name))
                    }
            }
        }
    }

    /** Records a settlement's party when no bill has (a settlement's guest spelling comes after any bill's). */
    private fun noteParty(
        party: BillSettlementSnapshot.Party,
        parties: HashMap<String, BalanceParty>,
    ) {
        val key = PartyKey.of(party)
        if (parties[key] != null) return
        parties[key] =
            when (party) {
                BillSettlementSnapshot.Party.Me -> BalanceParty(key, BalanceParty.Kind.Me)
                is BillSettlementSnapshot.Party.Member -> BalanceParty(key, BalanceParty.Kind.Member(SwiftText.lowercased(party.userId)))
                is BillSettlementSnapshot.Party.Guest ->
                    if (key ==
                        PartyKey.FORMER
                    ) {
                        BalanceParty(key, BalanceParty.Kind.Former)
                    } else {
                        BalanceParty(key, BalanceParty.Kind.Guest, party.name)
                    }
                BillSettlementSnapshot.Party.Former -> BalanceParty(key, BalanceParty.Kind.Former)
            }
    }

    private fun nonZero(amounts: Map<String, Map<String, Long>>): Map<String, Map<String, Long>> =
        amounts.mapValues { (_, values) -> values.filterValues { it != 0L } }.filterValues { it.isNotEmpty() }

    // Simplification (§2.3)

    /**
     * The fewest transfers that clear one currency's nets (which sum to 0): exactly the fewest for up to [EXACT_LIMIT] non-zero
     * parties, the greedy match above that. Ordered by amount descending, then the from and to keys.
     */
    public fun simplify(nets: Map<String, Long>): List<Transfer> {
        val keys = nets.filterValues { it != 0L }.keys.sortedWith(PartyKey.ORDER)
        if (keys.isEmpty()) return emptyList()
        val values = keys.map { nets.getValue(it) }
        val groups = if (keys.size <= EXACT_LIMIT) maxZeroSumPartition(values) else listOf(keys.indices.toList())
        return groups.flatMap { group -> greedyMatch(group.map { keys[it] to values[it] }) }.sortedWith(TRANSFER_ORDER)
    }

    /**
     * The greedy match alone over every non-zero party, in the order it pays (largest creditor and largest debtor first, ties
     * by the smaller key).
     */
    public fun greedy(nets: Map<String, Long>): List<Transfer> =
        greedyMatch(
            nets.filterValues { it != 0L }.map { (key, value) ->
                key to
                    value
            },
        )

    /** Amount descending, then from, then to. */
    public fun transferPrecedes(
        first: Transfer,
        second: Transfer,
    ): Boolean = TRANSFER_ORDER.compare(first, second) < 0

    /** §2.4: group (0 from me, 1 to me, 2 others), currency code, amount descending, from, to. */
    public fun rowPrecedes(
        first: BalanceRow,
        second: BalanceRow,
        myKey: String,
    ): Boolean = rowOrder(myKey).compare(first, second) < 0

    /** [transferPrecedes] as a comparator. */
    public val TRANSFER_ORDER: Comparator<Transfer> =
        Comparator { first, second ->
            when {
                first.amount != second.amount -> second.amount.compareTo(first.amount)
                first.from != second.from -> PartyKey.ORDER.compare(first.from, second.from)
                else -> PartyKey.ORDER.compare(first.to, second.to)
            }
        }

    /** [rowPrecedes] as a comparator. */
    public fun rowOrder(myKey: String): Comparator<BalanceRow> =
        Comparator { first, second ->
            val (g1, g2) = first.group(myKey) to second.group(myKey)
            when {
                g1 != g2 -> g1.compareTo(g2)
                first.currency != second.currency -> PartyKey.ORDER.compare(first.currency, second.currency)
                else -> TRANSFER_ORDER.compare(first.transfer, second.transfer)
            }
        }

    /**
     * The most groups the parties (indices into [values]) split into with each group summing to 0, each group's indices in
     * walking order. [values] are at most [EXACT_LIMIT] non-zero nets (UtilitiesBalances.swift:377-428).
     */
    internal fun maxZeroSumPartition(values: List<Long>): List<List<Int>> {
        val count = values.size
        val full = (1 shl count) - 1
        val sum = LongArray(full + 1)
        for (mask in 1..full) {
            val low = Integer.numberOfTrailingZeros(mask)
            sum[mask] = sum[mask xor (1 shl low)] + values[low]
        }
        // dp[mask]: the most zero-sum prefixes of the best order of adding mask's parties.
        val dp = IntArray(full + 1)
        for (mask in 1..full) {
            var best = 0
            var rest = mask
            while (rest != 0) {
                val index = Integer.numberOfTrailingZeros(rest)
                best = maxOf(best, dp[mask xor (1 shl index)])
                rest = rest and (rest - 1)
            }
            dp[mask] = best + (if (sum[mask] == 0L) 1 else 0)
        }
        // Walk back: each step removes the smallest index that keeps the best count.
        val order = ArrayDeque<Int>()
        var mask = full
        while (mask != 0) {
            val zero = if (sum[mask] == 0L) 1 else 0
            var rest = mask
            while (rest != 0) {
                val index = Integer.numberOfTrailingZeros(rest)
                if (dp[mask xor (1 shl index)] + zero == dp[mask]) {
                    order.addFirst(index)
                    mask = mask xor (1 shl index)
                    break
                }
                rest = rest and (rest - 1)
            }
        }
        val groups = mutableListOf<List<Int>>()
        var group = mutableListOf<Int>()
        var running = 0L
        for (index in order) {
            group += index
            running += values[index]
            if (running == 0L) {
                groups += group
                group = mutableListOf()
            }
        }
        if (group.isNotEmpty()) groups += group // nets that don't sum to 0 (never from a ledger)
        return groups
    }

    /** Largest creditor pays from the largest debtor, ties by the smaller key, until nobody is owed. */
    private fun greedyMatch(entries: List<Pair<String, Long>>): List<Transfer> {
        val amounts = HashMap<String, Long>()
        for ((key, amount) in entries) amounts.putIfAbsent(key, amount)
        val transfers = mutableListOf<Transfer>()
        while (true) {
            var creditor: Pair<String, Long>? = null
            var debtor: Pair<String, Long>? = null
            for ((key, amount) in amounts) {
                if (amount > 0) {
                    val best = creditor
                    if (best != null && (best.second > amount || (best.second == amount && PartyKey.precedes(best.first, key)))) continue
                    creditor = key to amount
                } else if (amount < 0) {
                    val best = debtor
                    if (best != null && (best.second < amount || (best.second == amount && PartyKey.precedes(best.first, key)))) continue
                    debtor = key to amount
                }
            }
            if (creditor == null || debtor == null) return transfers
            val amount = minOf(creditor.second, Math.negateExact(debtor.second))
            transfers += Transfer(from = debtor.first, to = creditor.first, amount = amount)
            amounts[creditor.first] = Math.subtractExact(creditor.second, amount)
            amounts[debtor.first] = Math.addExact(debtor.second, amount)
        }
    }

    // Large amounts (§2.6)

    /**
     * One payment as settlement rows of at most [MAX_ROW]: 2,500,000,000 → [10⁹, 10⁹, 5×10⁸]. Null when it's below 1 or
     * would need more than [MAX_ROWS] rows ("This amount is too large to record.").
     */
    public fun chunks(amount: Long): List<Long>? {
        if (amount < 1 || amount > MAX_ROW * MAX_ROWS) return null
        val rows = MutableList((amount / MAX_ROW).toInt()) { MAX_ROW }
        if (amount % MAX_ROW > 0) rows += amount % MAX_ROW
        return rows
    }

    // History (§2.4)

    /**
     * Settlements by `settledAt` descending (null as `createdAt`), then `createdAt` descending, then the id string
     * ascending.
     */
    public fun history(settlements: List<BillSettlementSnapshot>): List<BillSettlementSnapshot> =
        settlements.sortedWith(
            compareByDescending<BillSettlementSnapshot> { it.settledAt ?: it.createdAt ?: Instant.MIN }
                .thenByDescending { it.createdAt ?: Instant.MIN }
                .thenBy(PartyKey.ORDER) { it.id.toString() },
        )
}

// Settle up (§2.6)

/**
 * What the stores record: one settlement per row, sharing [groupId] (a converted or chunked payment) and, for a converted
 * one, what was paid (iOS `SettlementPlan`, UtilitiesBalances.swift:486-509).
 */
public data class SettlementPlan(
    val rows: List<Row>,
    val groupId: UUID?,
    val paid: Paid?,
    /** Every row's status: pending while its recipient (a member who isn't the recorder) hasn't confirmed it. */
    val status: BillSettlementStatus = BillSettlementStatus.CONFIRMED,
) {
    public data class Row(
        val from: BillSettlementSnapshot.Party,
        val to: BillSettlementSnapshot.Party,
        val amountMinor: Long,
        val currency: String,
    )

    /** A converted settle-up: the amount paid in [currency], at [fxDate]'s rates. */
    public data class Paid(
        val minor: Long,
        val currency: String,
        /** "yyyy-MM-dd". */
        val fxDate: String,
    )
}

/** "Settle Everything in <home>" between two parties (§2.6; iOS `ConvertedPlan`, UtilitiesBalances.swift:511-528). */
public data class ConvertedPlan(
    /** The two parties; [amounts] and [parts] are signed from [me]'s side. */
    val me: String,
    val other: String,
    /** Per currency, in that currency: Σ me → other − Σ other → me. */
    val amounts: Map<String, Long>,
    /** The same in the home currency, each rounded on its own. */
    val parts: Map<String, Long>,
    /** Who pays: [me] when Σ parts > 0, else the other. */
    val payer: String,
    /** |Σ parts|, in [paidCurrency] (0 when the currencies cancel out). */
    val paid: Long,
    val paidCurrency: String,
    val fxDate: String,
    /** Every transfer between the two in full, each in its own currency and direction. */
    val rows: List<BalanceRow>,
)

/** iOS `SettleUp` (UtilitiesBalances.swift:530-600). */
public object SettleUp {
    /**
     * The converted plan between [me] and [other], or null when it isn't offered: their transfers span fewer than 2
     * currencies, a rate (or the home currency's) is missing, or a transfer or the net is above 10⁹.
     */
    public fun converted(
        me: String,
        other: String,
        transfers: List<BalanceRow>,
        home: String,
        table: FxTable,
    ): ConvertedPlan? {
        if (me == other) return null
        val rows = transfers.filter { (it.from == me && it.to == other) || (it.from == other && it.to == me) }
        val currencies = rows.mapTo(HashSet()) { it.currency }
        if (currencies.size < 2 ||
            !table.has(home) ||
            !currencies.all(table::has) ||
            rows.any { it.amount > BalanceMath.MAX_ROW }
        ) {
            return null
        }
        val amounts = LinkedHashMap<String, Long>()
        for (row in rows) {
            amounts[row.currency] =
                Math.addExact(amounts[row.currency] ?: 0L, if (row.from == me) row.amount else Math.negateExact(row.amount))
        }
        val parts = LinkedHashMap<String, Long>()
        for ((currency, amount) in amounts) parts[currency] = FxMath.convert(amount, currency, home, table) ?: return null
        val net = parts.values.fold(0L, Math::addExact)
        if (net !in -BalanceMath.MAX_ROW..BalanceMath.MAX_ROW) return null
        return ConvertedPlan(
            me = me,
            other = other,
            amounts = amounts,
            parts = parts,
            payer = if (net > 0) me else other,
            paid = Math.abs(net),
            paidCurrency = home,
            fxDate = table.date,
            rows = rows,
        )
    }

    /**
     * The settlement party for a key: `m:<id>` a member, `me` the device's user, a guest by the party's spelling (the server
     * matches it case-insensitively). Null for former members, or a guest with no spelling.
     */
    public fun party(
        key: String,
        parties: Map<String, BalanceParty>,
    ): BillSettlementSnapshot.Party? {
        if (key == PartyKey.ME) return BillSettlementSnapshot.Party.Me
        PartyKey.userId(key)?.let { return BillSettlementSnapshot.Party.Member(it) }
        if (PartyKey.isGuest(key)) {
            val name = parties[key]?.name
            if (!name.isNullOrEmpty()) return BillSettlementSnapshot.Party.Guest(name)
        }
        return null
    }

    /**
     * The status a payment to [recipient] is recorded with by [recorder] (the device user's key; null on a personal scope):
     * pending when the recipient is a member other than the recorder, who must confirm it; confirmed when the recipient
     * records it, or has no account (a guest, a former member, "me").
     */
    public fun status(
        recipient: String,
        recorder: String?,
    ): BillSettlementStatus {
        if (recorder == null || PartyKey.userId(recipient) == null || recipient == recorder) return BillSettlementStatus.CONFIRMED
        return BillSettlementStatus.PENDING
    }

    /**
     * Settling a row "from owes to t" with [amount] (1…t; a partial payment leaves the rest owed): one settlement from → to,
     * or chunked rows of one group above 10⁹, with [status]. Null when the amount is out of range, too large to record, or a
     * party can't be settled with.
     */
    public fun plan(
        row: BalanceRow,
        amount: Long,
        parties: Map<String, BalanceParty>,
        recorder: String? = null,
        groupId: UUID = UUID.randomUUID(),
    ): SettlementPlan? {
        if (amount < 1 || amount > row.amount) return null
        val chunks = BalanceMath.chunks(amount) ?: return null
        val from = party(row.from, parties) ?: return null
        val to = party(row.to, parties) ?: return null
        val rows = chunks.map { SettlementPlan.Row(from, to, it, row.currency) }
        return SettlementPlan(rows, if (rows.size > 1) groupId else null, null, status(row.to, recorder))
    }

    /**
     * A converted plan's settlements: every row in full, one group, the same paid fields on each, and one status for the
     * group: pending whenever the other party is a member other than the recorder, whichever way the net goes (the server
     * can't check the netting rates and stores no direction, so the recorder is never trusted as the net recipient; M8
     * §3.5.1); confirmed when the other is a guest, a former member or "me".
     */
    public fun plan(
        converted: ConvertedPlan,
        parties: Map<String, BalanceParty>,
        recorder: String? = null,
        groupId: UUID = UUID.randomUUID(),
    ): SettlementPlan? {
        val rows =
            converted.rows.map { row ->
                val from = party(row.from, parties) ?: return null
                val to = party(row.to, parties) ?: return null
                SettlementPlan.Row(from, to, row.amount, row.currency)
            }
        if (rows.isEmpty()) return null
        return SettlementPlan(
            rows = rows,
            groupId = groupId,
            paid = SettlementPlan.Paid(converted.paid, converted.paidCurrency, converted.fxDate),
            status = status(converted.other, recorder),
        )
    }
}
