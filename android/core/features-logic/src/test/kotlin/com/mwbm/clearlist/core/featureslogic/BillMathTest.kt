package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val U: Long = BillMath.PARTS_PER_UNIT
private const val PREFIX = "00000000-0000-4000-8000-"

/** [PREFIX] + [short] left-padded with 0 to 12 hex digits. */
private fun billId(short: String): UUID = UUID.fromString(PREFIX + short.padStart(12, '0'))

private fun hexId(value: Long): UUID = billId(value.toString(16))

/** SplitMix64, written identically in iOS's BillMathTests (BillMathTests.swift). BalanceMathTest (M8) uses it too. */
internal class SplitMix64(
    private var state: Long,
) {
    fun next(): Long {
        state += GOLDEN
        var z = state
        z = (z xor (z ushr 30)) * MIX_1
        z = (z xor (z ushr 27)) * MIX_2
        return z xor (z ushr 31)
    }

    /** (next() >>> 1) mod n. */
    fun r(n: Long): Long = (next() ushr 1) % n

    /** Fisher–Yates from the end, j = r(i + 1). */
    fun <T> shuffled(items: List<T>): List<T> {
        val shuffled = items.toMutableList()
        for (index in shuffled.indices.reversed()) {
            if (index == 0) break
            val other = r(index + 1L).toInt()
            shuffled[index] = shuffled[other].also { shuffled[other] = shuffled[index] }
        }
        return shuffled
    }

    private companion object {
        val GOLDEN: Long = 0x9E37_79B9_7F4A_7C15uL.toLong()
        val MIX_1: Long = 0xBF58_476D_1CE4_E5B9uL.toLong()
        val MIX_2: Long = 0x94D0_49BB_1331_11EBuL.toLong()
    }
}

/**
 * Trial [trial]'s bill and the generator after it, as iOS's `generatedBill`: seed 0x5EED + trial; the bill id is the trial
 * in 12 hex digits; people, then lines, take ids from 0x100000. Each choice reads r once, in the order written, and a value
 * r(n) inside a choice is read only when that choice is taken. BalanceMathTest's `ledgers sum to zero per currency` (M8
 * §2.13) reads the same 1,000 bills.
 */
internal fun generatedBill(trial: Int): Pair<BillMath.Input, SplitMix64> {
    val rng = SplitMix64(0x5EED + trial.toLong())
    var counter = 0x100000L

    fun nextId(): UUID = hexId(counter++)
    val people = (0 until 1 + rng.r(8)).map { nextId() }
    val lines =
        (0 until 1 + rng.r(8)).map {
            val id = nextId()
            val quantity = listOf<Long>(1, 1, 1, 2, 3, 4, 6)[rng.r(7).toInt()]
            val total =
                when (val choice = rng.r(6)) {
                    in 0L..3L -> listOf<Long>(0, 1, 2, 99)[choice.toInt()]
                    4L -> 1 + rng.r(20000)
                    else -> 1 + rng.r(20_000_000)
                }
            BillMath.Line(id, rng.r(4).toInt(), quantity, total)
        }
    val claims = mutableListOf<BillMath.Claim>()
    for (line in lines) {
        var left = line.quantity * U
        for (person in people) {
            if (rng.r(2) != 0L) continue
            val choice = rng.r(6)
            val parts = minOf(if (choice < 5) listOf(U, U / 2, U / 3, U / 7, U / 16)[choice.toInt()] else 1 + rng.r(U), left)
            if (parts > 0) {
                claims += BillMath.Claim(line.id, person, parts)
                left -= parts
            }
        }
    }

    fun extra(): BillMath.Extra {
        if (rng.r(2) != 0L) return BillMath.Extra.ZERO
        val amount = rng.r(5001)
        return BillMath.Extra(amount, listOf(BillSplit.PRO_RATA, BillSplit.EQUAL)[rng.r(2).toInt()])
    }
    val service = extra()
    val tip = extra()
    val tax = extra()
    val sum = lines.sumOf { it.totalMinor }
    val discount = if (rng.r(2) == 0L && sum > 0) BillMath.Extra(rng.r(sum + 1), BillSplit.PRO_RATA) else BillMath.Extra.ZERO
    return BillMath.Input(hexId(trial.toLong()), people, lines, claims, service, tip, tax, discount) to rng
}

private val trials = 0 until 1000

private fun claimOf(
    line: UUID,
    participant: UUID,
    parts: Long,
): BillMath.Claim = BillMath.Claim(line, participant, parts)

private fun markOf(
    line: UUID,
    participant: UUID,
): BillMath.LinePerson = BillMath.LinePerson(line, participant)

private fun split(input: BillMath.Input): BillMath.Result = assertNotNull(BillMath.split(input), "too large: $input")

/** Every bucket's share: the participants', then the unclaimed one. */
private fun buckets(
    result: BillMath.Result,
    input: BillMath.Input,
): List<BillMath.Share> = input.participants.map { result.shares[it] ?: BillMath.Share() } + result.unclaimed

/** BillVectors.json ([BillVectors.JSON]), read as iOS's `BillVectors` decodes it. */
private class BillVectorFile(
    val root: JsonObject,
) {
    private val prefix = root.string("idPrefix")

    fun id(short: String): UUID = UUID.fromString(prefix + short.padStart(12, '0'))

    fun input(
        bill: String,
        participants: JsonArray,
        lines: JsonArray,
        claims: JsonArray,
        extras: JsonObject = JsonObject(emptyMap()),
    ): BillMath.Input {
        fun extra(name: String): BillMath.Extra =
            extras[name]?.jsonObject?.let { BillMath.Extra(it.long("amount"), BillSplit.fromRaw(it.string("split"))) }
                ?: BillMath.Extra.ZERO
        return BillMath.Input(
            billId = id(bill),
            participants = participants.map { id(it.jsonPrimitive.content) },
            lines =
                lines.map { it.jsonObject }.map {
                    BillMath.Line(id(it.string("id")), it.int("position"), it.long("quantity"), it.long("total"))
                },
            claims = claims.map { claim(it.jsonObject) },
            service = extra("service"),
            tip = extra("tip"),
            tax = extra("tax"),
            discount = extra("discount"),
        )
    }

    fun input(vector: JsonObject): BillMath.Input =
        input(
            vector.string("bill"),
            vector.array("participants"),
            vector.array("lines"),
            vector.array("claims"),
            vector.getValue("extras").jsonObject,
        )

    fun claim(
        claim: JsonObject,
        line: String? = null,
    ): BillMath.Claim {
        val lineId = id(claim["line"]?.jsonPrimitive?.content ?: line.orEmpty())
        return BillMath.Claim(lineId, id(claim.string("participant")), claim.long("parts"))
    }

    fun share(share: JsonObject): BillMath.Share =
        BillMath.Share(
            share.long("items"),
            share.long("service"),
            share.long("tip"),
            share.long("tax"),
            share.long("discount"),
            share
                .getValue("lines")
                .jsonObject.entries
                .associate { (line, amount) -> id(line) to amount.jsonPrimitive.long },
        )

    fun result(expected: JsonObject): BillMath.Result =
        BillMath.Result(
            expected
                .getValue("shares")
                .jsonObject.entries
                .associate { (person, share) -> id(person) to share(share.jsonObject) },
            share(expected.getValue("unclaimed").jsonObject),
            expected.long("total"),
        )

    val vectors: List<JsonObject> get() = root.array("vectors").map { it.jsonObject }

    /** Split the Rest Evenly with "I didn't have any" marks (M9d §2.3): `splitRest`, V16-V19 in the design's names. */
    val splitRest: List<JsonObject> get() = root.array("splitRest").map { it.jsonObject }
}

