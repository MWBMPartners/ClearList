package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.BillEntity
import com.mwbm.clearlist.core.database.entity.BillLineEntity
import com.mwbm.clearlist.core.database.entity.BillParticipantEntity
import com.mwbm.clearlist.core.database.entity.BillSettlementEntity
import com.mwbm.clearlist.core.database.entity.snapshot
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSplit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Personal bills' rows on Room (holiday plan M7 §1.6, §8.3): [com.mwbm.clearlist.core.database.dao.BillDao]. */
@RunWith(AndroidJUnit4::class)
class BillDaoTest : DatabaseTest() {
    private val unit = BillMath.PARTS_PER_UNIT.toInt()

    private val bill =
        BillEntity(
            id = id(1),
            listId = id(100),
            source = "scan",
            mode = "pay_at_table",
            payerParticipantId = id(21),
            currency = "KWD",
            merchant = "Café Müller 🍮",
            billDate = "2026-11-07",
            serviceMinor = 1_230,
            serviceSplit = "equal",
            tipMinor = 999_999_999,
            discountMinor = 7,
            receiptTotalMinor = 1_000_000_000,
            status = "closed",
            closedAt = T0.plusSeconds(60),
            createdAt = T0,
            updatedAt = T0.plusNanos(1),
        )
    private val lines =
        listOf(
            BillLineEntity(id(11), id(1), "Peroni", 3, 550, 1_650, 0),
            BillLineEntity(id(12), id(1), "Dal", 999, null, 895, 1),
        )
    private val people =
        listOf(
            BillParticipantEntity(id(21), id(1), isMe = true, guestName = null, position = 0),
            BillParticipantEntity(id(22), id(1), isMe = false, guestName = "Sam", position = 1),
        )

    @Test
    fun `personal bills round trip`() =
        runTest {
            val dao = db.billDao()
            val claims =
                listOf(BillClaimEntity(id(11), id(21), id(1), 999 * unit, T0), BillClaimEntity(id(12), id(22), id(1), unit / 3, T0))
            dao.save(bill, lines, people, claims)

            val stored = dao.bill(id(1))!!
            assertEquals(bill, stored.bill)
            assertEquals(lines.toSet(), stored.lines.toSet())
            assertEquals(people.toSet(), stored.participants.toSet())
            assertEquals(claims.toSet(), stored.claims.toSet())
            val snapshot = stored.snapshot()
            assertEquals(listOf("Peroni", "Dal"), snapshot.lines.map { it.name })
            assertEquals(
                listOf(BillSnapshot.Participant.Kind.Me, BillSnapshot.Participant.Kind.Guest),
                snapshot.participants.map { it.kind },
            )
            assertEquals(BillMath.Extra(1_230, BillSplit.EQUAL), snapshot.service)
            assertEquals(1_000_000_000L, snapshot.receiptTotalMinor)
            assertEquals(false, snapshot.isOpen)
            assertEquals(listOf(id(1)), dao.observeBills(id(100)).first().map { it.bill.id })
            assertEquals(listOf(id(1)), dao.allBills().map { it.bill.id })
            assertEquals(emptyList<Any>(), dao.bills(id(101)))

            // Saving again keeps exactly what's given.
            dao.save(bill.copy(merchant = null), lines.take(1), people, claims.take(1))
            val again = dao.bill(id(1))!!
            assertNull(again.bill.merchant)
            assertEquals(lines.take(1), again.lines)
            assertEquals(claims.take(1), again.claims)

            // A settlement is its own row.
            val settlement =
                BillSettlementEntity(
                    id(31),
                    null,
                    id(1),
                    fromIsMe = false,
                    fromName = "Sam",
                    toIsMe = true,
                    amountMinor = 1_710,
                    createdAt = T0,
                )
            dao.upsertSettlement(settlement)
            assertEquals(listOf(settlement), dao.settlements())

            // Deleting the bill takes its lines, people and claims; settlements keep their own rows.
            assertEquals(1, dao.deleteBill(id(1)))
            assertNull(dao.bill(id(1)))
            assertEquals(null, dao.observeBill(id(1)).first())
            assertEquals(listOf(settlement), dao.settlements())
            assertEquals(1, dao.deleteSettlement(id(31)))
        }

    @Test
    fun `claims are keyed by line and participant`() =
        runTest {
            val dao = db.billDao()
            dao.save(bill, lines, people, emptyList())
            dao.upsertClaims(listOf(BillClaimEntity(id(11), id(21), id(1), unit, T0)))
            dao.upsertClaims(listOf(BillClaimEntity(id(11), id(21), id(1), 2 * unit, T0.plusSeconds(5))))
            dao.upsertClaims(listOf(BillClaimEntity(id(11), id(22), id(1), unit, T0)))
            val claims = dao.bill(id(1))!!.claims.sortedBy { it.participantId.toString() }
            assertEquals(listOf(2 * unit, unit), claims.map { it.parts })
            assertEquals(T0.plusSeconds(5), claims[0].updatedAt)
            // A claim of nothing, or on a line or person that has gone, doesn't count.
            dao.upsertClaims(listOf(BillClaimEntity(id(12), id(22), id(1), 0, T0), BillClaimEntity(id(19), id(22), id(1), unit, T0)))
            assertEquals(
                listOf(BillMath.Claim(id(11), id(21), 2L * unit), BillMath.Claim(id(11), id(22), unit.toLong())),
                dao.bill(id(1))!!.snapshot().claims,
            )
        }

    /**
     * M8 §2.6 (ports iOS `settlementGroupFieldsRoundTripThroughSwiftData`'s mapping): four optional columns on a settlement, read
     * back by `snapshot()`; the paid fields only all together and only with a group; personal settlements are always confirmed.
     */
    @Test
    fun `settlement group fields round trip`() =
        runTest {
            val dao = db.billDao()
            val converted =
                listOf(
                    BillSettlementEntity(
                        id(41),
                        id(100),
                        null,
                        fromIsMe = true,
                        toName = "Sam",
                        amountMinor = 2_340,
                        createdAt = T0,
                        groupId = id(90),
                        paidAmountMinor = 1_504,
                        paidCurrency = "GBP",
                        fxDate = "2026-11-12",
                    ),
                    BillSettlementEntity(
                        id(42),
                        id(100),
                        null,
                        fromName = "Sam",
                        toIsMe = true,
                        amountMinor = 1_000,
                        currency = "EUR",
                        createdAt = T0.plusSeconds(1),
                        groupId = id(90),
                        paidAmountMinor = 1_504,
                        paidCurrency = "GBP",
                        fxDate = "2026-11-12",
                    ),
                )
            dao.upsertSettlements(converted)
            assertEquals(converted.toSet(), dao.settlements().toSet())
            val shown = dao.settlements().map { it.snapshot() }
            assertTrue(
                shown.all { it.groupId == id(90) && it.paidMinor == 1_504L && it.paidCurrency == "GBP" && it.fxDate == "2026-11-12" },
            )
            assertTrue("Personal settlements are always confirmed", shown.all { it.status == BillSettlementStatus.CONFIRMED })
            // Paid fields without a group don't read; a group without all three paid fields reads without any.
            assertNull(converted[0].copy(groupId = null).snapshot().paidMinor)
            assertNull(converted[0].copy(fxDate = null).snapshot().paidMinor)
            assertEquals(id(90), converted[0].copy(fxDate = null).snapshot().groupId)
            // A payment taken back whole: these rows and the rest of their groups.
            assertEquals(2, dao.deleteSettlements(listOf(id(41)), listOf(id(90))))
            assertTrue(dao.settlements().isEmpty())
        }
}
