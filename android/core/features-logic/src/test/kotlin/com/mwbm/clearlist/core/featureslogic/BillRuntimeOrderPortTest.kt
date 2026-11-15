package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ports of iOS BillRuntimeTests' order pins (IOS-E03): the order every bills sort gives, ties and mixed-case ids included. Each
 * sort is checked against the same sort written plainly, with the id strings built on every comparison, as iOS pins its keys
 * against "Before". Android orders ids by `UUID.toString()` (lowercase, ASCII), never by `UUID.compareTo` (signed longs).
 */
class BillRuntimeOrderPortTest {
    private val samUser = "00000000-0000-4000-8000-00000000005a"
    private val at = Instant.ofEpochSecond(1_794_480_000)

    private fun UUID.lower(): String = toString().lowercase()

    // The plain sorts, as they were written before the keys: the order the keys must give.
    private fun byPosition(people: List<BillSnapshot.Participant>) = people.sortedWith(compareBy({ it.position }, { it.id.lower() }))

    private fun stepOrder(lines: List<BillMath.Line>) = lines.sortedWith(compareBy({ it.position }, { it.id.lower() }))

    private fun lowerIds(ids: List<UUID>) =
        ids.sortedWith { a, b ->
            if (PartyKey.precedes(a.lower(), b.lower())) {
                -1
            } else if (a ==
                b
            ) {
                0
            } else {
                1
            }
        }

    private fun createdThenId(
        a: Pair<Instant?, UUID>,
        b: Pair<Instant?, UUID>,
    ): Boolean {
        val x = a.first ?: Instant.MIN
        val y = b.first ?: Instant.MIN
        if (x != y) return x < y
        return PartyKey.precedes(a.second.lower(), b.second.lower())
    }

    @Test
    fun `ids sort by their bytes as their strings do`() {
        val mismatches = mutableListOf<String>()

        fun utf8(id: UUID) = id.toString().toByteArray(Charsets.UTF_8)

        fun compare(ids: List<UUID>) {
            for (a in ids) {
                for (b in ids) {
                    val byString = a.toString() < b.toString()
                    val byBytes = java.util.Arrays.compareUnsigned(utf8(a), utf8(b)) < 0
                    val byKey = PartyKey.precedes(a.lower(), b.lower())
                    val upper = a.toString().uppercase() < b.toString().uppercase()
                    if (byString != byBytes || byBytes != byKey || byKey != upper) mismatches += "$a $b"
                }
            }
        }
        val zero = "00000000-0000-0000-0000-000000000000"
        for (place in zero.indices) {
            if (zero[place] == '-') continue
            compare("0123456789abcdefABCDEF".map { digit -> UUID.fromString(zero.replaceRange(place, place + 1, digit.toString())) })
        }
        compare(CRAFTED + List(300) { UUID.randomUUID() })
        assertTrue(mismatches.isEmpty(), mismatches.take(5).toString())
        assertTrue(CRAFTED[1].toString() < CRAFTED[0].toString(), "9 before a")
        assertFalse(CRAFTED[0].toString() < CRAFTED[0].toString(), "strict")
    }

    @Test
    fun `the split and the bill text keep their order`() {
        val mathLines = CRAFTED.mapIndexed { index, id -> BillMath.Line(id, index % 3, 1, 100) }
        assertEquals(stepOrder(mathLines), BillMath.stepOrder(mathLines.reversed()))
        val lines = CRAFTED.mapIndexed { index, id -> BillSnapshot.Line(id, "L$index", 1, null, 100, index % 3) }
        val expectedLines = lines.sortedWith(compareBy({ it.position }, { it.id.lower() }))
        assertEquals(expectedLines, BillSnapshot.sortedLines(lines.reversed()))

        val people =
            CRAFTED.take(12).mapIndexed { index, id ->
                BillSnapshot.Participant(
                    id,
                    if (index ==
                        5
                    ) {
                        BillSnapshot.Participant.Kind.Me
                    } else {
                        BillSnapshot.Participant.Kind.Guest
                    },
                    "G%02d".format(index),
                    index % 2,
                )
            }
        val bill =
            BillSnapshot(
                id = UUID.randomUUID(),
                participants = people,
                lines = listOf(BillSnapshot.Line(UUID.randomUUID(), "Dal", 1, null, 1200, 0)),
                payerParticipantId = CRAFTED[5],
            )
        val names = BillNames()
        val me = people.first { it.kind == BillSnapshot.Participant.Kind.Me }
        val others = people.filter { it.kind != BillSnapshot.Participant.Kind.Me }
        val ordered = names.ordered(bill)
        assertEquals(me, ordered.first())
        assertEquals(others.sortedWith(compareBy({ it.position }, { it.id.lower() })), ordered.drop(1))
        assertEquals(byPosition(people), BillSnapshot.sortedParticipants(people.reversed()))
    }