// `JsonObject.string` is TripTimeTest's (the same reading): two declarations of it in one package don't compile.

private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long

private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

private fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray

private fun JsonObject.objects(key: String): List<JsonObject> = array(key).map { it.jsonObject }

/**
 * Ports of iOS BillMathTests (ClearlistTests/BillMathTests.swift): the shared vectors in iOS's BillVectors.json
 * ([BillVectors]), and the property tests over the same 1,000 SplitMix64 bills, whose checksums and fairness counts the
 * file pins to the bit. Runs on ART too, through :compat:device, which proves MessageDigest, the unsigned compare and the
 * Long arithmetic there.
 */
class BillMathTest {
    private val file = BillVectorFile(Json.parseToJsonElement(BillVectors.JSON).jsonObject)
    private val b1 = file.id("b1")

    // Shared vectors (§2.7)

    /** iOS BillMathTests.sharedVectorsSplitExactly. */
    @Test
    fun `shared vectors split exactly`() {
        assertEquals(BillMath.PARTS_PER_UNIT, file.root.long("partsPerUnit"))
        assertEquals((1..17).map { "V$it" }, file.vectors.map { it.string("name") })
        for (vector in file.vectors) {
            val name = vector.string("name")
            var input = file.input(vector)
            vector["splitTheRestEvenly"]?.jsonArray?.let { after ->
                val changes = BillMath.splitTheRestEvenly(input)
                assertEquals(after.map { file.claim(it.jsonObject) }, changes, name)
                input = input.applying(changes)
            }
            if (name in pastTheGrossCap) {
                expectPastTheGrossCap(input, name)
                continue
            }
            val expected = vector.getValue("expected").jsonObject
            assertEquals(emptyList(), BillMath.problems(input), name)
            val result = assertNotNull(BillMath.split(input), name)
            assertEquals(file.result(expected), result, name)
            assertEquals(expected.long("claimed"), result.claimed, name)
            assertEquals(expected.long("total"), BillMath.billTotal(input), name)
            for ((person, share) in expected.getValue("shares").jsonObject) {
                assertEquals(share.jsonObject.long("total"), result.shares[file.id(person)]?.total, "$name $person")
            }
            val currency = vector.string("currency")
            for ((person, cash) in expected["cash"]?.jsonObject.orEmpty()) {
                val step = BillMath.cashStep(currency, exponent(currency))
                assertEquals(cash.jsonPrimitive.long, BillMath.cash(result.shares[file.id(person)]?.total ?: 0, step), "$name $person")
            }
        }
    }

    /**
     * M7's two "largest amounts" vectors: lines of 1,000,000,000 and every extra at 1,000,000,000, a gross total of 4 × 10⁹.
     * M8 §2.9 caps a bill's gross total (Σ lines + service + tip + tax) at 10⁹, so they're now too large to split, and their
     * expected splits can't be reached; the vectors stay in the shared file unchanged (iOS BillMathTests.swift:265-269).
     */
    private val pastTheGrossCap = setOf("V16", "V17")

    /**
     * The vector is refused as too large, and the same bill with its extras cut to fit the cap (the lines already reach it;
     * the discount stays at 10⁹) still splits at the largest amounts, every bucket adding up (iOS `expectPastTheGrossCap`).
     */
    private fun expectPastTheGrossCap(
        input: BillMath.Input,
        name: String,
    ) {
        val gross = input.lines.sumOf { it.totalMinor } + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor
        assertTrue(gross > BillMath.MAX_MINOR, name)
        assertEquals(listOf(BillMath.Problem.TooLarge), BillMath.problems(input), name)
        assertNull(BillMath.split(input), name)
        assertNull(BillMath.billTotal(input), name)
        val capped = input.copy(service = BillMath.Extra.ZERO, tip = BillMath.Extra.ZERO, tax = BillMath.Extra.ZERO)
        val itemsSum = capped.lines.sumOf { it.totalMinor }
        assertEquals(BillMath.MAX_MINOR, itemsSum, name)
        assertEquals(emptyList(), BillMath.problems(capped), name)
        val result = assertNotNull(BillMath.split(capped), name)
        val all = buckets(result, capped)
        assertEquals(BillMath.billTotal(capped), all.sumOf { it.total }, name)
        for (line in capped.lines) assertEquals(line.totalMinor, all.sumOf { it.lines[line.id] ?: 0L }, name)
        assertEquals(minOf(capped.discount.amountMinor, itemsSum), all.sumOf { it.discount }, name)
    }

    /** The ISO exponent of the vectors' currencies, from the file (core/common's `MinorUnits` comes with M1). */
    private fun exponent(code: String): Int =
        file.root
            .objects("cashSteps")
            .first { it.string("code") == code }
            .int("exponent")

    /** iOS BillMathTests.tieRanksMatchSHA256. */
    @Test
    fun `tie ranks match SHA-256`() {
        val ranks = file.root.getValue("ranks").jsonObject
        for (person in listOf("a1", "a2", "a3", "a4")) {
            assertEquals(ranks.string(person), java.lang.Long.toUnsignedString(BillMath.rank(b1, file.id(person))))
        }
        // A = 17478095568315608512 > Long.MAX_VALUE: the rank is unsigned.
        assertTrue(BillMath.rank(b1, file.id("a1")) < 0)
        assertEquals(listOf("a4", "a2", "a3", "a1").map(file::id), BillMath.rankOrder(listOf("a1", "a2", "a3", "a4").map(file::id), b1))
        val order = file.root.getValue("rankOrder").jsonObject
        val seven = (1..7).map { file.id("d$it") }
        assertEquals(
            order.array("order").map { file.id(it.jsonPrimitive.content) },
            BillMath.rankOrder(seven.reversed(), file.id(order.string("bill"))),
        )
    }

