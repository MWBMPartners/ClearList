package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The shared vectors

/**
 * BalanceVectors.json ([BalanceVectors.JSON]), read as iOS's `BalanceVectors` decodes it (BalanceMathTests.swift:15-187;
 * unknown keys, like "about", are ignored). FxTest, PaymentLinkTest, RecurrenceTest and QuickExpenseTest read it too.
 */
internal class BalanceVectorFile(
    root: JsonObject,
) {
    data class GuestKey(
        val name: String,
        val key: String,
    )

    data class Person(
        val id: String,
        val kind: String,
        val user: String?,
        val name: String?,
    )

    data class Line(
        val id: String,
        val position: Int,
        val quantity: Long,
        val total: Long,
    )

    data class Claim(
        val line: String,
        val person: String,
        val parts: Long,
    )

    data class Extra(
        val amount: Long,
        val split: String,
    )

    data class Bill(
        val id: String,
        val currency: String,
        val mode: String,
        val payer: String?,
        val people: List<Person>,
        val lines: List<Line>,
        val claims: List<Claim>,
        val extras: Map<String, Extra>?,
    )

    data class Party(
        val kind: String,
        val user: String?,
        val name: String?,
    )

    data class Settlement(
        val id: String,
        val from: Party,
        val to: Party,
        val amount: Long,
        val currency: String,
        /** "pending" or "confirmed"; none (as M7's rows) is confirmed. */
        val status: String?,
    )

    data class Move(
        val from: String,
        val to: String,
        val amount: Long,
        val currency: String?,
    )

    data class Expected(
        val nets: Map<String, Map<String, Long>>,
        val transfers: Map<String, List<Move>>,
        val former: Map<String, Map<String, Long>>,
        val unclaimed: Map<String, Long>,
        val noPayer: Int,
        /** Pending payments per pair and currency; none written means none. */
        val pending: List<Move>?,
    )

    data class Ledger(
        val name: String,
        val bills: List<Bill>,
        val settlements: List<Settlement>,
        val expected: Expected,
    )

    data class Simplify(
        val name: String,
        val nets: Map<String, Long>,
        val transfers: List<Move>,
        val greedyAlone: List<Move>?,
    )

    data class Property(
        val seedBase: String,
        val trials: Int,
        val parties: Int,
        val exactTransfers: Int,
        val greedyTransfers: Int,
        val trialsWhereExactBeatsGreedy: Int,
    )

    data class Conversion(
        val amount: Long,
        val from: String,
        val to: String,
        val result: Long?,
    )

    data class Fx(
        val date: String,
        val rates: Map<String, String>,
        val conversions: List<Conversion>,
    )

    data class Converted(
        val name: String,
        val home: String,
        val me: String,
        val other: String,
        val transfers: List<Move>,
        val parts: Map<String, Long>?,
        val payer: String?,
        val paid: Long?,
        val paidCurrency: String?,
    )

    data class Chunk(
        val amount: Long,
        val rows: List<Long>?,
        val rowCount: Int?,
        val each: Long?,
    )

    data class Normalise(
        val provider: String,
        val input: String,
        val handle: String?,
    )

    data class Link(
        val provider: String,
        val handle: String,
        val amount: Long,
        val currency: String,
        val url: String?,
    )

    data class AmountText(
        val amount: Long,
        val currency: String,
        val text: String,
    )

    data class Occurrence(
        val anchor: String,
        val repeats: String,
        val index: Int,
        val date: String,
    )

    data class Due(
        val nextDue: String,
        val today: String,
        val due: Boolean,
    )

    data class Parts(
        val weights: List<Long>,
        val parts: List<Long>,
    )

    private fun JsonElement?.isAbsent(): Boolean = this == null || this is JsonNull

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.textOrNull(key: String): String? = this[key]?.takeUnless { it.isAbsent() }?.jsonPrimitive?.content

    private fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.long

    private fun JsonObject.numberOrNull(key: String): Long? = this[key]?.takeUnless { it.isAbsent() }?.jsonPrimitive?.long

    private fun JsonObject.whole(key: String): Int = getValue(key).jsonPrimitive.int

    private fun JsonObject.list(key: String): List<JsonObject> = getValue(key).jsonArray.map { it.jsonObject }

    private fun JsonObject.listOrNull(key: String): List<JsonObject>? =
        this[key]
            ?.takeUnless {
                it.isAbsent()
            }?.jsonArray
            ?.map { it.jsonObject }

    private fun JsonObject.numbers(key: String): List<Long> = getValue(key).jsonArray.map { it.jsonPrimitive.long }

    private fun JsonObject.amounts(key: String): Map<String, Long> =
        getValue(key).jsonObject.mapValues { (_, value) -> value.jsonPrimitive.long }

    private fun JsonObject.nested(key: String): Map<String, Map<String, Long>> =
        getValue(key).jsonObject.mapValues { (_, value) -> value.jsonObject.mapValues { (_, amount) -> amount.jsonPrimitive.long } }

    private fun move(json: JsonObject): Move = Move(json.text("from"), json.text("to"), json.number("amount"), json.textOrNull("currency"))

    private fun party(json: JsonObject): Party = Party(json.text("kind"), json.textOrNull("user"), json.textOrNull("name"))

    private fun bill(json: JsonObject): Bill =
        Bill(
            id = json.text("id"),
            currency = json.text("currency"),
            mode = json.text("mode"),
            payer = json.textOrNull("payer"),
            people = json.list("people").map { Person(it.text("id"), it.text("kind"), it.textOrNull("user"), it.textOrNull("name")) },
            lines = json.list("lines").map { Line(it.text("id"), it.whole("position"), it.number("quantity"), it.number("total")) },
            claims = json.list("claims").map { Claim(it.text("line"), it.text("person"), it.number("parts")) },
            extras =
                json["extras"]?.takeUnless { it.isAbsent() }?.jsonObject?.mapValues { (_, extra) ->
                    Extra(extra.jsonObject.number("amount"), extra.jsonObject.text("split"))
                },
        )

    val idPrefix: String = root.text("idPrefix")
    val partsPerUnit: Long = root.number("partsPerUnit")
    val guestKeys: List<GuestKey> = root.list("guestKeys").map { GuestKey(it.text("name"), it.text("key")) }
    val ledgers: List<Ledger> =
        root.list("ledgers").map { vector ->
            val expected = vector.getValue("expected").jsonObject
            Ledger(
                name = vector.text("name"),
                bills = vector.list("bills").map(::bill),
                settlements =
                    vector.list("settlements").map {
                        Settlement(
                            it.text("id"),
                            party(it.getValue("from").jsonObject),
                            party(it.getValue("to").jsonObject),
                            it.number("amount"),
                            it.text("currency"),
                            it.textOrNull("status"),
                        )
                    },
                expected =
                    Expected(
                        nets = expected.nested("nets"),
                        transfers =
                            expected.getValue("transfers").jsonObject.mapValues { (_, moves) ->
                                moves.jsonArray.map { move(it.jsonObject) }
                            },
                        former = expected.nested("former"),
                        unclaimed = expected.amounts("unclaimed"),
                        noPayer = expected.whole("noPayer"),
                        pending = expected.listOrNull("pending")?.map(::move),
                    ),
            )
        }
    val simplify: List<Simplify> =
        root.list("simplify").map {
            Simplify(it.text("name"), it.amounts("nets"), it.list("transfers").map(::move), it.listOrNull("greedyAlone")?.map(::move))
        }
    val property: Property =
        root.getValue("property").jsonObject.let {
            Property(
                it.text("seedBase"),
                it.whole("trials"),
                it.whole("parties"),
                it.whole("exactTransfers"),
                it.whole("greedyTransfers"),
                it.whole("trialsWhereExactBeatsGreedy"),
            )
        }
    val fx: Fx =
        root.getValue("fx").jsonObject.let { fx ->
            Fx(
                fx.text("date"),
                fx.getValue("rates").jsonObject.mapValues { (_, rate) -> rate.jsonPrimitive.content },
                fx.list("conversions").map { Conversion(it.number("amount"), it.text("from"), it.text("to"), it.numberOrNull("result")) },
            )
        }
    val converted: List<Converted> =
        root.list("converted").map {
            Converted(
                name = it.text("name"),
                home = it.text("home"),
                me = it.text("me"),
                other = it.text("other"),
                transfers = it.list("transfers").map(::move),
                parts = it["parts"]?.takeUnless { parts -> parts.isAbsent() }?.let { _ -> it.amounts("parts") },
                payer = it.textOrNull("payer"),
                paid = it.numberOrNull("paid"),
                paidCurrency = it.textOrNull("paidCurrency"),
            )
        }
    val chunks: List<Chunk> =
        root.list("chunks").map {
            Chunk(
                it.number("amount"),
                it["rows"]?.takeUnless { rows -> rows.isAbsent() }?.let { _ -> it.numbers("rows") },
                it.numberOrNull("rowCount")?.toInt(),
                it.numberOrNull("each"),
            )
        }
    private val links = root.getValue("paymentLinks").jsonObject
    val normalise: List<Normalise> =
        links
            .list(
                "normalise",
            ).map { Normalise(it.text("provider"), it.text("input"), it.textOrNull("handle")) }
    val urls: List<Link> =
        links
            .list(
                "urls",
            ).map { Link(it.text("provider"), it.text("handle"), it.number("amount"), it.text("currency"), it.textOrNull("url")) }
    val amountTexts: List<AmountText> =
        links
            .list(
                "amountText",
            ).map { AmountText(it.number("amount"), it.text("currency"), it.text("text")) }
    private val recurrence = root.getValue("recurrence").jsonObject
    val dates: List<Occurrence> =
        recurrence.list("dates").map { Occurrence(it.text("anchor"), it.text("repeats"), it.whole("index"), it.text("date")) }
    val due: List<Due> = recurrence.list("due").map { Due(it.text("nextDue"), it.text("today"), it.getValue("due").jsonPrimitive.boolean) }
    val parts: List<Parts> = recurrence.list("parts").map { Parts(it.numbers("weights"), it.numbers("parts")) }

    /** The id for a short id: the prefix, then the short id left-padded with 0 to 12 hex digits. */
    fun id(short: String): UUID = UUID.fromString(idPrefix + short.padStart(12, '0'))

    /** The lowercase id string for a short id. */
    fun userId(short: String): String = id(short).toString()

    /**
     * A key as the file writes it: `m:<short>` is a member's, `g:<name>` the guest key [guestKeys] gives that name (so the
     * test never computes it with the code under test); anything else is as written.
     */
    fun key(written: String): String {
        if (written.startsWith("m:")) return "m:" + userId(written.substring(2))
        if (written.startsWith("g:")) {
            val name = written.substring(2)
            return checkNotNull(guestKeys.firstOrNull { it.name == name }) { "no guest key for $name" }.key
        }
        return written
    }

    @JvmName("keyedByCurrency")
    fun keyed(amounts: Map<String, Map<String, Long>>): Map<String, Map<String, Long>> = amounts.mapValues { (_, nets) -> keyed(nets) }

    fun keyed(nets: Map<String, Long>): Map<String, Long> = nets.mapKeys { (key, _) -> key(key) }

    fun transfer(move: Move): Transfer = Transfer(key(move.from), key(move.to), move.amount)

    fun row(move: Move): BalanceRow = BalanceRow(move.currency.orEmpty(), key(move.from), key(move.to), move.amount)

    fun bill(bill: Bill): BillSnapshot {
        val people =
            bill.people.mapIndexed { index, person ->
                val kind =
                    when (person.kind) {
                        "member" -> BillSnapshot.Participant.Kind.Member(userId(person.user.orEmpty()))
                        "guest" -> BillSnapshot.Participant.Kind.Guest
                        "me" -> BillSnapshot.Participant.Kind.Me
                        else -> BillSnapshot.Participant.Kind.Former
                    }
                BillSnapshot.Participant(id(person.id), kind, person.name, index)
            }

        fun extra(name: String): BillMath.Extra =
            bill.extras?.get(name)?.let { BillMath.Extra(it.amount, BillSplit.fromRaw(it.split)) } ?: BillMath.Extra.ZERO
        return BillSnapshot(
            id = id(bill.id),
            mode = BillMode.fromRaw(bill.mode),
            payerParticipantId = bill.payer?.let(::id),
            currency = bill.currency,
            service = extra("service"),
            tip = extra("tip"),
            tax = extra("tax"),
            discount = extra("discount"),
            lines = bill.lines.map { BillSnapshot.Line(id(it.id), "Line", it.quantity, null, it.total, it.position) },
            participants = people,
            claims = bill.claims.map { BillMath.Claim(id(it.line), id(it.person), it.parts) },
        )
    }

    fun party(party: Party): BillSettlementSnapshot.Party =
        when (party.kind) {
            "member" -> BillSettlementSnapshot.Party.Member(userId(party.user.orEmpty()))
            "guest" -> BillSettlementSnapshot.Party.Guest(party.name.orEmpty())
            "me" -> BillSettlementSnapshot.Party.Me
            else -> BillSettlementSnapshot.Party.Former
        }

    fun settlement(settlement: Settlement): BillSettlementSnapshot =
        BillSettlementSnapshot(
            id = id(settlement.id),
            listId = null,
            billId = null,
            from = party(settlement.from),
            to = party(settlement.to),
            amountMinor = settlement.amount,
            currency = settlement.currency,
            status = BillSettlementStatus.fromRaw(settlement.status),
        )

    /** A pending summary as the file writes it (ids aside). */
    fun pending(moves: List<Move>?): List<BalanceRow> = moves.orEmpty().map(::row)

    fun ledger(vector: Ledger): BalanceLedger = BalanceMath.ledger(vector.bills.map(::bill), vector.settlements.map(::settlement))

    fun vector(prefix: String): Ledger = checkNotNull(ledgers.firstOrNull { it.name.startsWith("$prefix ") }) { "no vector $prefix" }

    val table: FxTable get() = checkNotNull(FxTable.parse(fx.date, fx.rates)) { "the fx vectors don't parse" }

    companion object {
        val shared: BalanceVectorFile by lazy { BalanceVectorFile(Json.parseToJsonElement(BalanceVectors.JSON).jsonObject) }
    }
}