    @Test
    fun `balances keep their order on ties`() {
        val me = "00000000-0000-4000-8000-0000000000ee"

        fun settlement(
            id: UUID,
            index: Int,
            group: UUID? = null,
            status: BillSettlementStatus = BillSettlementStatus.CONFIRMED,
        ) = BillSettlementSnapshot(
            id = id,
            listId = null,
            billId = null,
            from = BillSettlementSnapshot.Party.Member(samUser),
            to = BillSettlementSnapshot.Party.Member(me),
            amountMinor = 100,
            currency = "GBP",
            settledAt = if (index % 3 == 0) null else at,
            createdBy = samUser,
            createdAt = if (index % 2 == 0) at else at.minusSeconds(60),
            groupId = group,
            status = status,
        )
        val confirmed = CRAFTED.mapIndexed { index, id -> settlement(id, index) }
        val history =
            confirmed.sortedWith { a, b ->
                val x = a.settledAt ?: a.createdAt ?: Instant.MIN
                val y = b.settledAt ?: b.createdAt ?: Instant.MIN
                val c = a.createdAt ?: Instant.MIN
                val d = b.createdAt ?: Instant.MIN
                when {
                    x != y -> y.compareTo(x)
                    c != d -> d.compareTo(c)
                    PartyKey.precedes(a.id.lower(), b.id.lower()) -> -1
                    else -> 1
                }
            }
        assertEquals(history, BalanceMath.history(confirmed.reversed()))

        val group = UUID.randomUUID()
        val grouped = CRAFTED.mapIndexed { index, id -> settlement(id, index, group = if (index % 4 == 0) group else null) }
        val expectedGroups =
            run {
                val order = mutableListOf<UUID>()
                val byKey = HashMap<UUID, MutableList<BillSettlementSnapshot>>()
                for (each in grouped.sortedBy { it.id.lower() }) {
                    val key = each.groupId ?: each.id
                    if (key !in byKey) order += key
                    byKey.getOrPut(key) { mutableListOf() } += each
                }
                order.map { byKey.getValue(it) }
            }
        assertEquals(expectedGroups, PaymentRows.group(grouped.reversed()))
        assertEquals(
            grouped.filter { it.groupId == group }.sortedBy { it.id.lower() },
            BalanceHistory.payment(grouped[0], grouped.reversed()),
        )
        val pending = CRAFTED.mapIndexed { index, id -> settlement(id, index, status = BillSettlementStatus.PENDING) }
        val ledger = BalanceMath.ledger(emptyList(), pending.reversed())
        assertEquals(1, ledger.pending.size)
        assertEquals(lowerIds(CRAFTED), ledger.pending[0].settlementIds)
        val alike = CRAFTED.take(10).map { id -> settlement(id, 0, status = BillSettlementStatus.PENDING).copy(settledAt = at) }
        val rows =
            PaymentRows.rows(
                live = alike.reversed(),
                declined = emptyList(),
                me = me,
                names = BalanceNames(PartyKey.member(me)),
                ledger = BalanceMath.ledger(emptyList(), alike),
            )
        assertTrue(rows.size == 10 && rows.map { it.role }.toSet().size == 1 && rows.map { it.date }.toSet().size == 1)
        assertEquals(lowerIds(alike.map { it.id }), rows.map { it.id }, "Same role and day: by id")

        // A guest spelled two ways is one party, named as the first bill (created, then id) spelled them.
        fun bill(
            id: UUID,
            created: Instant?,
            guests: List<Triple<UUID, String, Int>>,
        ): BillSnapshot {
            val places =
                listOf(BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Me, null, 0)) +
                    guests.map { BillSnapshot.Participant(it.first, BillSnapshot.Participant.Kind.Guest, it.second, it.third) }
            return BillSnapshot(
                id = id,
                createdAt = created,
                participants = places,
                lines = listOf(BillSnapshot.Line(UUID.randomUUID(), "Dal", 1, null, 1000, 0)),
                payerParticipantId = places[0].id,
            )
        }
        val spellings = listOf("sam", "SAM", "Sam", "sAm")
        val bills =
            CRAFTED.take(4).mapIndexed { index, id ->
                bill(id, if (index == 3) null else at, listOf(Triple(UUID.randomUUID(), spellings[index], 1)))
            }
        val first = bills.sortedWith { a, b -> if (createdThenId(a.createdAt to a.id, b.createdAt to b.id)) -1 else 1 }[0]
        assertEquals(first.participants[1].name, BalanceMath.ledger(bills.reversed(), emptyList()).parties[PartyKey.guest("Sam")]?.name)
        val tied = bills.take(3).map { it.copy(createdAt = at) }
        val firstTied = tied.sortedWith { a, b -> if (createdThenId(a.createdAt to a.id, b.createdAt to b.id)) -1 else 1 }[0]
        assertEquals(firstTied.participants[1].name, BalanceMath.ledger(tied.reversed(), emptyList()).parties[PartyKey.guest("Sam")]?.name)
        val onePlace = bill(UUID.randomUUID(), at, CRAFTED.take(4).mapIndexed { index, id -> Triple(id, spellings[index], 1) })
        val firstPlace = byPosition(onePlace.participants.filter { it.kind == BillSnapshot.Participant.Kind.Guest })[0]
        assertEquals(firstPlace.name, BalanceMath.ledger(listOf(onePlace), emptyList()).parties[PartyKey.guest("Sam")]?.name)
        val paid =
            CRAFTED.take(4).mapIndexed { index, id ->
                BillSettlementSnapshot(
                    id = id,
                    listId = null,
                    billId = null,
                    from = BillSettlementSnapshot.Party.Guest(spellings[index]),
                    to = BillSettlementSnapshot.Party.Me,
                    amountMinor = 100,
                    currency = "GBP",
                    settledAt = at,
                    createdBy = null,
                    createdAt = at,
                )
            }
        val firstPaid = paid.sortedWith { a, b -> if (createdThenId(a.createdAt to a.id, b.createdAt to b.id)) -1 else 1 }[0]
        val name = (firstPaid.from as BillSettlementSnapshot.Party.Guest).name
        assertEquals(name, BalanceMath.ledger(emptyList(), paid.reversed()).parties[PartyKey.guest("Sam")]?.name)
    }

    companion object {
        /**
         * Ids whose strings first differ at a digit against a letter (written in either case), at the start, at the end and
         * beside a dash, with the extremes and the zero id; then some at random: every comparison a sort's tie-break meets.
         */
        val CRAFTED: List<UUID> =
            listOf(
                "00000000-0000-4000-8000-00000000000A",
                "00000000-0000-4000-8000-000000000009",
                "00000000-0000-4000-8000-00000000000b",
                "A0000000-0000-4000-8000-000000000000",
                "90000000-0000-4000-8000-000000000000",
                "b0000000-0000-4000-8000-000000000000",
                "0000000a-0000-4000-8000-000000000000",
                "00000009-0000-4000-8000-000000000000",
                "00000000-a000-4000-8000-000000000000",
                "00000000-9000-4000-8000-000000000000",
                "00000000-0000-4000-F000-000000000000",
                "00000000-0000-4000-8000-F00000000000",
                "00000000-0000-4000-8000-100000000000",
                "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
                "ffffffff-ffff-4fff-bfff-fffffffffffe",
                "00000000-0000-0000-0000-000000000000",
            ).map(UUID::fromString) + List(16) { UUID.randomUUID() }
    }
}