    // Properties (§2.8)

    /** iOS BillMathTests.everyBucketSumsToTheBillTotal. */
    @Test
    fun `every bucket sums to the bill total`() {
        val generator = file.root.getValue("generator").jsonObject
        val rng = SplitMix64(generator.long("seed"))
        val firstOutputs = List(3) { java.lang.Long.toUnsignedString(rng.next()) }
        assertEquals(generator.array("firstOutputs").map { it.jsonPrimitive.content }, firstOutputs)
        var lines = 0
        var claims = 0
        var totals = 0L
        var unclaimed = 0L
        var weighted = 0L
        for (trial in trials) {
            val input = generatedBill(trial).first
            val result = split(input)
            val all = buckets(result, input)
            assertEquals(BillMath.billTotal(input), all.sumOf { it.total }, "trial $trial")
            for (line in input.lines) assertEquals(line.totalMinor, all.sumOf { it.lines[line.id] ?: 0L }, "trial $trial")
            val itemsSum = input.lines.sumOf { it.totalMinor }
            assertEquals(itemsSum, all.sumOf { it.items })
            assertEquals(input.service.amountMinor, all.sumOf { it.service }, "trial $trial")
            assertEquals(input.tip.amountMinor, all.sumOf { it.tip }, "trial $trial")
            assertEquals(input.tax.amountMinor, all.sumOf { it.tax }, "trial $trial")
            assertEquals(minOf(input.discount.amountMinor, itemsSum), all.sumOf { it.discount }, "trial $trial")
            lines += input.lines.size
            claims += input.claims.size
            totals += result.total
            unclaimed += result.unclaimed.total
            input.participants.forEachIndexed { index, person -> weighted += (result.shares[person]?.total ?: 0L) * (index + 1) }
        }
        // The same 1,000 bills, and the same split of them, as iOS and the reference.
        assertEquals(generator.int("lines"), lines)
        assertEquals(generator.int("claims"), claims)
        assertEquals(generator.long("billTotalSum"), totals)
        assertEquals(generator.long("unclaimedSum"), unclaimed)
        assertEquals(generator.long("weightedShareSum"), weighted)
    }

    /** iOS BillMathTests.noNegativesWithoutAnEqualDiscount. */
    @Test
    fun `no negatives without an equal discount`() {
        for (trial in trials) {
            val input = generatedBill(trial).first
            assertEquals(BillSplit.PRO_RATA, input.discount.split)
            for (share in buckets(split(input), input)) {
                assertTrue(share.total >= 0, "trial $trial")
                assertTrue(share.discount <= share.items, "trial $trial")
            }
        }
    }

    /** iOS BillMathTests.inputOrderNeverChangesTheResult. */
    @Test
    fun `input order never changes the result`() {
        for (trial in trials) {
            val (input, rng) = generatedBill(trial)
            val result = split(input)
            val shuffled =
                input.copy(
                    participants = rng.shuffled(input.participants),
                    lines = rng.shuffled(input.lines),
                    claims = rng.shuffled(input.claims),
                )
            assertEquals(result, split(shuffled), "trial $trial")
        }
    }

    /** iOS BillMathTests.eachStepIsWithinOneMinorUnitOfExact. */
    @Test
    fun `each step is within one minor unit of exact`() {
        // amount is floor(a·w/W) or that + 1, and 0 when the weight is.
        fun isNearExact(
            amount: Long,
            a: Long,
            weight: Long,
            whole: Long,
        ): Boolean {
            if (weight <= 0 || whole <= 0) return amount == 0L
            val floor = a * weight / whole
            return amount == floor || amount == floor + 1
        }
        for (trial in trials) {
            val input = generatedBill(trial).first
            val result = split(input)
            val people = input.participants
            for (line in input.lines) {
                val whole = line.quantity * U
                var claimed = 0L
                for (person in people) {
                    val parts = BillMath.parts(person, line.id, input)
                    claimed += parts
                    assertTrue(isNearExact(result.shares[person]?.lines?.get(line.id) ?: 0L, line.totalMinor, parts, whole))
                }
                assertTrue(isNearExact(result.unclaimed.lines[line.id] ?: 0L, line.totalMinor, whole - claimed, whole))
            }
            val itemsSum = input.lines.sumOf { it.totalMinor }
            val extras: List<Triple<BillMath.Extra, Long, (BillMath.Share) -> Long>> =
                listOf(
                    Triple(input.service, input.service.amountMinor) { share: BillMath.Share -> share.service },
                    Triple(input.tip, input.tip.amountMinor) { share: BillMath.Share -> share.tip },
                    Triple(input.tax, input.tax.amountMinor) { share: BillMath.Share -> share.tax },
                    Triple(input.discount, minOf(input.discount.amountMinor, itemsSum)) { share: BillMath.Share -> share.discount },
                )
            for ((extra, amount, field) in extras) {
                val byItems = extra.split == BillSplit.PRO_RATA && itemsSum > 0
                for (person in people) {
                    val share = result.shares[person] ?: BillMath.Share()
                    val ok =
                        if (byItems) {
                            isNearExact(field(share), amount, share.items, itemsSum)
                        } else {
                            isNearExact(field(share), amount, 1, people.size.toLong())
                        }
                    assertTrue(ok, "trial $trial")
                }
                assertTrue(
                    if (byItems) {
                        isNearExact(field(result.unclaimed), amount, result.unclaimed.items, itemsSum)
                    } else {
                        field(result.unclaimed) == 0L
                    },
                    "trial $trial",
                )
            }
        }
    }

    /** iOS BillMathTests.equalSplitsStayWithinOnePenny. */
    @Test
    fun `equal splits stay within one penny`() {
        // 500 trials, seed 0x5EED + 1000 + t: n = 2 + r(8) people (the unit divides by each), m = 1 + r(12) lines of one
        // total T = r(20001), each shared equally by everyone, then an equal tip r(5001).
        for (trial in 0 until 500) {
            val rng = SplitMix64(0x5EED + 1000L + trial)
            val count = 2 + rng.r(8)
            val lineCount = 1 + rng.r(12)
            val total = rng.r(20001)
            val tip = rng.r(5001)
            val people = (0 until count).map { hexId(0x100000 + it) }
            val lines = (0 until lineCount).map { BillMath.Line(hexId(0x100000 + count + it), it.toInt(), 1, total) }
            val claims = lines.flatMap { line -> people.map { BillMath.Claim(line.id, it, U / count) } }
            assertEquals(0L, U % count)
            val input =
                BillMath.Input(hexId(1000L + trial), people, lines, claims, tip = BillMath.Extra(tip, BillSplit.EQUAL))
            val result = split(input)
            val totals = people.map { result.shares[it]?.total ?: 0L }
            assertTrue(totals.max() - totals.min() <= 1, "trial $trial")
            assertEquals(0L, result.unclaimed.total)
        }
    }