// The generators (§2.13)

/**
 * Trial [trial]'s nets and the generator after it (iOS `generatedNets`, BalanceMathTests.swift:191-218). Seed [seedBase] +
 * trial; keys "m:" + idPrefix + 12-hex(counter), the counter from 0x200000 for each trial. g = base + r(spread) groups (1 +
 * r(3) for the pinned sets), each of size s = 2 + r(3): s − 1 values (1 + r(50)) × 100, negated when r(2) == 1, then the last
 * value −(their sum). A 0 takes no part (and no key).
 */
private fun generatedNets(
    trial: Int,
    seedBase: Long = 0xBA1A_0000,
    base: Long = 1,
    spread: Long = 3,
): Pair<Map<String, Long>, SplitMix64> {
    val rng = SplitMix64(seedBase + trial)
    val prefix = BalanceVectorFile.shared.idPrefix
    var counter = 0x200000
    val nets = LinkedHashMap<String, Long>()
    repeat((base + rng.r(spread)).toInt()) {
        val size = 2 + rng.r(3)
        val values = mutableListOf<Long>()
        repeat((size - 1).toInt()) {
            val value = (1 + rng.r(50)) * 100
            values += if (rng.r(2) == 1L) -value else value
        }
        values += -values.sum()
        for (value in values) {
            if (value == 0L) continue
            nets["m:" + prefix + counter.toString(16).padStart(12, '0')] = value
            counter += 1
        }
    }
    return nets to rng
}

/** The pinned small sets (≤ 12 parties: the exact path). */
private val smallTrials = 0 until 1000

/** Larger sets, 12–40 parties (seed 0xBA1B0000 + t, 6 + r(5) groups), for the properties above `EXACT_LIMIT`. */
private val largeTrials = 0 until 200

private fun largeNets(trial: Int): Map<String, Long> = generatedNets(trial, seedBase = 0xBA1B_0000, base = 6, spread = 5).first

/**
 * The fewest transfers by brute force over set partitions: n − f(all), f(S) = max over zero-sum T ⊆ S containing S's lowest
 * index of 1 + f(S \ T).
 */
private fun fewestTransfers(nets: Map<String, Long>): Int {
    val values = nets.values.filter { it != 0L }
    val count = values.size
    if (count == 0) return 0
    val full = (1 shl count) - 1
    val sum = LongArray(full + 1)
    for (mask in 1..full) {
        val low = Integer.numberOfTrailingZeros(mask)
        sum[mask] = sum[mask xor (1 shl low)] + values[low]
    }
    val memo = IntArray(full + 1) { -1 }

    fun most(set: Int): Int {
        if (set == 0) return 0
        if (memo[set] >= 0) return memo[set]
        val low = set and -set
        val rest = set xor low
        var best = 0
        var subset = rest
        while (true) {
            val group = subset or low
            if (sum[group] == 0L) best = maxOf(best, 1 + most(set xor group))
            if (subset == 0) break
            subset = (subset - 1) and rest
        }
        memo[set] = best
        return best
    }
    return count - most(full)
}

/** Each party's received − paid over [transfers]. */
private fun received(transfers: List<Transfer>): Map<String, Long> {
    val balance = HashMap<String, Long>()
    for (transfer in transfers) {
        balance[transfer.to] = (balance[transfer.to] ?: 0L) + transfer.amount
        balance[transfer.from] = (balance[transfer.from] ?: 0L) - transfer.amount
    }
    return balance.filterValues { it != 0L }
}

/** Every pinned set, every large set and every vector's nets. */
private fun everyNetSet(): List<Pair<String, Map<String, Long>>> {
    val file = BalanceVectorFile.shared
    return smallTrials.map { "trial $it" to generatedNets(it).first } +
        largeTrials.map { "large trial $it" to largeNets(it) } +
        file.simplify.map { it.name to file.keyed(it.nets) }
}

/** The 16-member key for a short id ("e1" … "ef", "e10"). */
private fun memberKey(index: Int): String = BalanceVectorFile.shared.key("m:e" + index.toString(16))

/** Three copies of S2 (5 parties each; greedy alone needs 4 transfers where 3 do) at ×1, ×10 and ×100. */
private fun fifteenParties(): Map<String, Long> {
    val s2 = listOf(3000L, 4000, -3000, -2000, -2000)
    val values = listOf(1L, 10, 100).flatMap { scale -> s2.map { it * scale } }
    return values.withIndex().associate { (offset, value) -> memberKey(offset + 1) to value }
}

/**
 * [fifteenParties] with the ×100 copy's first creditor split into 299,999 and 1: 16 parties, which the exact path would
 * clear in 10 transfers and the greedy match clears in 13.
 */
private fun sixteenParties(): Map<String, Long> = fifteenParties() + mapOf(memberKey(11) to 299_999L, memberKey(16) to 1L)

private const val GBP = "GBP"

