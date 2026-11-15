package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BillRules
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.snapshot
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * iOS `BillRuntimeTests.personalBillsAndExpensesKeepTheirOrder` on Room: places by position and claims by line then place as
 * the store reads them, and a quick expense's places and claims in the same orders. Not carried over: iOS's two claim records
 * for one pair (two devices through CloudKit, where the later id string wins a tie): Room holds one claim per (line, person),
 * keyed by the pair, so there is no second record to order.
 */
@RunWith(AndroidJUnit4::class)
class RoomBillOrderPortTest : DatabaseTest() {
    private val unit = BillMath.PARTS_PER_UNIT
    private val crafted: List<UUID> =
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
        ).map(UUID::fromString)

    private fun byPosition(people: List<BillSnapshot.Participant>) = people.sortedWith(compareBy({ it.position }, { it.id.toString() }))

    private fun lines(lines: List<BillSnapshot.Line>) = lines.sortedWith(compareBy({ it.position }, { it.id.toString() }))

    private fun claims(claims: List<BillMath.Claim>) =
        claims.sortedWith(compareBy({ it.lineId.toString() }, { it.participantId.toString() }))

    @Test
    fun `personal bills and expenses keep their order`() =
        runTest {
            val store = RoomBillStore(db) { T0 }
            val draft =
                BillDraft(
                    currency = "GBP",
                    lines =
                        crafted.take(6).mapIndexed {
                            index,
                            id,
                            ->
                            BillDraft.Line(id = id, name = "L$index", quantity = 1, totalMinor = 100)
                        },
                )
            val made =
                store.create(
                    draft,
                    null,
                    listOf(BillPerson.Me) + List(9) { BillPerson.Guest("G$it") },
                    BillPerson.Me,
                    BillMode.ONE_PAID,
                )
            // Positions that tie, as two devices left them.
            val record = checkNotNull(db.billDao().bill(made.id))
            db.billDao().upsertParticipants(record.participants.mapIndexed { index, person -> person.copy(position = index % 2) })
            db.billDao().upsertLines(record.lines.mapIndexed { index, line -> line.copy(position = index % 2) })
            val lineIds = made.lines.map { it.id }
            val peopleIds = made.participants.map { it.id }
            val time = Instant.ofEpochSecond(1_794_480_000)
            val rows =
                lineIds.take(3).flatMap { line ->
                    peopleIds.map { person -> BillClaimEntity(line, person, made.id, unit.toInt(), time) }
                } + BillClaimEntity(lineIds[5], peopleIds[0], made.id, unit.toInt(), time)
            db.billDao().upsertClaims(rows)
            val read = checkNotNull(db.billDao().bill(made.id)).snapshot()
            assertTrue(read.participants.size == 10 && read.participants == byPosition(read.participants))
            assertEquals(lines(read.lines), read.lines)
            assertTrue(read.claims.size == 31 && read.claims == claims(read.claims))
            store.setClaim(unit, lineIds[4], peopleIds[1], made.id)
            val kept =
                checkNotNull(
                    db.billDao().bill(made.id),
                ).claims.filter { it.lineId == lineIds[5] && it.participantId == peopleIds[0] }
            assertEquals("One record for the pair", 1, kept.size)

            // A quick expense over a bill whose places share positions: each keeps its place.
            val over =
                BillSnapshot(
                    id = UUID.randomUUID(),
                    participants =
                        listOf(BillSnapshot.Participant(crafted[3], BillSnapshot.Participant.Kind.Me, null, 0)) +
                            crafted.take(9).drop(1).mapIndexedNotNull { index, id ->
                                if (id ==
                                    crafted[3]
                                ) {
                                    null
                                } else {
                                    BillSnapshot.Participant(
                                        id,
                                        BillSnapshot.Participant.Kind.Guest,
                                        "G$index",
                                        index % 2,
                                    )
                                }
                            },
                )
            val guests = over.participants.mapNotNull { it.name }
            val expense =
                QuickExpense(
                    "Taxi",
                    1000,
                    "GBP",
                    "2026-11-12",
                    BillPerson.Me,
                    listOf(BillPerson.Me) + guests.map { BillPerson.Guest(it) },
                    null,
                )
            val made2 =
                BillRules.expense(expense, over, place = { person ->
                    when (person) {
                        BillPerson.Me -> BillRules.Place(BillPerson.Me, BillSnapshot.Participant.Kind.Me, null)
                        is BillPerson.Guest -> BillRules.Place(person, BillSnapshot.Participant.Kind.Guest, person.name)
                        is BillPerson.Member -> null
                    }
                })
            assertTrue(made2.participants.size == over.participants.size && made2.participants == byPosition(made2.participants))
            assertTrue(made2.claims.size == over.participants.size && made2.claims == claims(made2.claims))
        }
}