    /** iOS BillMathTests.extraPenniesSpreadAcrossBills. */
    @Test
    fun `extra pennies spread across bills`() {
        val people = listOf("a1", "a2", "a3").map(file::id)
        val line = file.id("c1")
        val counts = IntArray(3)
        for (bill in 1..1000) {
            val input =
                BillMath.Input(
                    billId = UUID.fromString(PREFIX + bill.toString().padStart(12, '0')),
                    participants = people,
                    lines = listOf(BillMath.Line(line, 0, 1, 1000)),
                    claims = people.map { BillMath.Claim(line, it, U / 3) },
                )
            val result = split(input)
            val winners = people.indices.filter { result.shares[people[it]]?.total == 334L }
            assertEquals(1, winners.size)
            for (index in winners) counts[index] += 1
        }
        val fairness = file.root.getValue("fairness").jsonObject
        assertEquals(listOf("a1", "a2", "a3").map { fairness.int(it) }, counts.toList())
        assertEquals(listOf(337, 333, 330), counts.toList())
        // Nobody is favoured across bills: every count is within 5σ (≈ 75) of 333.
        assertTrue(counts.all { abs(it - 333) <= 75 })
    }

    /** iOS BillMathTests.splitIsIdempotent. */
    @Test
    fun `split is idempotent`() {
        for (trial in trials) {
            val input = generatedBill(trial).first
            assertEquals(split(input), split(input), "trial $trial")
            val evened = input.applying(BillMath.splitTheRestEvenly(input))
            assertEquals(emptyList(), BillMath.splitTheRestEvenly(evened), "trial $trial")
            assertEquals(evened, evened.applying(BillMath.splitTheRestEvenly(evened)))
            assertEquals(emptyList(), BillMath.problems(evened), "trial $trial")
            val result = split(evened)
            assertEquals(0L, result.unclaimed.total, "trial $trial")
            assertEquals(result.total, result.claimed)
        }
    }

    // Validation (§2.2)

    /** iOS BillMathTests.problemsAreReportedInOrder. */
    @Test
    fun `problems are reported in order`() {
        val (a, b) = file.id("a1") to file.id("a2")
        val (c1, c2) = file.id("c1") to file.id("c2")
        val one = BillMath.Input(b1, listOf(a), listOf(BillMath.Line(c1, 0, 1, 1000)), listOf(BillMath.Claim(c1, a, U)))
        assertEquals(emptyList(), BillMath.problems(one))

        // Over-claimed lines (in step order: c2 sits first), a discount above the lines, a mismatched total.
        val stale =
            BillMath.Input(
                b1,
                listOf(a, b),
                listOf(BillMath.Line(c1, 1, 1, 1000), BillMath.Line(c2, 0, 2, 500)),
                listOf(BillMath.Claim(c1, a, U), BillMath.Claim(c1, b, 1), BillMath.Claim(c2, a, 2 * U + 1)),
                discount = BillMath.Extra(2000, BillSplit.PRO_RATA),
                receiptTotalMinor = 9999,
            )
        assertEquals(
            listOf(
                BillMath.Problem.Overclaimed(c2),
                BillMath.Problem.Overclaimed(c1),
                BillMath.Problem.DiscountExceedsItems,
                BillMath.Problem.TotalMismatch(printed = 9999, computed = 0),
            ),
            BillMath.problems(stale),
        )
        val staleSplit = assertNotNull(BillMath.split(stale))
        assertEquals(mapOf(c1 to 1000L, c2 to 500L), staleSplit.unclaimed.lines)
        assertEquals(1500L, staleSplit.unclaimed.discount)
        assertEquals(0L, staleSplit.total)

        // A printed total that matches, and a discount equal to the lines, are fine.
        val matching = one.copy(discount = BillMath.Extra(1000, BillSplit.EQUAL), receiptTotalMinor = 0)
        assertEquals(emptyList(), BillMath.problems(matching))

        // Nobody on the bill: everything, an equal tip included, stays unclaimed.
        val nobody = one.copy(participants = emptyList(), tip = BillMath.Extra(300, BillSplit.EQUAL))
        assertEquals(listOf(BillMath.Problem.NoParticipants), BillMath.problems(nobody))
        val nobodySplit = assertNotNull(BillMath.split(nobody))
        assertEquals(1300L, nobodySplit.unclaimed.total)
        assertTrue(nobodySplit.shares.isEmpty())

        // Too large: split refuses.
        val limit = BillMath.MAX_MINOR
        val tooLarge = mutableListOf<BillMath.Input>()
        for (total in listOf(-1L, limit + 1)) tooLarge += one.copy(lines = listOf(one.lines[0].copy(totalMinor = total)))
        for (quantity in listOf(0L, BillMath.MAX_QUANTITY + 1)) tooLarge += one.copy(lines = listOf(one.lines[0].copy(quantity = quantity)))
        tooLarge += one.copy(lines = listOf(BillMath.Line(c1, 0, 1, 600_000_000), BillMath.Line(c2, 1, 1, 400_000_001)))
        for (amount in listOf(-1L, limit + 1)) {
            val extra = BillMath.Extra(amount, BillSplit.PRO_RATA)
            tooLarge += listOf(one.copy(service = extra), one.copy(tip = extra), one.copy(tax = extra), one.copy(discount = extra))
            tooLarge += one.copy(receiptTotalMinor = amount)
        }
        for (input in tooLarge) {
            assertEquals(BillMath.Problem.TooLarge, BillMath.problems(input).first())
            assertNull(BillMath.split(input))
            assertNull(BillMath.billTotal(input))
        }
        val bigNobody = nobody.copy(lines = listOf(nobody.lines[0].copy(quantity = 1000)))
        assertEquals(listOf(BillMath.Problem.TooLarge, BillMath.Problem.NoParticipants), BillMath.problems(bigNobody))

        // The bounds themselves are fine: the lines at 1,000,000,000 and 999, the discount and the printed total at
        // 1,000,000,000.
        val largest =
            one.copy(
                lines = listOf(BillMath.Line(c1, 0, BillMath.MAX_QUANTITY, limit)),
                claims = listOf(BillMath.Claim(c1, a, BillMath.MAX_QUANTITY * U)),
                discount = BillMath.Extra(limit, BillSplit.PRO_RATA),
                receiptTotalMinor = limit,
            )
        assertEquals(listOf(BillMath.Problem.TotalMismatch(printed = limit, computed = 0)), BillMath.problems(largest))
        assertEquals(
            0L,
            BillMath
                .split(largest)
                ?.shares
                ?.get(a)
                ?.total,
        )
        // M8 §2.9 (iOS BillMathTests.swift:553-569): the gross total, Σ lines + service + tip + tax, may be exactly
        // 1,000,000,000 (the discount doesn't count), and one minor unit more of any extra is too large.
        val fifth = BillMath.Extra(200_000_000, BillSplit.PRO_RATA)
        val gross =
            largest.copy(
                lines = listOf(largest.lines[0].copy(totalMinor = 400_000_000)),
                service = fifth,
                tip = fifth,
                tax = fifth,
                discount = BillMath.Extra(400_000_000, BillSplit.PRO_RATA),
                receiptTotalMinor = limit - 400_000_000,
            )
        assertEquals(emptyList(), BillMath.problems(gross))
        assertEquals(
            limit - 400_000_000,
            BillMath
                .split(gross)
                ?.shares
                ?.get(a)
                ?.total,
        )
        for (over in listOf(
            gross.copy(service = fifth.copy(amountMinor = fifth.amountMinor + 1)),
            gross.copy(tip = fifth.copy(amountMinor = fifth.amountMinor + 1)),
            gross.copy(tax = fifth.copy(amountMinor = fifth.amountMinor + 1)),
        )) {
            assertEquals(listOf(BillMath.Problem.TooLarge), BillMath.problems(over))
            assertNull(BillMath.split(over))
        }
    }