/**
 * Ports of iOS BalanceMathTests (ClearlistTests/BalanceMathTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §1–§2, §11.2): the shared vectors in iOS's BalanceVectors.json ([BalanceVectors]) and the property tests over the same
 * SplitMix64 sets, whose totals the file pins. Runs on ART too, through :compat:device, which proves MessageDigest's SHA-256,
 * `Normalizer`'s NFC, BigInteger and the Long arithmetic there.
 */
class BalanceMathTest {
    private val file = BalanceVectorFile.shared

    private fun participant(
        short: String,
        kind: BillSnapshot.Participant.Kind,
        name: String? = null,
        position: Int,
    ): BillSnapshot.Participant = BillSnapshot.Participant(file.id(short), kind, name, position)

    /** A one-line bill of [total] in [currency], paid by [payer], each claim (person, parts) on the line. */
    private fun bill(
        short: String,
        currency: String = GBP,
        mode: BillMode = BillMode.ONE_PAID,
        payer: String?,
        people: List<BillSnapshot.Participant>,
        total: Long,
        claims: List<Pair<String, Long>>,
        createdAt: Instant? = null,
    ): BillSnapshot =
        BillSnapshot(
            id = file.id(short),
            mode = mode,
            payerParticipantId = payer?.let(file::id),
            currency = currency,
            createdAt = createdAt,
            lines = listOf(BillSnapshot.Line(file.id("c1"), "Line", 1, null, total, 0)),
            participants = people,
            claims = claims.map { (person, parts) -> BillMath.Claim(file.id("c1"), file.id(person), parts) },
        )

    private fun settlement(
        short: String,
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        amount: Long,
        currency: String = GBP,
    ): BillSettlementSnapshot = BillSettlementSnapshot(file.id(short), null, null, from, to, amount, currency)

    private fun member(short: String): BillSettlementSnapshot.Party = BillSettlementSnapshot.Party.Member(file.userId(short))

    private fun memberKind(short: String): BillSnapshot.Participant.Kind = BillSnapshot.Participant.Kind.Member(file.userId(short))

    // Shared vectors (§2.12)

    /** iOS BalanceMathTests.sharedVectorsBalanceExactly. */
    @Test
    fun `shared vectors balance exactly`() {
        assertEquals(BillMath.PARTS_PER_UNIT, file.partsPerUnit)
        assertEquals((1..13).map { "B$it" }, file.ledgers.map { it.name.substringBefore(' ') })
        for (vector in file.ledgers) {
            val ledger = file.ledger(vector)
            assertEquals(file.keyed(vector.expected.nets), ledger.nets, vector.name)
            assertEquals(vector.expected.transfers.mapValues { (_, moves) -> moves.map(file::transfer) }, ledger.transfers, vector.name)
            assertEquals(file.keyed(vector.expected.former), ledger.former, vector.name)
            assertEquals(vector.expected.unclaimed, ledger.unclaimed, vector.name)
            assertEquals(vector.expected.noPayer, ledger.noPayer, vector.name)
            assertEquals(0, ledger.tooLarge, vector.name)
            assertEquals(
                file.pending(vector.expected.pending),
                ledger.pending.map { BalanceRow(it.currency, it.from, it.to, it.amount) },
                vector.name,
            )
            for ((currency, nets) in ledger.nets) {
                assertEquals(0L, nets.values.sum(), "${vector.name} $currency")
                assertEquals(nets, received(ledger.transfers[currency].orEmpty()), "${vector.name} $currency")
            }
        }
        // B1, the taxi: £40.00 three ways on b1 gives Sam the extra penny by rank.
        val taxi = file.ledger(file.vector("B1"))
        assertEquals(mapOf(GBP to 2667L), taxi.position(file.key("m:e1")))
        assertEquals(listOf(1334L, 1333L), taxi.rows(file.key("m:e1")).map { it.amount })
    }

    /** iOS BalanceMathTests.guestKeysMatchSHA256OfTheNormalisedName. */
    @Test
    fun `guest keys match SHA-256 of the normalised name`() {
        for (entry in file.guestKeys) {
            assertEquals(entry.key, PartyKey.guest(entry.name), entry.name)
            assertTrue(entry.key.length == 66 && entry.key.startsWith("g:"))
            assertTrue(entry.key.drop(2).all { it in '0'..'9' || it in 'a'..'f' })
        }
        val emile = file.key("g:\u00c9mile")
        // NFC first: a decomposed "É" (E + U+0301) is the same person, in any case.
        assertEquals(emile, PartyKey.guest("E\u0301MILE"))
        assertEquals("\u00e9mile", PartyKey.guestNorm("E\u0301MILE"))
        // Only case and normal form: an unaccented name or a space is someone else.
        assertNotEquals(emile, PartyKey.guest("Emile"))
        assertNotEquals(emile, PartyKey.guest("\u00c9mile "))
        // The other keys.
        assertEquals(file.key("m:e1"), PartyKey.of(BillSettlementSnapshot.Party.Member(file.userId("e1").uppercase())))
        assertEquals(file.key("m:e1"), PartyKey.member(file.userId("e1").uppercase()))
        assertEquals("me", PartyKey.of(BillSettlementSnapshot.Party.Me))
        assertEquals("f", PartyKey.of(BillSettlementSnapshot.Party.Former))
        assertEquals(file.key("g:Sam"), PartyKey.of(BillSettlementSnapshot.Party.Guest("sam")))
        assertEquals("me", PartyKey.of(participant("a1", BillSnapshot.Participant.Kind.Me, position = 0)))
        assertEquals("f", PartyKey.of(participant("a1", BillSnapshot.Participant.Kind.Former, position = 0)))
        // A guest without a name (never produced) counts as a former member.
        assertEquals("f", PartyKey.of(participant("a1", BillSnapshot.Participant.Kind.Guest, name = null, position = 0)))
        assertEquals(file.key("g:Sam"), PartyKey.of(participant("a1", BillSnapshot.Participant.Kind.Guest, name = "Sam", position = 0)))

        // Two guests "Sam" and "sam" on one bill are one party: what one owes the other is a self-debt, dropped.
        val samSam =
            bill(
                "b1",
                payer = "a1",
                people =
                    listOf(
                        participant("a1", BillSnapshot.Participant.Kind.Guest, name = "Sam", position = 0),
                        participant("a2", BillSnapshot.Participant.Kind.Guest, name = "sam", position = 1),
                        participant("a3", memberKind("e1"), position = 2),
                    ),
                total = 900,
                claims = listOf("a1" to 240_240L, "a2" to 240_240L, "a3" to 240_240L),
            )
        val ledger = BalanceMath.ledger(listOf(samSam), emptyList())
        assertEquals(mapOf(GBP to mapOf(file.key("g:Sam") to 300L, file.key("m:e1") to -300L)), ledger.nets)

        // The spelling is the earliest bill's (createdAt, then id); a settlement's only when no bill names them.
        val b7 = file.ledger(file.vector("B7"))
        assertEquals(BalanceParty(file.key("g:Sam"), BalanceParty.Kind.Guest, "Sam"), b7.parties[file.key("g:Sam")])
        val bills = file.vector("B7").bills.map(file::bill)
        val dated = listOf(bills[0].copy(createdAt = Instant.ofEpochSecond(2_000)), bills[1].copy(createdAt = Instant.ofEpochSecond(1_000)))
        assertEquals("sam", BalanceMath.ledger(dated.reversed(), emptyList()).parties[file.key("g:Sam")]?.name)
        assertEquals("\u00c9mile", file.ledger(file.vector("B10")).parties[emile]?.name)
        val onlySettled =
            BalanceMath.ledger(emptyList(), listOf(settlement("f1", member("e1"), BillSettlementSnapshot.Party.Guest("\u00e9mile"), 100)))
        assertEquals("\u00e9mile", onlySettled.parties[emile]?.name)
        // A member's name is the newest one stamped on their bills.
        val older =
            bill(
                "b1",
                payer = "a1",
                people = listOf(participant("a1", memberKind("e1"), name = "Sammy", position = 0)),
                total = 100,
                claims = emptyList(),
                createdAt = Instant.ofEpochSecond(1_000),
            )
        val newer =
            older.copy(
                id = file.id("b2"),
                participants = listOf(older.participants[0].copy(name = "Sam")),
                createdAt = Instant.ofEpochSecond(2_000),
            )
        assertEquals("Sam", BalanceMath.ledger(listOf(newer, older), emptyList()).parties[file.key("m:e1")]?.name)
    }

    /** iOS BalanceMathTests.payAtTableBillsOweNothing. */
    @Test
    fun `pay at table bills owe nothing`() {
        val b2 = file.ledger(file.vector("B2"))
        assertTrue(b2.nets.isEmpty() && b2.transfers.isEmpty() && b2.unclaimed.isEmpty() && b2.noPayer == 0)
        // Nor without a payer (rule 1 comes first), nor what's unclaimed on it.
        val table = file.bill(file.vector("B2").bills[0])
        val payerless = table.copy(payerParticipantId = null, claims = table.claims.dropLast(1))
        val ledger = BalanceMath.ledger(listOf(payerless), emptyList())
        assertTrue(ledger.nets.isEmpty() && ledger.unclaimed.isEmpty() && ledger.noPayer == 0)
        assertTrue(ledger.isEmpty)
        // Its people are still known, for names.
        assertEquals(3, ledger.parties.size)
    }