    /** iOS BillMathTests.storedValuesDecodeSafely. */
    @Test
    fun `stored values decode safely`() {
        assertEquals(BillMode.PAY_AT_TABLE, BillMode.fromRaw("pay_at_table"))
        assertEquals(BillMode.ONE_PAID, BillMode.fromRaw("everyone"))
        assertEquals(BillMode.ONE_PAID, BillMode.fromRaw(null))
        assertEquals(BillSplit.EQUAL, BillSplit.fromRaw("equal"))
        assertEquals(BillSplit.PRO_RATA, BillSplit.fromRaw("by_weight"))
        assertEquals(BillStatus.OPEN, BillStatus.fromRaw("open"))
        assertEquals(BillStatus.CLOSED, BillStatus.fromRaw("settled"))
        assertEquals(BillSource.SCAN, BillSource.fromRaw("scan"))
        assertEquals(BillSource.MANUAL, BillSource.fromRaw("email"))
        assertEquals(listOf("one_paid", "pay_at_table"), BillMode.entries.map { it.raw })
        assertEquals(listOf("pro_rata", "equal"), BillSplit.entries.map { it.raw })
    }

    // Claim actions (§2.5)

    /** iOS BillMathTests.tapCyclesThroughUnits. */
    @Test
    fun `tap cycles through units`() {
        val (a, b) = file.id("a1") to file.id("a2")
        val c1 = file.id("c1")
        for (tap in file.root.objects("taps")) {
            val (quantity, others, current) = Triple(tap.long("quantity"), tap.long("others"), tap.long("current"))
            val claims = listOf(BillMath.Claim(c1, a, current)) + if (others > 0) listOf(BillMath.Claim(c1, b, others)) else emptyList()
            val input = BillMath.Input(b1, listOf(a, b), listOf(BillMath.Line(c1, 0, quantity, 100)), claims)
            val available = BillMath.available(a, c1, input)
            assertEquals(quantity * U - others, available)
            assertEquals(current, BillMath.parts(a, c1, input))
            assertEquals(tap.long("next"), BillMath.nextTapParts(current, available), "$tap")
        }
        // TalkBack's adjust actions step by whole units and never cycle.
        assertEquals(U, BillMath.nextWholeUnitParts(0, 3 * U))
        assertEquals(U, BillMath.nextWholeUnitParts(U / 2, 3 * U))
        assertEquals(3 * U, BillMath.nextWholeUnitParts(3 * U, 3 * U))
        assertEquals(U / 2, BillMath.nextWholeUnitParts(U / 2, U / 2))
        assertEquals(U, BillMath.previousWholeUnitParts(2 * U))
        assertEquals(U, BillMath.previousWholeUnitParts(U + U / 2))
        assertEquals(0L, BillMath.previousWholeUnitParts(U / 2))
        assertEquals(0L, BillMath.previousWholeUnitParts(0))
    }

    /** iOS BillMathTests.claimPartShareAmongAndSplitTheRest. */
    @Test
    fun `claim part, share among and split the rest`() {
        for (part in file.root.objects("claimParts")) {
            assertEquals(part.long("parts"), BillMath.claimPartParts(part.long("k"), part.long("available")), "$part")
        }
        assertEquals(2 * U, BillMath.claimAllParts(2 * U))
        assertEquals(0L, BillMath.claimAllParts(-1))
        for (action in file.root.objects("actions")) {
            val name = action.string("name")
            val input = file.input(action.string("bill"), action.array("participants"), action.array("lines"), action.array("claims"))
            val line = action["line"]?.jsonPrimitive?.content
            val expected = action.objects("expected").map { file.claim(it, line) }
            when (action.string("action")) {
                "shareAmong" -> {
                    val group = action.array("group").map { file.id(it.jsonPrimitive.content) }
                    assertEquals(expected, BillMath.shareAmong(group, file.id(line.orEmpty()), input), name)
                    // People outside the group keep their claims.
                    val after = input.applying(expected)
                    for (claim in input.claims.filter { it.participantId !in group }) {
                        assertEquals(claim.parts, BillMath.parts(claim.participantId, claim.lineId, after))
                    }
                }
                else -> assertEquals(expected, BillMath.splitTheRestEvenly(input), name)
            }
        }
        // Someone who isn't on the bill, or an empty group, gets nothing.
        val first = file.root.objects("actions").first()
        val input = file.input("b1", JsonArray(listOf(JsonPrimitive("a1"))), first.array("lines"), JsonArray(emptyList()))
        assertEquals(emptyList(), BillMath.shareAmong(listOf(file.id("a9")), file.id("c1"), input))
        assertEquals(emptyList(), BillMath.shareAmong(emptyList(), file.id("c1"), input))
        assertEquals(emptyList(), BillMath.splitTheRestEvenly(input.copy(participants = emptyList())))
    }

    // "I didn't have any" (M9d §2.3)

    /** iOS BillMathTests.splitTheRestSkipsPeopleWhoHadNone. */
    @Test
    fun `split the rest skips people who had none`() {
        val (a, b, c, d) = listOf("a1", "a2", "a3", "a4").map(file::id)
        val (first, second) = file.id("c1") to file.id("c2")

        // V16: C had none of c1, so B and A share it (rank order D, B, C, A); everyone shares c2.
        val v16 =
            BillMath.Input(
                b1,
                listOf(a, b, c),
                listOf(BillMath.Line(first, 0, 1, 900), BillMath.Line(second, 1, 2, 1000)),
                emptyList(),
                hadNone = setOf(markOf(first, c)),
            )
        val changes = BillMath.splitTheRestEvenly(v16)
        assertEquals(
            listOf(
                claimOf(first, b, 360_360),
                claimOf(first, a, 360_360),
                claimOf(second, b, 480_480),
                claimOf(second, c, 480_480),
                claimOf(second, a, 480_480),
            ),
            changes,
        )
        val result = split(v16.applying(changes))
        assertEquals(listOf<Long?>(783, 784, 333), listOf(a, b, c).map { result.shares[it]?.total })
        assertEquals(0L, result.unclaimed.total)
        assertNull(result.shares[c]?.lines?.get(first), "C pays nothing of the line C didn't have")
        // Without the mark, C shares c1 as in M7.
        val unmarked = v16.copy(hadNone = emptySet())
        assertEquals(listOf(b, c, a), BillMath.splitTheRestEvenly(unmarked).filter { it.lineId == first }.map { it.participantId })

        // V19: D had none of the wine; the pro-rata service follows what each person had.
        val v19 =
            BillMath.Input(
                b1,
                listOf(a, b, c, d),
                listOf(BillMath.Line(first, 0, 1, 3000), BillMath.Line(second, 1, 1, 1200)),
                listOf(claimOf(second, d, U)),
                service = BillMath.Extra(525, BillSplit.PRO_RATA),
                hadNone = setOf(markOf(first, d)),
            )
        val wine = BillMath.splitTheRestEvenly(v19)
        assertEquals(listOf(claimOf(first, b, 240_240), claimOf(first, c, 240_240), claimOf(first, a, 240_240)), wine)
        val after = split(v19.applying(wine))
        assertEquals(listOf<Long?>(1125, 1125, 1125, 1350), listOf(a, b, c, d).map { after.shares[it]?.total })
        assertEquals(listOf<Long?>(125, 125, 125, 150), listOf(a, b, c, d).map { after.shares[it]?.service })
        assertEquals(0L, after.unclaimed.total)
        // Marks never move money by themselves: the split is the same with or without them.
        assertEquals(BillMath.split(v19.copy(hadNone = emptySet())), BillMath.split(v19))

        // The leftover parts go one each to the takers in rank order (D, C, A once B is left out).
        val leftover =
            BillMath.Input(
                b1,
                listOf(a, b, c, d),
                listOf(BillMath.Line(first, 0, 1, 1000)),
                listOf(claimOf(first, d, 1)),
                hadNone = setOf(markOf(first, b)),
            )
        val shared = BillMath.splitTheRestEvenly(leftover)
        assertEquals(listOf(claimOf(first, d, 240_241), claimOf(first, c, 240_240), claimOf(first, a, 240_239)), shared)
        val evened = split(leftover.applying(shared))
        assertEquals(listOf(333L, 0L, 333L, 334L), listOf(a, b, c, d).map { evened.shares[it]?.total ?: 0L })
    }

    /** iOS BillMathTests.splitTheRestLeavesLinesNobodyHad. */
    @Test
    fun `split the rest leaves lines nobody had`() {
        val (a, b) = file.id("a1") to file.id("a2")
        val (first, second) = file.id("c1") to file.id("c2")
        // V17: A and B both had none of c1, so it stays unclaimed; c2 is shared.
        val v17 =
            BillMath.Input(
                b1,
                listOf(a, b),
                listOf(BillMath.Line(first, 0, 1, 600), BillMath.Line(second, 1, 1, 300)),
                emptyList(),
                hadNone = setOf(markOf(first, a), markOf(first, b)),
            )
        val changes = BillMath.splitTheRestEvenly(v17)
        assertEquals(listOf(claimOf(second, b, 360_360), claimOf(second, a, 360_360)), changes)
        val after = v17.applying(changes)
        val result = split(after)
        assertEquals(listOf<Long?>(150, 150), listOf(a, b).map { result.shares[it]?.total })
        assertEquals(600L, result.unclaimed.total)
        assertEquals(mapOf(first to 600L), result.unclaimed.lines)
        // Twice: nothing changes, and the marks still count.
        assertEquals(emptyList(), BillMath.splitTheRestEvenly(after))
        assertEquals(after, after.applying(BillMath.splitTheRestEvenly(after)))
        assertEquals(mapOf(first to setOf(a, b)), BillMath.countedHadNone(after))
        // One person who didn't mark it is enough to take the whole line.
        val one = v17.copy(hadNone = setOf(markOf(first, a)))
        assertEquals(listOf(claimOf(first, b, U)), BillMath.splitTheRestEvenly(one).filter { it.lineId == first })
    }