    /** iOS BalanceMathTests.unclaimedAndPayerlessBillsAreReportedNotCounted. */
    @Test
    fun `unclaimed and payerless bills are reported not counted`() {
        val b3 = file.ledger(file.vector("B3"))
        assertTrue(b3.nets.isEmpty() && b3.noPayer == 1 && !b3.isEmpty)
        val b4 = file.ledger(file.vector("B4"))
        assertEquals(mapOf(GBP to 500L), b4.unclaimed)
        assertEquals(mapOf(GBP to mapOf(file.key("m:e1") to 500L, file.key("m:e2") to -500L)), b4.nets)
        // A payer who isn't on the bill is no payer; each such bill counts, and its unclaimed money isn't reported.
        val stranger = file.bill(file.vector("B4").bills[0]).copy(payerParticipantId = file.id("a9"))
        val none = stranger.copy(id = file.id("b9"), payerParticipantId = null)
        val ledger = BalanceMath.ledger(listOf(stranger, none), emptyList())
        assertEquals(2, ledger.noPayer)
        assertTrue(ledger.nets.isEmpty() && ledger.unclaimed.isEmpty())
    }

    /** iOS BalanceMathTests.settlementsNetAgainstDebts. */
    @Test
    fun `settlements net against debts`() {
        val b6 = file.ledger(file.vector("B6"))
        assertEquals(mapOf(GBP to listOf(Transfer(file.key("m:e3"), file.key("m:e1"), 1333))), b6.transfers)
        val b10 = file.ledger(file.vector("B10"))
        assertEquals(mapOf("EUR" to listOf(Transfer(file.key("m:e1"), file.key("g:\u00c9mile"), 1500))), b10.transfers)
        // Paying more than owed turns the debt round: Sam pays Me £20.00 of his £13.34.
        val taxi = file.vector("B1").bills.map(file::bill)
        val over = BalanceMath.ledger(taxi, listOf(settlement("f1", member("e2"), member("e1"), 2000)))
        assertEquals(mapOf(GBP to mapOf(file.key("m:e1") to 667L, file.key("m:e2") to 666L, file.key("m:e3") to -1333L)), over.nets)
        assertEquals(
            listOf(Transfer(file.key("m:e3"), file.key("m:e1"), 667), Transfer(file.key("m:e3"), file.key("m:e2"), 666)),
            over.transfers[GBP],
        )
        // Settlements in another currency net there; on personal scopes "me" is a party like any other.
        val personal =
            BalanceMath.ledger(
                emptyList(),
                listOf(
                    settlement("f1", BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Sam"), 500, currency = "EUR"),
                    settlement("f2", BillSettlementSnapshot.Party.Guest("sam"), BillSettlementSnapshot.Party.Me, 200, currency = "EUR"),
                ),
            )
        assertEquals(mapOf("EUR" to mapOf("me" to 300L, file.key("g:Sam") to -300L)), personal.nets)
    }

    /** iOS BalanceMathTests.formerMembersStayOutOfTheTransfers. */
    @Test
    fun `former members stay out of the transfers`() {
        val b8 = file.ledger(file.vector("B8"))
        assertEquals(mapOf(GBP to mapOf(file.key("m:e1") to 700L)), b8.former)
        assertEquals(mapOf(GBP to listOf(Transfer(file.key("m:e2"), file.key("m:e1"), 300))), b8.transfers)
        assertEquals(listOf(700L), b8.formerRows.map { it.amount })
        // A former member who paid: the others owe former members (negative); two former members cancel out.
        val paidByFormer =
            bill(
                "b1",
                payer = "a1",
                people =
                    listOf(
                        participant("a1", BillSnapshot.Participant.Kind.Former, position = 0),
                        participant("a2", BillSnapshot.Participant.Kind.Former, position = 1),
                        participant("a3", memberKind("e2"), position = 2),
                    ),
                total = 1000,
                claims = listOf("a2" to 360_360L, "a3" to 360_360L),
            )
        val ledger =
            BalanceMath.ledger(
                listOf(paidByFormer),
                listOf(
                    settlement("f1", member("e1"), BillSettlementSnapshot.Party.Former, 250),
                    settlement("f2", BillSettlementSnapshot.Party.Former, BillSettlementSnapshot.Party.Former, 999),
                ),
            )
        assertTrue(ledger.nets.isEmpty() && ledger.transfers.isEmpty())
        assertEquals(mapOf(GBP to mapOf(file.key("m:e2") to -500L, file.key("m:e1") to 250L)), ledger.former)
        // Nobody can settle with a former member.
        assertNull(SettleUp.party(PartyKey.FORMER, ledger.parties))
    }

    /** iOS BalanceMathTests.creditsMakeThePayerOwe. */
    @Test
    fun `credits make the payer owe`() {
        val vector = file.vector("B9")
        val bill = file.bill(vector.bills[0])
        val result = assertNotNull(bill.result)
        assertEquals(-100L, result.shares[file.id("a1")]?.total)
        val ledger = file.ledger(vector)
        assertEquals(mapOf(GBP to listOf(Transfer(file.key("m:e2"), file.key("m:e1"), 100))), ledger.transfers)
    }

    // Simplification (§2.3)

    /** iOS BalanceMathTests.simplifyVectorsMatch. */
    @Test
    fun `simplify vectors match`() {
        assertEquals((1..7).map { "S$it" }, file.simplify.map { it.name.substringBefore(' ') })
        for (vector in file.simplify) {
            val nets = file.keyed(vector.nets)
            assertEquals(vector.transfers.map(file::transfer), BalanceMath.simplify(nets), vector.name)
            vector.greedyAlone?.let { greedy ->
                assertEquals(greedy.map(file::transfer), BalanceMath.greedy(nets), vector.name)
                assertTrue(greedy.size > vector.transfers.size)
            }
        }
        assertEquals(emptyList(), BalanceMath.simplify(emptyMap()))
        assertEquals(emptyList(), BalanceMath.simplify(mapOf(file.key("m:e1") to 0L)))
    }

    /** iOS BalanceMathTests.simplifyIsMinimalOnSmallSets. */
    @Test
    fun `simplify is minimal on small sets`() {
        val property = file.property
        assertEquals(0xBA1A_0000, property.seedBase.drop(2).toLong(16))
        assertEquals(smallTrials.count(), property.trials)
        var parties = 0
        var exact = 0
        var greedy = 0
        var wins = 0
        for (trial in smallTrials) {
            val nets = generatedNets(trial).first
            assertTrue(nets.size <= BalanceMath.EXACT_LIMIT)
            val transfers = BalanceMath.simplify(nets)
            val alone = BalanceMath.greedy(nets)
            assertEquals(fewestTransfers(nets), transfers.size, "trial $trial")
            assertTrue(alone.size >= transfers.size, "trial $trial")
            parties += nets.size
            exact += transfers.size
            greedy += alone.size
            if (transfers.size < alone.size) wins += 1
        }
        // The same sets, solved the same way, as iOS and the reference.
        assertEquals(property.parties, parties)
        assertEquals(property.exactTransfers, exact)
        assertEquals(property.greedyTransfers, greedy)
        assertEquals(property.trialsWhereExactBeatsGreedy, wins)
    }

    /** iOS BalanceMathTests.simplifyPreservesEveryNet. */
    @Test
    fun `simplify preserves every net`() {
        for ((name, nets) in everyNetSet()) {
            assertEquals(nets.filterValues { it != 0L }, received(BalanceMath.simplify(nets)), name)
            assertEquals(nets.filterValues { it != 0L }, received(BalanceMath.greedy(nets)), name)
        }
    }

    /** iOS BalanceMathTests.nobodyBothPaysAndReceives. */
    @Test
    fun `nobody both pays and receives`() {
        for ((name, nets) in everyNetSet()) {
            val transfers = BalanceMath.simplify(nets)
            assertTrue(transfers.all { it.amount > 0 && it.from != it.to }, name)
            val payers = transfers.mapTo(HashSet()) { it.from }
            val payees = transfers.mapTo(HashSet()) { it.to }
            assertTrue(payers.intersect(payees).isEmpty(), name)
            // Debtors only pay, creditors only receive.
            assertTrue(payers.all { (nets[it] ?: 0L) < 0 } && payees.all { (nets[it] ?: 0L) > 0 }, name)
        }
    }

    /** iOS BalanceMathTests.atMostOneFewerTransferThanParties. */
    @Test
    fun `at most one fewer transfer than parties`() {
        for ((name, nets) in everyNetSet()) {
            val count = nets.values.count { it != 0L }
            assertTrue(BalanceMath.simplify(nets).size <= maxOf(0, count - 1), name)
            assertTrue(BalanceMath.greedy(nets).size <= maxOf(0, count - 1), name)
        }
    }

    /** iOS BalanceMathTests.aboveFifteenPartiesTheGreedyMatchRuns. */
    @Test
    fun `above fifteen parties the greedy match runs`() {
        assertEquals(15, BalanceMath.EXACT_LIMIT)
        val s5 = assertNotNull(file.simplify.firstOrNull { it.name.startsWith("S5 ") })
        val nets = file.keyed(s5.nets)
        assertEquals(17, nets.size)
        assertEquals(BalanceMath.greedy(nets).sortedWith(BalanceMath.TRANSFER_ORDER), BalanceMath.simplify(nets))
        assertEquals(12, BalanceMath.simplify(nets).size)
        // At 15 the exact path still runs: 9 transfers where the greedy match needs 12.
        val fifteen = fifteenParties()
        assertEquals(15, fifteen.size)
        assertEquals(9, BalanceMath.simplify(fifteen).size)
        assertEquals(9, fewestTransfers(fifteen))
        assertEquals(12, BalanceMath.greedy(fifteen).size)
        // At 16 it doesn't: the greedy match's 13, though 10 would do.
        val sixteen = sixteenParties()
        assertEquals(16, sixteen.size)
        assertEquals(BalanceMath.greedy(sixteen).sortedWith(BalanceMath.TRANSFER_ORDER), BalanceMath.simplify(sixteen))
        assertEquals(13, BalanceMath.simplify(sixteen).size)
        assertEquals(10, fewestTransfers(sixteen))
    }

    /** iOS BalanceMathTests.inputOrderNeverChangesTransfers. */
    @Test
    fun `input order never changes transfers`() {
        for ((name, nets) in everyNetSet()) {
            val rng = SplitMix64(0xBA1A_0D3E)
            val transfers = BalanceMath.simplify(nets)
            repeat(3) {
                // A LinkedHashMap iterates in the order it was built, so the shuffle reaches the maths.
                val shuffled = LinkedHashMap<String, Long>()
                for (key in rng.shuffled(nets.keys.sorted())) shuffled[key] = nets.getValue(key)
                assertEquals(transfers, BalanceMath.simplify(shuffled), name)
            }
        }
        // Ledgers: the bills, the settlements, and the people and claims inside each bill, in any order.
        val rng = SplitMix64(0xBA1A_0D3F)
        val everything = mutableListOf<BillSnapshot>()
        val settlements = mutableListOf<BillSettlementSnapshot>()
        for (vector in file.ledgers) {
            val bills = vector.bills.map(file::bill)
            val ledger = file.ledger(vector)
            repeat(5) {
                val shuffled =
                    rng.shuffled(bills).map { bill ->
                        bill.copy(participants = rng.shuffled(bill.participants), claims = rng.shuffled(bill.claims))
                    }
                assertEquals(ledger, BalanceMath.ledger(shuffled, rng.shuffled(vector.settlements.map(file::settlement))), vector.name)
            }
            // Distinct ids across vectors, so they can be put together.
            everything += bills.map { it.copy(id = UUID.randomUUID()) }
            settlements += vector.settlements.map(file::settlement).map { it.copy(id = UUID.randomUUID()) }
        }
        val all = BalanceMath.ledger(everything, settlements)
        repeat(5) { assertEquals(all, BalanceMath.ledger(rng.shuffled(everything), rng.shuffled(settlements))) }
    }

    /** iOS BalanceMathTests.ledgersSumToZeroPerCurrency. */
    @Test
    fun `ledgers sum to zero per currency`() {
        // M7's 1,000 generated bills (BillMathTest), each one_paid by its first participant, everyone a member whose user id
        // is their participant id; currencies GBP, EUR, JPY by trial mod 3. People's ids repeat across bills, so their debts
        // net across them.
        val currencies = listOf("GBP", "EUR", "JPY")
        val bills = mutableListOf<BillSnapshot>()
        for (trial in 0 until 1000) {
            val input = generatedBill(trial).first
            val people =
                input.participants.mapIndexed { index, id ->
                    BillSnapshot.Participant(id, BillSnapshot.Participant.Kind.Member(id.toString()), null, index)
                }
            val bill =
                BillSnapshot(
                    id = input.billId,
                    mode = BillMode.ONE_PAID,
                    payerParticipantId = input.participants.firstOrNull(),
                    currency = currencies[trial % 3],
                    service = input.service,
                    tip = input.tip,
                    tax = input.tax,
                    discount = input.discount,
                    lines = input.lines.map { BillSnapshot.Line(it.id, "Line", it.quantity, null, it.totalMinor, it.position) },
                    participants = people,
                    claims = input.claims,
                )
            bills += bill
            // One bill: the payer's net gain is Σ of the other participants' shares.
            val payer = assertNotNull(input.participants.firstOrNull())
            val result = assertNotNull(BillMath.split(input))
            val one = BalanceMath.ledger(listOf(bill), emptyList())
            assertEquals(result.owedTo(payer), one.nets[bill.currency]?.get(PartyKey.member(payer.toString())) ?: 0L, "trial $trial")
            assertEquals(maxOf(0L, result.unclaimed.total), one.unclaimed[bill.currency] ?: 0L, "trial $trial")
            for (nets in one.nets.values) assertEquals(0L, nets.values.sum(), "trial $trial")
        }
        val ledger = BalanceMath.ledger(bills, emptyList())
        assertTrue(ledger.noPayer == 0 && ledger.tooLarge == 0 && ledger.former.isEmpty())
        assertEquals(currencies.toSet(), ledger.nets.keys)
        for ((currency, nets) in ledger.nets) {
            assertEquals(0L, nets.values.sum(), currency)
            assertEquals(nets, received(ledger.transfers[currency].orEmpty()), currency)
        }
        // And in any order.
        val rng = SplitMix64(0xBA1A_5EED)
        assertEquals(ledger, BalanceMath.ledger(rng.shuffled(bills), emptyList()))
    }

    // Settle up (§2.6)

    /** iOS BalanceMathTests.largePaymentsChunkIntoRows. */
    @Test
    fun `large payments chunk into rows`() {
        for (chunk in file.chunks) {
            val rows = BalanceMath.chunks(chunk.amount)
            if (chunk.rowCount != null && chunk.each != null) {
                assertEquals(List(chunk.rowCount) { chunk.each }, rows, "${chunk.amount}")
            } else {
                assertEquals(chunk.rows, rows, "${chunk.amount}")
            }
        }
        assertNull(BalanceMath.chunks(0))
        assertNull(BalanceMath.chunks(-5))
        assertEquals(listOf(1_000_000_000L, 1L), BalanceMath.chunks(1_000_000_001))

        // S6: settling the first transfer, 1.5 × 10⁹, records two rows of one group, without paid fields.
        val s6 = assertNotNull(file.simplify.firstOrNull { it.name.startsWith("S6 ") })
        val ledger =
            BalanceLedger(
                nets = mapOf(GBP to file.keyed(s6.nets)),
                transfers =
                    mapOf(
                        GBP to BalanceMath.simplify(file.keyed(s6.nets)),
                    ),
            )
        val rows = ledger.rows(file.key("m:e1"))
        assertEquals(listOf(1_500_000_000L, 1_000_000_000L), rows.map { it.amount })
        val group = file.id("99")
        val plan = assertNotNull(SettleUp.plan(rows[0], rows[0].amount, emptyMap(), groupId = group))
        assertEquals(listOf(1_000_000_000L, 500_000_000L).map { SettlementPlan.Row(member("e2"), member("e1"), it, GBP) }, plan.rows)
        assertEquals(group, plan.groupId)
        assertNull(plan.paid)
        // The second is exactly 10⁹: one row, no group. A partial payment leaves the rest owed.
        val second = assertNotNull(SettleUp.plan(rows[1], rows[1].amount, emptyMap(), groupId = group))
        assertTrue(second.rows.map { it.amountMinor } == listOf(1_000_000_000L) && second.groupId == null)
        assertEquals(listOf(1L), SettleUp.plan(rows[1], 1, emptyMap())?.rows?.map { it.amountMinor })
        // Never more than owed, never less than 1, never past 20 rows.
        assertNull(SettleUp.plan(rows[1], rows[1].amount + 1, emptyMap()))
        assertNull(SettleUp.plan(rows[1], 0, emptyMap()))
        val huge = BalanceRow(GBP, file.key("m:e2"), file.key("m:e1"), 30_000_000_000)
        assertNull(SettleUp.plan(huge, huge.amount, emptyMap()))
        assertEquals(20, SettleUp.plan(huge, 20_000_000_000, emptyMap())?.rows?.size)
        // Guests are settled by their spelling; former members and unknown guests can't be.
        val parties = file.ledger(file.vector("B7")).parties
        val guestRow = BalanceRow(GBP, file.key("g:Sam"), file.key("m:e1"), 800)
        assertEquals(
            BillSettlementSnapshot.Party.Guest("Sam"),
            SettleUp
                .plan(guestRow, 800, parties)
                ?.rows
                ?.first()
                ?.from,
        )
        assertNull(SettleUp.plan(guestRow, 800, emptyMap()))
        assertNull(SettleUp.plan(BalanceRow(GBP, "f", file.key("m:e1"), 1), 1, parties))
        assertEquals(BillSettlementSnapshot.Party.Me, SettleUp.party("me", emptyMap()))
    }

    /** iOS BalanceMathTests.convertedPlansSettleEveryCurrency. */
    @Test
    fun `converted plans settle every currency`() {
        val table = file.table
        assertEquals(listOf("X1", "X2", "X3"), file.converted.map { it.name.substringBefore(' ') })
        for (vector in file.converted) {
            val transfers = vector.transfers.map(file::row)
            val me = file.key(vector.me)
            val other = file.key(vector.other)
            val plan = SettleUp.converted(me, other, transfers, vector.home, table)
            val parts = vector.parts
            if (parts == null) {
                assertNull(plan, vector.name)
                continue
            }
            val converted = assertNotNull(plan, vector.name)
            assertEquals(parts, converted.parts, vector.name)
            assertEquals(vector.payer?.let(file::key), converted.payer, vector.name)
            assertEquals(vector.paid, converted.paid, vector.name)
            assertEquals(vector.paidCurrency, converted.paidCurrency, vector.name)
            assertEquals(file.fx.date, converted.fxDate)
            assertEquals(transfers, converted.rows, vector.name)
            // Recorded, every row in full, in one group with the same paid fields...
            val group = file.id("77")
            val recorded = assertNotNull(SettleUp.plan(converted, emptyMap(), groupId = group))
            assertEquals(group, recorded.groupId)
            assertEquals(SettlementPlan.Paid(converted.paid, vector.home, file.fx.date), recorded.paid)
            assertEquals(transfers.size, recorded.rows.size)
            // ...so each currency's balance between them clears exactly.
            val owed = HashMap<String, HashMap<String, Long>>()
            for (row in transfers) {
                val nets = owed.getOrPut(row.currency) { HashMap() }
                nets[row.to] = (nets[row.to] ?: 0L) + row.amount
                nets[row.from] = (nets[row.from] ?: 0L) - row.amount
            }
            val paid =
                BalanceMath.ledger(
                    emptyList(),
                    recorded.rows.mapIndexed { index, row ->
                        BillSettlementSnapshot(
                            id = file.id("f$index"),
                            listId = null,
                            billId = null,
                            from = row.from,
                            to = row.to,
                            amountMinor = row.amountMinor,
                            currency = row.currency,
                            groupId = recorded.groupId,
                            paidMinor = recorded.paid?.minor,
                            paidCurrency = recorded.paid?.currency,
                            fxDate = recorded.paid?.fxDate,
                        )
                    },
                )
            for ((currency, nets) in owed) {
                for ((key, amount) in nets) assertEquals(0L, amount + (paid.nets[currency]?.get(key) ?: 0L), "${vector.name} $currency")
            }
        }

        // Offered only across two or more currencies, with every rate and the home currency's, each transfer and the net at
        // most 10⁹; other people's transfers take no part.
        val me = file.key("m:e1")
        val other = file.key("m:e2")
        val third = file.key("m:e3")

        fun row(
            from: String,
            to: String,
            amount: Long,
            currency: String,
        ): BalanceRow = BalanceRow(currency, from, to, amount)
        val one = listOf(row(me, other, 2340, GBP), row(other, third, 1000, "EUR"))
        assertNull(SettleUp.converted(me, other, one, GBP, table))
        assertNull(SettleUp.converted(me, me, one, GBP, table))
        val two = listOf(row(me, other, 2340, GBP), row(me, other, 1000, "EUR"))
        assertNull(SettleUp.converted(me, other, two, "AED", table))
        assertEquals("USD", SettleUp.converted(me, other, two, "USD", table)?.paidCurrency)
        val cap = listOf(row(me, other, 1_000_000_000, "JPY"), row(other, me, 1, GBP))
        assertEquals(999_999_998L, SettleUp.converted(me, other, cap, "JPY", table)?.paid)
        val overRow = listOf(row(me, other, 1_000_000_001, "JPY"), row(other, me, 1, GBP))
        assertNull(SettleUp.converted(me, other, overRow, "JPY", table))
        val overNet = listOf(row(me, other, 1_000_000_000, GBP), row(me, other, 1_000_000_000, "EUR"))
        assertNull(SettleUp.converted(me, other, overNet, GBP, table))
        // Currencies that cancel out: nothing to pay, both still cleared.
        val even = assertNotNull(SettleUp.converted(me, other, listOf(row(me, other, 836, GBP), row(other, me, 1000, "EUR")), GBP, table))
        assertTrue(even.paid == 0L && even.payer == other && even.rows.size == 2)
        assertEquals(mapOf(GBP to 836L, "EUR" to -1000L), even.amounts)
    }

    /** iOS BalanceMathTests.rowsOrderMeFirstThenByCurrencyAndAmount. */
    @Test
    fun `rows order me first then by currency and amount`() {
        val me = file.key("m:e1")
        val sam = file.key("m:e2")
        val alex = file.key("m:e3")
        val kim = file.key("m:e4")
        val ledger =
            BalanceLedger(
                transfers =
                    mapOf(
                        "USD" to listOf(Transfer(me, sam, 900), Transfer(alex, kim, 200), Transfer(sam, kim, 200)),
                        GBP to listOf(Transfer(alex, me, 300), Transfer(sam, me, 700), Transfer(me, alex, 50)),
                        "EUR" to listOf(Transfer(sam, alex, 500), Transfer(me, sam, 100)),
                    ),
            )
        val expected =
            listOf(
                BalanceRow("EUR", me, sam, 100),
                BalanceRow(GBP, me, alex, 50),
                BalanceRow("USD", me, sam, 900),
                BalanceRow(GBP, sam, me, 700),
                BalanceRow(GBP, alex, me, 300),
                BalanceRow("EUR", sam, alex, 500),
                BalanceRow("USD", sam, kim, 200),
                BalanceRow("USD", alex, kim, 200),
            )
        // sam (…e2) sorts before alex (…e3) by key.
        assertTrue(PartyKey.precedes(sam, alex))
        assertEquals(expected, ledger.rows(me))
        assertEquals(listOf(0, 0, 0, 1, 1, 2, 2, 2), ledger.rows(me).map { it.group(me) })
        // The same rows from someone else's phone put theirs first.
        assertEquals(listOf(kim, kim), ledger.rows(kim).take(2).map { it.to })

        // History: settled date descending (null as created), then created descending, then id ascending.
        fun paid(
            short: String,
            settled: Long?,
            created: Long?,
        ): BillSettlementSnapshot =
            settlement(short, member("e2"), member("e1"), 100)
                .copy(settledAt = settled?.let(Instant::ofEpochSecond), createdAt = created?.let(Instant::ofEpochSecond))
        val history =
            listOf(
                paid("f1", 100, 50),
                paid("f2", null, 300),
                paid("f3", 200, 10),
                paid("f4", 200, 20),
                paid("f6", 200, 20),
                paid("f5", 200, 20),
            )
        assertEquals(listOf("f2", "f4", "f5", "f6", "f3", "f1").map(file::id), BalanceMath.history(history).map { it.id })
    }

    // Pending settlements (the owner's settlement status)

    /** iOS BalanceMathTests.pendingPaymentsLeaveTheDebtAndAreReported. */
    @Test
    fun `pending payments leave the debt and are reported`() {
        // B11: Sam says he's sent Me £13.34; until Me confirms, the debt and its transfer stay.
        val b11 = file.ledger(file.vector("B11"))
        val b1 = file.ledger(file.vector("B1"))
        assertTrue(b11.nets == b1.nets && b11.transfers == b1.transfers)
        val me = file.key("m:e1")
        val sam = file.key("m:e2")
        val alex = file.key("m:e3")
        assertEquals(listOf(PendingPayment(GBP, sam, me, 1334, listOf(file.id("f3")))), b11.pending)
        assertEquals(1334L, b11.pendingAmount(sam, me, GBP))
        assertEquals(0L, b11.pendingAmount(alex, me, GBP))
        assertEquals(0L, b11.pendingAmount(sam, me, "EUR"))
        assertFalse(b11.isEmpty)
        // B13: pending rows add up per pair and currency, with their ids; one to a guest (who has no account to confirm with)
        // is confirmed and nets.
        val b13 = file.ledger(file.vector("B13"))
        assertEquals(listOf(listOf(file.id("f6")), listOf(file.id("f4"), file.id("f5"))), b13.pending.map { it.settlementIds })
        assertEquals(1000L, b13.pendingAmount(sam, me, GBP))
        assertEquals(-500L, b13.nets["EUR"]?.get(file.key("g:\u00c9mile")))
        // Their parties are still known, for the names.
        val onlyPending = BalanceMath.ledger(emptyList(), file.vector("B11").settlements.map(file::settlement))
        assertTrue(onlyPending.parties.size == 2 && onlyPending.nets.isEmpty() && !onlyPending.isEmpty)
        // A pending payment to a former member, or to "me" on a personal scope, can't wait for anyone either.
        val personal =
            BalanceMath.ledger(
                emptyList(),
                listOf(
                    settlement("f1", BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 500)
                        .copy(status = BillSettlementStatus.PENDING),
                    settlement("f2", member("e1"), BillSettlementSnapshot.Party.Former, 200).copy(status = BillSettlementStatus.PENDING),
                ),
            )
        assertTrue(personal.pending.isEmpty())
        assertEquals(mapOf(GBP to mapOf("me" to -500L, file.key("g:Sam") to 500L)), personal.nets)
        assertEquals(mapOf(GBP to mapOf(file.key("m:e1") to 200L)), personal.former)
        // Stored statuses: none (an M7 row) is confirmed, an unknown one never nets.
        assertEquals(BillSettlementStatus.CONFIRMED, BillSettlementStatus.fromRaw(null))
        assertEquals(BillSettlementStatus.CONFIRMED, BillSettlementStatus.fromRaw("confirmed"))
        assertEquals(BillSettlementStatus.PENDING, BillSettlementStatus.fromRaw("pending"))
        assertEquals(BillSettlementStatus.PENDING, BillSettlementStatus.fromRaw("disputed"))
        assertEquals(listOf("pending", "confirmed"), BillSettlementStatus.entries.map { it.raw })
        assertEquals(
            BillSettlementStatus.CONFIRMED,
            settlement("f1", BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Sam"), 1).status,
        )
    }

    /** iOS BalanceMathTests.confirmedPaymentsSettleTheDebt. */
    @Test
    fun `confirmed payments settle the debt`() {
        // B12: the same payment, confirmed, settles (as B6, whose M7-shaped row has no status).
        val b12 = file.ledger(file.vector("B12"))
        assertTrue(b12.pending.isEmpty())
        val b6 = file.ledger(file.vector("B6"))
        assertTrue(b12.nets == b6.nets && b12.transfers == b6.transfers)
        // Confirming a pending row moves it from the summary into the nets.
        val rows =
            file
                .vector("B11")
                .settlements
                .map(file::settlement)
                .toMutableList()
        val bills = file.vector("B11").bills.map(file::bill)
        rows[0] = rows[0].copy(status = BillSettlementStatus.CONFIRMED)
        val confirmed = BalanceMath.ledger(bills, rows)
        assertTrue(confirmed.nets == b12.nets && confirmed.transfers == b12.transfers && confirmed.pending.isEmpty())
    }

    /** iOS BalanceMathTests.declinedPendingPaymentsDisappear. */
    @Test
    fun `declined pending payments disappear`() {
        // Declined or cancelled, the pending row is deleted: a tombstone, out of the snapshots. Nothing of it stays.
        val bills = file.vector("B11").bills.map(file::bill)
        assertEquals(file.ledger(file.vector("B1")), BalanceMath.ledger(bills, emptyList()))
        val b13 = file.vector("B13")
        val kept = b13.settlements.map(file::settlement).filter { it.id != file.id("f4") }
        val declined = BalanceMath.ledger(b13.bills.map(file::bill), kept)
        assertEquals(600L, declined.pendingAmount(file.key("m:e2"), file.key("m:e1"), GBP))
        assertEquals(listOf(file.id("f5")), declined.pending.firstOrNull { it.currency == GBP }?.settlementIds)
        assertEquals(file.ledger(b13).nets, declined.nets)
    }

    /** iOS BalanceMathTests.paymentsWaitForAMemberRecipientToConfirm. */
    @Test
    fun `payments wait for a member recipient to confirm`() {
        val me = file.key("m:e1")
        val sam = file.key("m:e2")
        val parties = file.ledger(file.vector("B7")).parties
        // I pay Sam: pending until Sam confirms. Sam pays me and I record it: confirmed. The owner records Sam paying me:
        // pending, for me to confirm. On a personal scope (no recorder) or to a guest: confirmed.
        val toSam = BalanceRow(GBP, me, sam, 2340)
        assertEquals(BillSettlementStatus.PENDING, SettleUp.plan(toSam, 2340, emptyMap(), recorder = me)?.status)
        val toMe = BalanceRow(GBP, sam, me, 2340)
        assertEquals(BillSettlementStatus.CONFIRMED, SettleUp.plan(toMe, 2340, emptyMap(), recorder = me)?.status)
        assertEquals(BillSettlementStatus.PENDING, SettleUp.plan(toMe, 2340, emptyMap(), recorder = file.key("m:e9"))?.status)
        assertEquals(BillSettlementStatus.CONFIRMED, SettleUp.plan(toSam, 2340, emptyMap())?.status)
        val toGuest = BalanceRow(GBP, me, file.key("g:Sam"), 800)
        assertEquals(BillSettlementStatus.CONFIRMED, SettleUp.plan(toGuest, 800, parties, recorder = me)?.status)
        assertEquals(BillSettlementStatus.CONFIRMED, SettleUp.plan(BalanceRow(GBP, "me", file.key("g:Sam"), 800), 800, parties)?.status)
        // Chunked rows share the status.
        val large = BalanceRow(GBP, me, sam, 2_500_000_000)
        val chunked = assertNotNull(SettleUp.plan(large, large.amount, emptyMap(), recorder = me))
        assertTrue(chunked.rows.size == 3 && chunked.status == BillSettlementStatus.PENDING)
        // A converted group is pending whenever the other person is a member, whichever way the net goes (X1 has me paying,
        // X2 Sam), and confirmed only for a guest or a former member counterpart (M8 §2.6, §3.5.1).
        for (vector in file.converted.take(2)) {
            val plan =
                assertNotNull(
                    SettleUp.converted(
                        file.key(vector.me),
                        file.key(vector.other),
                        vector.transfers.map(file::row),
                        vector.home,
                        file.table,
                    ),
                )
            assertEquals(BillSettlementStatus.PENDING, SettleUp.plan(plan, emptyMap(), recorder = me)?.status, vector.name)
            assertEquals(
                BillSettlementStatus.CONFIRMED,
                SettleUp.plan(plan, emptyMap(), recorder = file.key(vector.other))?.status,
                vector.name,
            )
            assertEquals(BillSettlementStatus.CONFIRMED, SettleUp.plan(plan, emptyMap())?.status, vector.name)
            for (counterpart in listOf(PartyKey.guest("Sam"), PartyKey.FORMER)) {
                val toOther = plan.copy(other = counterpart)
                assertEquals(
                    BillSettlementStatus.CONFIRMED,
                    SettleUp.plan(toOther, emptyMap(), recorder = me)?.status,
                    "${vector.name} $counterpart",
                )
            }
        }
        // Recorded as planned, a pending payment leaves the debt; confirmed, it clears it.
        val bills = file.vector("B1").bills.map(file::bill)
        val plan = assertNotNull(SettleUp.plan(BalanceRow(GBP, sam, me, 1334), 1334, emptyMap(), recorder = file.key("m:e3")))
        val row =
            BillSettlementSnapshot(
                id = file.id("f9"),
                listId = null,
                billId = null,
                from = plan.rows[0].from,
                to = plan.rows[0].to,
                amountMinor = plan.rows[0].amountMinor,
                currency = GBP,
                status = plan.status,
            )
        assertEquals(file.ledger(file.vector("B1")).nets, BalanceMath.ledger(bills, listOf(row)).nets)
        assertEquals(
            file.ledger(file.vector("B6")).nets,
            BalanceMath.ledger(bills, listOf(row.copy(status = BillSettlementStatus.CONFIRMED))).nets,
        )
    }

    /** iOS BalanceMathTests.billsPastTheGrossCapAreTooLarge. */
    @Test
    fun `bills past the gross cap are too large`() {
        val limit = BillMath.MAX_MINOR
        val me = participant("a1", memberKind("e1"), position = 0)
        val sam = participant("a2", memberKind("e2"), position = 1)
        val atCap =
            bill("b1", payer = "a1", people = listOf(me, sam), total = 600_000_000, claims = listOf("a2" to BillMath.PARTS_PER_UNIT))
                .copy(
                    service = BillMath.Extra(200_000_000, BillSplit.PRO_RATA),
                    tip = BillMath.Extra(100_000_000, BillSplit.PRO_RATA),
                    tax = BillMath.Extra(100_000_000, BillSplit.PRO_RATA),
                    // The discount isn't part of the gross total.
                    discount = BillMath.Extra(600_000_000, BillSplit.PRO_RATA),
                )
        assertEquals(emptyList(), atCap.problems)
        assertEquals(
            limit - 600_000_000,
            atCap.result
                ?.shares
                ?.get(sam.id)
                ?.total,
        )
        // Every one-bill debt at the cap fits one settlement row.
        val noDiscount = atCap.copy(discount = BillMath.Extra.ZERO)
        val debt =
            assertNotNull(
                noDiscount.result
                    ?.shares
                    ?.get(sam.id)
                    ?.total,
            )
        assertTrue(debt == limit && BalanceMath.chunks(debt) == listOf(debt))
        for (over in listOf(
            atCap.copy(service = atCap.service.copy(amountMinor = atCap.service.amountMinor + 1)),
            atCap.copy(tip = atCap.tip.copy(amountMinor = atCap.tip.amountMinor + 1)),
            atCap.copy(tax = atCap.tax.copy(amountMinor = atCap.tax.amountMinor + 1)),
        )) {
            assertEquals(listOf(BillMath.Problem.TooLarge), over.problems)
            assertNull(over.result)
            // Not counted, and reported; but rules 1 and 2 come first.
            val ledger = BalanceMath.ledger(listOf(over), emptyList())
            assertTrue(ledger.tooLarge == 1 && ledger.nets.isEmpty() && ledger.unclaimed.isEmpty() && ledger.noPayer == 0)
            assertEquals(0, BalanceMath.ledger(listOf(over.copy(mode = BillMode.PAY_AT_TABLE)), emptyList()).tooLarge)
            val noPayer = BalanceMath.ledger(listOf(over.copy(payerParticipantId = null)), emptyList())
            assertTrue(noPayer.noPayer == 1 && noPayer.tooLarge == 0)
        }
        val lines = atCap.copy(lines = listOf(atCap.lines[0].copy(totalMinor = atCap.lines[0].totalMinor + 1)))
        assertEquals(listOf(BillMath.Problem.TooLarge), lines.problems)
    }

    // Stored values and sentences

    /** iOS BalanceMathTests.expenseAndRecurringBillSourcesReadBack. */
    @Test
    fun `expense and recurring bill sources read back`() {
        assertEquals(BillSource.EXPENSE, BillSource.fromRaw("expense"))
        assertEquals(BillSource.RECURRING, BillSource.fromRaw("recurring"))
        assertEquals(BillSource.SCAN, BillSource.fromRaw("scan"))
        assertEquals(BillSource.MANUAL, BillSource.fromRaw("email"))
        assertEquals(listOf("scan", "manual", "expense", "recurring"), BillSource.entries.map { it.raw })
        // A settlement's group fields default to none.
        val row = settlement("f1", BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Sam"), 100)
        assertTrue(row.groupId == null && row.paidMinor == null && row.paidCurrency == null && row.fxDate == null)
    }

    /** iOS BalanceMathTests.balanceSentencesNameEveryone. */
    @Test
    fun `balance sentences name everyone`() {
        val gb = Locale.forLanguageTag("en-GB")
        val ledger = file.ledger(file.vector("B5"))
        val names =
            BalanceNames(
                myKey = file.key("m:e1"),
                members = mapOf(file.userId("e2").uppercase() to "Sam"),
                onList = setOf(file.userId("e1"), file.userId("e2")),
            )
        assertEquals(listOf("You owe €10.00", "You're owed £10.00"), BalanceText.summary(ledger, names, gb))
        val rows = ledger.rows(names.myKey)
        assertEquals(
            listOf("You owe Sam €10.00", "Sam owes you £10.00", "Member owes Sam €10.00"),
            rows.map { BalanceText.row(it, names, ledger, gb) },
        )
        assertTrue(names.hasLeft(file.key("m:e3")) && !names.hasLeft(file.key("m:e2")) && !names.hasLeft(names.myKey))
        assertEquals("balances-transfer-Sam-You-GBP", BalanceText.identifier("balances-transfer", rows[1], names, ledger))
        assertEquals("Member owes Sam €10.00, about £8.36, Left the list", BalanceText.rowLabel(rows[2], names, ledger, 836, GBP, gb))
        // The converted total of my position: £10.00 owed, €10.00 owing (≈ £8.36).
        assertEquals("In total you're owed ≈ £1.64", BalanceText.total(ledger, names, GBP, file.table, gb))
        assertNull(BalanceText.total(ledger, names, "AED", file.table, gb))
        assertNull(BalanceText.total(ledger, names, GBP, null, gb))
        // No total while one of my currencies has no rate (it would leave that one out), nor for one currency.
        val me = names.myKey
        val sam = file.key("m:e2")
        val withDirhams = BalanceLedger(nets = mapOf(GBP to mapOf(me to 1000L, sam to -1000L), "AED" to mapOf(me to -500L, sam to 500L)))
        assertNull(BalanceText.total(withDirhams, names, GBP, file.table, gb))
        val poundsOnly = BalanceLedger(nets = mapOf(GBP to mapOf(me to 1000L, sam to -1000L)))
        assertNull(BalanceText.total(poundsOnly, names, GBP, file.table, gb))
        val even = BalanceLedger(nets = mapOf(GBP to mapOf(me to 836L, sam to -836L), "EUR" to mapOf(me to -1000L, sam to 1000L)))
        assertEquals("In total you're even", BalanceText.total(even, names, GBP, file.table, gb))
        val owing = BalanceLedger(nets = mapOf(GBP to mapOf(me to 100L, sam to -100L), "EUR" to mapOf(me to -1000L, sam to 1000L)))
        assertEquals("In total you owe ≈ £7.36", BalanceText.total(owing, names, GBP, file.table, gb))
        assertEquals(listOf("You're all settled up"), BalanceText.summary(BalanceLedger(), names, gb))
        // Former members, notes, payments.
        val b8 = file.ledger(file.vector("B8"))
        assertEquals(
            listOf("Former members owe you £7.00"),
            b8.formerRows.map { BalanceText.former(it.key, it.amount, it.currency, names, b8, gb) },
        )
        assertEquals("Sam owes former members £3.00", BalanceText.former(file.key("m:e2"), -300, GBP, names, b8, gb))
        val b4 = file.ledger(file.vector("B4"))
        assertEquals(listOf("£5.00 still unclaimed isn't counted."), BalanceText.notes(b4, gb))
        assertEquals("One bill has no payer, so it isn't counted.", BalanceText.noPayer(1))
        assertEquals("3 bills have no payer, so they aren't counted.", BalanceText.noPayer(3))
        assertNull(BalanceText.noPayer(0))
        var together = settlement("f1", member("e1"), member("e2"), 2340)
        assertEquals("You paid Sam £23.40", BalanceText.payment(together, names, ledger, gb))
        assertNull(BalanceText.settledTogether(together, gb))
        together = together.copy(groupId = file.id("77"), paidMinor = 2799, paidCurrency = GBP, fxDate = "2026-11-12")
        assertEquals("Settled together as £27.99", BalanceText.settledTogether(together, gb))
        val toMe = settlement("f2", member("e2"), member("e1"), 500)
        assertEquals("Sam paid you £5.00", BalanceText.payment(toMe, names, ledger, gb))
        assertEquals("Rates from the European Central Bank, 12 Nov 2026", BalanceText.rates(file.table, gb))
        assertEquals("No exchange rate for AED, KWD.", BalanceText.noRate(listOf("KWD", "AED")))
        // The Settle Up sheet.
        assertEquals("You owe Sam", BalanceText.settleTitle(names.myKey, file.key("m:e2"), names, ledger))
        assertEquals("Member owes Sam", BalanceText.settleTitle(file.key("m:e3"), file.key("m:e2"), names, ledger))
        val x1 = file.converted[0]
        val plan = assertNotNull(SettleUp.converted(file.key(x1.me), file.key(x1.other), x1.transfers.map(file::row), x1.home, file.table))
        assertEquals("€10.00 ≈ £8.36", BalanceText.part(plan, "EUR", gb))
        assertEquals("−US\$5.00 ≈ −£3.77", BalanceText.part(plan, "USD", gb))
        assertEquals("Total £27.99", BalanceText.planTotal(plan, gb))
        assertEquals("Settle Everything in GBP", BalanceText.convertToggle(GBP))
        assertEquals("Enter an amount up to £23.40.", BalanceText.amountLimit(2340, GBP, gb))
        // A payment waiting for its recipient (B13: Me sent Sam €10.00).
        val b13 = file.ledger(file.vector("B13"))
        assertEquals(listOf("€10.00 sent, waiting for Sam to confirm", null), b13.pending.map { BalanceText.pending(it, names, b13, gb) })
    }
}

/** Android's own: the orders and helpers iOS gets from Swift's String and Int64, pinned so the JDK and ART agree. */
class BalanceOrderTest {
    @Test
    fun `keys order by their UTF-8 bytes`() {
        // UTF-16 puts U+FF5E (one unit) after U+1F600 (a surrogate pair); UTF-8 and the code points put it before.
        assertTrue(PartyKey.precedes("\uFF5E", "\uD83D\uDE00"))
        assertFalse(PartyKey.precedes("\uD83D\uDE00", "\uFF5E"))
        assertTrue("\uFF5E" > "\uD83D\uDE00")
        assertTrue(PartyKey.precedes("m:a", "m:b") && PartyKey.precedes("m", "m:") && !PartyKey.precedes("me", "me"))
        assertEquals(listOf("f", "g:00", "m:0", "me"), listOf("me", "m:0", "g:00", "f").sortedWith(PartyKey.ORDER))
    }

    @Test
    fun `guest keys lowercase each scalar as Swift does`() {
        // Swift lowercases a final capital sigma to σ; Kotlin's String.lowercase() would give ς.
        assertEquals("οδοσ", PartyKey.guestNorm("ΟΔΟΣ"))
        assertEquals(PartyKey.guest("οδοσ"), PartyKey.guest("ΟΔΟΣ"))
        assertNotEquals(PartyKey.guest("οδος"), PartyKey.guest("ΟΔΟΣ"))
        // İ becomes i and a combining dot, as on iOS.
        assertEquals("i\u0307", PartyKey.guestNorm("\u0130"))
    }

    @Test
    fun `pending payments to the same pair add up in record order`() {
        val file = BalanceVectorFile.shared
        val sam = BillSettlementSnapshot.Party.Member(file.userId("e2"))
        val me = BillSettlementSnapshot.Party.Member(file.userId("e1"))
        val rows =
            listOf("f9", "f1", "f5").mapIndexed { index, short ->
                BillSettlementSnapshot(
                    file.id(short),
                    null,
                    null,
                    sam,
                    me,
                    100L * (index + 1),
                    "GBP",
                    createdAt = Instant.ofEpochSecond(1_000L - index),
                    status = BillSettlementStatus.PENDING,
                )
            }
        val ledger = BalanceMath.ledger(emptyList(), rows)
        assertEquals(
            listOf(PendingPayment("GBP", file.key("m:e2"), file.key("m:e1"), 600, listOf("f1", "f5", "f9").map(file::id))),
            ledger.pending,
        )
        assertTrue(ledger.nets.isEmpty())
    }

    @Test
    fun `a bill's people are read by position and once each`() {
        // iOS's `uniquePeople` (UtilitiesBalances.swift:299-305): by position then id, each id once. Two guests "Sam" and "sam"
        // on one bill are one party, spelled as the first by position, however the rows arrive.
        val file = BalanceVectorFile.shared
        val sam = BillSnapshot.Participant(file.id("a1"), BillSnapshot.Participant.Kind.Guest, "Sam", 0)
        val lower = BillSnapshot.Participant(file.id("a2"), BillSnapshot.Participant.Kind.Guest, "sam", 1)
        val me = BillSnapshot.Participant(file.id("a3"), BillSnapshot.Participant.Kind.Member(file.userId("e1")), null, 2)
        val bill =
            BillSnapshot(
                id = file.id("b1"),
                payerParticipantId = me.id,
                lines = listOf(BillSnapshot.Line(file.id("c1"), "Line", 1, null, 1000, 0)),
                participants = listOf(me, lower, sam),
                claims = listOf(BillMath.Claim(file.id("c1"), sam.id, 360_360), BillMath.Claim(file.id("c1"), me.id, 360_360)),
            )
        val ledger = BalanceMath.ledger(listOf(bill), emptyList())
        assertEquals("Sam", ledger.parties[file.key("g:Sam")]?.name)
        assertEquals(mapOf("GBP" to mapOf(file.key("g:Sam") to -500L, file.key("m:e1") to 500L)), ledger.nets)
        // The same place listed twice owes once.
        val twice = BalanceMath.ledger(listOf(bill.copy(participants = listOf(me, sam, sam))), emptyList())
        assertEquals(ledger.nets, twice.nets)
        // Nobody reads "Left the list" while who's on it is unknown.
        assertFalse(BalanceNames(file.key("m:e1")).hasLeft(file.key("m:e2")))
    }

    @Test
    fun `a guest with an empty name is a former member`() {
        // iOS's `$0.isEmpty ? nil : guest($0)` (UtilitiesBalances.swift:44, :54): only a name makes a guest key.
        val file = BalanceVectorFile.shared
        assertEquals("f", PartyKey.of(BillSnapshot.Participant(file.id("a1"), BillSnapshot.Participant.Kind.Guest, "", 0)))
        assertEquals("f", PartyKey.of(BillSettlementSnapshot.Party.Guest("")))
    }
}