    /** iOS BillMathTests.aClaimVoidsAStaleHadNoneMark. */
    @Test
    fun `a claim voids a stale had-none mark`() {
        val (a, b, c) = listOf("a1", "a2", "a3").map(file::id)
        val line = file.id("c1")
        // V18: A holds a unit of c1 and a mark on it (an older app's claim); the claim wins, so A still shares the rest.
        val v18 =
            BillMath.Input(
                b1,
                listOf(a, b, c),
                listOf(BillMath.Line(line, 0, 2, 1000)),
                listOf(claimOf(line, a, U)),
                hadNone = setOf(markOf(line, a)),
            )
        assertEquals(emptyMap(), BillMath.countedHadNone(v18))
        val changes = BillMath.splitTheRestEvenly(v18)
        assertEquals(listOf(claimOf(line, b, 240_240), claimOf(line, c, 240_240), claimOf(line, a, 960_960)), changes)
        val result = split(v18.applying(changes))
        assertEquals(listOf<Long?>(666, 167, 167), listOf(a, b, c).map { result.shares[it]?.total })

        // A claim clears the pair's mark, as the server's trigger does; an unclaim, or someone else's claim, doesn't.
        val marked = BillMath.Input(b1, listOf(a, b, c), v18.lines, emptyList(), hadNone = setOf(markOf(line, b)))
        assertEquals(mapOf(line to setOf(b)), BillMath.countedHadNone(marked))
        assertEquals(emptySet(), marked.applying(listOf(claimOf(line, b, U))).hadNone)
        assertEquals(
            emptySet(),
            marked.applying(listOf(claimOf(line, b, U), claimOf(line, b, 0))).hadNone,
            "Unclaiming later doesn't bring it back",
        )
        assertEquals(setOf(markOf(line, b)), marked.applying(listOf(claimOf(line, b, 0))).hadNone)
        assertEquals(setOf(markOf(line, b)), marked.applying(listOf(claimOf(line, c, U))).hadNone)

        // A snapshot's marks reach the maths; a new snapshot has none, and no receipt.
        var bill = BillSnapshot(id = b1)
        assertTrue(bill.hadNone.isEmpty() && bill.receiptId == null && bill.input.hadNone.isEmpty())
        bill =
            bill.copy(
                lines = listOf(BillSnapshot.Line(line, "Wine", 2, null, 1000, 0)),
                participants =
                    listOf(a, b, c).mapIndexed { index, id ->
                        BillSnapshot.Participant(id, BillSnapshot.Participant.Kind.Guest, "P$index", index)
                    },
                hadNone = setOf(markOf(line, b)),
            )
        assertEquals(setOf(markOf(line, b)), bill.input.hadNone)
        assertEquals(BillMath.splitTheRestEvenly(marked), BillMath.splitTheRestEvenly(bill.input))
    }

    /** iOS BillMathTests.marksCountOnlyForPeopleAndLinesOnTheBill. */
    @Test
    fun `marks count only for people and lines on the bill`() {
        val (a, b, stranger) = listOf("a1", "a2", "a9").map(file::id)
        val (line, gone) = file.id("c1") to file.id("c9")
        val input =
            BillMath.Input(
                b1,
                listOf(a, b),
                listOf(BillMath.Line(line, 0, 1, 1000)),
                emptyList(),
                hadNone = setOf(markOf(line, stranger), markOf(gone, a)),
            )
        assertEquals(emptyMap(), BillMath.countedHadNone(input))
        val plain = input.copy(hadNone = emptySet())
        assertEquals(BillMath.splitTheRestEvenly(plain), BillMath.splitTheRestEvenly(input))
        assertEquals(emptyMap(), BillMath.countedHadNone(plain))
        // A fully claimed (or over-claimed) line gives nothing, marks or not.
        var full = input.copy(claims = listOf(claimOf(line, a, U)), hadNone = setOf(markOf(line, b)))
        assertEquals(emptyList(), BillMath.splitTheRestEvenly(full))
        full = full.copy(claims = listOf(claimOf(line, a, U), claimOf(line, b, 1)))
        assertEquals(emptyList(), BillMath.splitTheRestEvenly(full))
    }

    /** iOS BillMathTests.sharedVectorsSplitTheRest. */
    @Test
    fun `shared vectors split the rest`() {
        assertEquals(listOf("V16", "V17", "V18", "V19"), file.splitRest.map { it.string("name") })
        for (vector in file.splitRest) {
            val name = vector.string("name")
            val plain =
                file.input(
                    vector.string("bill"),
                    vector.array("participants"),
                    vector.array("lines"),
                    vector.array("claims"),
                    vector.getValue("extras").jsonObject,
                )
            val input =
                plain.copy(
                    hadNone =
                        vector
                            .objects("hadNone")
                            .map {
                                markOf(file.id(it.string("line")), file.id(it.string("participant")))
                            }.toSet(),
                )
            val expected = vector.getValue("expected").jsonObject
            val changes = BillMath.splitTheRestEvenly(input)
            assertEquals(expected.objects("claims").map { file.claim(it) }, changes, name)
            val after = input.applying(changes)
            assertEquals(emptyList(), BillMath.splitTheRestEvenly(after), name)
            assertEquals(emptyList(), BillMath.problems(after), name)
            val result = split(after)
            val totals = expected.getValue("totals").jsonObject
            assertEquals(vector.array("participants").map { it.jsonPrimitive.content }.toSet() + "unclaimed", totals.keys, name)
            for ((bucket, total) in totals) {
                val actual = if (bucket == "unclaimed") result.unclaimed.total else result.shares[file.id(bucket)]?.total
                assertEquals(total.jsonPrimitive.long, actual, "$name $bucket")
            }
            assertEquals(BillMath.billTotal(after), buckets(result, after).sumOf { it.total }, name)
        }
    }

    /**
     * iOS BillMathTests.splitTheRestSkipsOnlyCountedMarksOnGeneratedBills: the 1,000 M7 bills with a third of the pairs marked
     * (SplitMix64, so the same bills and marks on both platforms and every run).
     */
    @Test
    fun `split the rest skips only counted marks on generated bills`() {
        for (trial in trials) {
            val (generated, rng) = generatedBill(trial)
            // About a third of the pairs marked, claimed or not, and one mark by someone who isn't on the bill.
            val marks = mutableSetOf(markOf(generated.lines[0].id, hexId(0xFFFFFFL)))
            for (line in generated.lines) {
                for (person in generated.participants) if (rng.r(3) == 0L) marks += markOf(line.id, person)
            }
            val input = generated.copy(hadNone = marks)
            val counted = BillMath.countedHadNone(input)

            fun isCounted(
                line: UUID,
                person: UUID,
            ): Boolean = counted[line]?.contains(person) ?: false
            for (marked in marks) {
                val onBill = marked.participantId in input.participants
                val unclaimed = BillMath.parts(marked.participantId, marked.lineId, input) == 0L
                assertEquals(onBill && unclaimed, isCounted(marked.lineId, marked.participantId), "trial $trial")
            }
            assertTrue(counted.values.sumOf { it.size } <= marks.size)

            val changes = BillMath.splitTheRestEvenly(input)
            for (change in changes) {
                assertTrue(!isCounted(change.lineId, change.participantId), "trial $trial")
                assertTrue(change.parts > BillMath.parts(change.participantId, change.lineId, input), "trial $trial")
            }
            val after = input.applying(changes)
            for (line in input.lines) {
                val takers = input.participants.filter { !isCounted(line.id, it) }
                val held = input.participants.map { BillMath.parts(it, line.id, after) }
                if (takers.isEmpty()) {
                    assertEquals(input.participants.map { BillMath.parts(it, line.id, input) }, held, "trial $trial")
                } else {
                    assertEquals(line.quantity * U, held.sum(), "trial $trial")
                }
            }
            // Running it twice changes nothing, and the result is a valid, exact split.
            assertEquals(emptyList(), BillMath.splitTheRestEvenly(after), "trial $trial")
            assertEquals(after, after.applying(BillMath.splitTheRestEvenly(after)), "trial $trial")
            assertEquals(emptyList(), BillMath.problems(after), "trial $trial")
            val result = split(after)
            assertEquals(BillMath.billTotal(after), buckets(result, after).sumOf { it.total }, "trial $trial")
            for (lineId in result.unclaimed.lines.keys) {
                assertTrue(input.participants.all { isCounted(lineId, it) }, "trial $trial")
            }
            // Marks never move money; with none counted, it's M7's Split the Rest Evenly.
            val plain = input.copy(hadNone = emptySet())
            assertEquals(split(plain), split(input), "trial $trial")
            if (counted.isEmpty()) assertEquals(BillMath.splitTheRestEvenly(plain), changes, "trial $trial")
        }
    }

    // Grocery splits (M9d §1.5)

    /** iOS BillMathTests.prefilledClaimsGoLineByLineInRankOrder. */
    @Test
    fun `prefilled claims go line by line in rank order`() {
        val (a, b, c, stranger) = listOf("a1", "a2", "a3", "a9").map(file::id)
        val (first, second, third, gone) = listOf("c1", "c2", "c3", "c9").map(file::id)
        val input =
            BillMath.Input(
                b1,
                listOf(a, b, c),
                listOf(BillMath.Line(third, 2, 1, 100), BillMath.Line(second, 1, 3, 300), BillMath.Line(first, 0, 2, 250)),
                emptyList(),
            )
        val claims =
            BillMath.prefilledClaims(
                mapOf(
                    third to listOf(a, b, c),
                    first to listOf(b),
                    second to listOf(a, c, a, stranger),
                    gone to listOf(a),
                ),
                input,
            )
        // Lines in step order (c1, c2, c3); each group shares all of its line evenly, in rank order (B, C, A).
        assertEquals(
            listOf(
                claimOf(first, b, 2 * U),
                claimOf(second, c, 3 * U / 2),
                claimOf(second, a, 3 * U / 2),
                claimOf(third, b, 240_240),
                claimOf(third, c, 240_240),
                claimOf(third, a, 240_240),
            ),
            claims,
        )
        assertEquals(emptyList(), BillMath.prefilledClaims(emptyMap(), input))
        assertEquals(emptyList(), BillMath.prefilledClaims(mapOf(first to emptyList()), input))
        assertEquals(emptyList(), BillMath.problems(input.applying(claims)))
    }

    /** iOS BillMathTests.draftsKeepTheirReceiptAndClaimantsWhenBounded. */
    @Test
    fun `drafts keep their receipt and claimants when bounded`() {
        val receipt = UUID.randomUUID()
        var draft = BillDraft(currency = "gbp", source = BillSource.SCAN)
        assertTrue(draft.receiptId == null && BillDraft.Line().claimants.isEmpty())
        draft =
            draft.copy(
                receiptId = receipt,
                lines =
                    listOf(
                        BillDraft.Line(name = " Milk ", totalMinor = 250, claimants = listOf(BillPerson.Member("u2"), BillPerson.Me)),
                        BillDraft.Line(name = "   ", totalMinor = 99, claimants = listOf(BillPerson.Guest("Tom"))),
                        BillDraft.Line(name = "Bread", totalMinor = 145),
                    ),
            )
        val bounded = draft.bounded()
        assertEquals(receipt, bounded.receiptId)
        assertEquals("GBP", bounded.currency)
        assertEquals(listOf(draft.lines[0].id, draft.lines[2].id), bounded.lines.map { it.id }, "A line without a name goes")
        assertEquals(listOf(listOf(BillPerson.Member("u2"), BillPerson.Me), emptyList()), bounded.lines.map { it.claimants })
        assertEquals(bounded, bounded.bounded())
        // Past 300 lines, the extra lines go with their claimants.
        draft =
            draft.copy(
                lines =
                    (0..ServerBounds.BILL_MAX_LINES).map {
                        BillDraft.Line(name = "Line $it", totalMinor = 1, claimants = listOf(BillPerson.Guest("G$it")))
                    },
            )
        val capped = draft.bounded()
        assertEquals(ServerBounds.BILL_MAX_LINES, capped.lines.size)
        assertEquals(listOf<BillPerson>(BillPerson.Guest("G${ServerBounds.BILL_MAX_LINES - 1}")), capped.lines.last().claimants)
    }

    // Derived values (§2.4, §2.6)

    /** iOS BillMathTests.cashSuggestionsRoundUpPerCurrency. */
    @Test
    fun `cash suggestions round up per currency`() {
        for (step in file.root.objects("cashSteps")) {
            assertEquals(step.long("step"), BillMath.cashStep(step.string("code"), step.int("exponent")), step.string("code"))
        }
        for (cash in file.root.objects("cash")) {
            val code = cash.string("code")
            val step = BillMath.cashStep(code, exponent(code))
            assertEquals(cash.long("cash"), BillMath.cash(cash.long("amount"), step), "$cash")
            val suggested = if (cash.getValue("suggested").jsonPrimitive.boolean) cash.long("cash") else null
            assertEquals(suggested, BillMath.cashSuggestion(cash.long("amount"), step), "$cash")
        }
        val over = file.root.getValue("cashOver").jsonObject
        val vector = file.vectors.first { it.string("name") == over.string("vector") }
        val result = assertNotNull(BillMath.split(file.input(vector)))
        val code = over.string("code")
        assertEquals(over.long("over"), BillMath.cashOver(result, BillMath.cashStep(code, exponent(code))))
        // Progress, and what the others owe a payer.
        assertEquals(1.0, result.claimedFraction)
        assertEquals(1238L + 1069, result.owedTo(file.id("a1")))
        val partial = assertNotNull(BillMath.split(file.input(file.vectors.first { it.string("name") == "V6" })))
        assertEquals(619L, partial.claimed)
        assertTrue(abs(partial.claimedFraction - 619.0 / 2363.0) < 1e-12)
        assertEquals(1.0, BillMath.Result(emptyMap(), BillMath.Share(), 0).claimedFraction)
    }

    /** iOS BillMathTests.unitsShowAsFractions. */
    @Test
    fun `units show as fractions`() {
        for (vector in file.root.objects("units")) {
            val locale = Locale.forLanguageTag(vector.string("locale").replace('_', '-'))
            assertEquals(vector.string("text"), BillText.units(vector.long("parts"), locale), "$vector")
        }
        assertEquals("0", BillText.units(-5, Locale.forLanguageTag("en-GB")))
    }
}
