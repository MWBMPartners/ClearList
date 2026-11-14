package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.BillEntity
import com.mwbm.clearlist.core.database.entity.BillLineEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.snapshot
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.BalanceMath
import com.mwbm.clearlist.core.featureslogic.BalanceParty
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.SettleUp
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * Personal bills on Room (holiday plan M7 §1.5-§1.6, §8.3): the rows round-trip through [BillSnapshot], read rows older
 * or newer builds wrote without failing, keep the newest of two writes of one claim, ignore orphaned claims, and outlive
 * their list; and [RoomBillStore] applies the same rules as the shared store. Ports of iOS `BillModelTests`
 * (ClearlistTests/BillModelTests.swift), under the same names.
 */
@RunWith(AndroidJUnit4::class)
class RoomBillStoreTest : DatabaseTest() {
    private val unit = BillMath.PARTS_PER_UNIT
    private var clock: Instant = T0
    private val store get() = RoomBillStore(db) { clock }

    /** A personal bill: "Pasta" 12.00 and 2 × "Wine" 30.00, You and Sam, You paid. */
    private suspend fun makeBill(
        store: RoomBillStore,
        listId: UUID? = null,
    ): BillSnapshot {
        val draft =
            BillDraft(
                currency = "GBP",
                merchant = "  Dishoom  ",
                billDate = "2026-11-07",
                lines =
                    listOf(
                        BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200),
                        BillDraft.Line(name = "Wine", quantity = 2, unitPriceMinor = 1500, totalMinor = 3000),
                    ),
                service = BillMath.Extra(420, BillSplit.EQUAL),
            )
        return store.create(draft, listId, listOf(BillPerson.Me, BillPerson.Guest("Sam")), BillPerson.Me, BillMode.ONE_PAID)
    }

    /** [value], which must be there. */
    private fun <T> present(value: T?): T = checkNotNull(value)

    private inline fun <reified T : BillStoreError> refuses(block: () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue("expected ${T::class.simpleName}, was $error", error is T)
    }

    @Test
    fun `personal bills round trip through snapshots`() =
        runTest {
            val store = store
            val list = UUID.randomUUID()
            val bill = makeBill(store, list)
            assertEquals("Text is trimmed and bounded before it's stored", "Dishoom", bill.merchant)
            assertEquals(listOf(BillSnapshot.Participant.Kind.Me, BillSnapshot.Participant.Kind.Guest), bill.participants.map { it.kind })
            assertEquals("Sam", bill.participants[1].name)
            assertEquals(bill.participants[0].id, bill.payerParticipantId)

            val you = bill.participants[0].id
            val sam = bill.participants[1].id
            val pasta = bill.lines[0].id
            val wine = bill.lines[1].id
            store.setClaims(listOf(BillMath.Claim(pasta, you, unit), BillMath.Claim(wine, sam, 2 * unit)), bill.id)

            val record = present(db.billDao().bill(bill.id))
            val snapshot = record.snapshot()
            assertEquals(bill.id, snapshot.id)
            assertEquals(list, snapshot.listId)
            assertEquals("GBP", snapshot.currency)
            assertEquals("2026-11-07", snapshot.billDate)
            assertEquals(BillMode.ONE_PAID, snapshot.mode)
            assertEquals("Lines read back in step order", listOf("Pasta", "Wine"), snapshot.lines.map { it.name })
            assertEquals(1500L, snapshot.lines[1].unitPriceMinor)
            assertEquals(2L, snapshot.lines[1].quantity)
            assertEquals(BillMath.Extra(420, BillSplit.EQUAL), snapshot.service)
            assertEquals(setOf(BillMath.Claim(pasta, you, unit), BillMath.Claim(wine, sam, 2 * unit)), snapshot.claims.toSet())
            val result = present(snapshot.result)
            assertEquals(1200L + 210, result.shares[you]?.total)
            assertEquals(3000L + 210, result.shares[sam]?.total)
            assertEquals(0L, result.unclaimed.total)

            // Writing the snapshot back changes nothing, and the store reads what Room holds.
            store.update(snapshot)
            val reread = present(store.bill(bill.id))
            assertEquals(snapshot, reread.copy(updatedAt = snapshot.updatedAt))
            assertEquals(listOf(bill.id), store.bills(list).map { it.id })
            assertEquals(listOf(bill.id), store.allBills().map { it.id })
            assertEquals(listOf(bill.id), store.observeAllBills().first().map { it.id })
            assertEquals(1, store.observeBillCount().first())
            assertEquals(reread, store.observeBill(bill.id).first())
            assertEquals(
                2,
                db
                    .billDao()
                    .bill(bill.id)
                    ?.claims
                    ?.size,
            )
        }

    @Test
    fun `unknown stored values decode safely`() =
        runTest {
            // A row as an older (or a newer) build may have left it: defaults everywhere, values this build doesn't know,
            // and a claim whose line and participant don't exist. Nothing fails; an unknown status is read-only.
            val id = UUID.randomUUID()
            val line = UUID.randomUUID()
            db.billDao().save(
                BillEntity(id = id, status = "settled", mode = "split_by_magic", serviceSplit = "by_weight", source = "voice"),
                listOf(BillLineEntity(id = line, billId = id)),
                emptyList(),
                listOf(BillClaimEntity(UUID.randomUUID(), UUID.randomUUID(), id, unit.toInt())),
            )

            val snapshot = present(store.bill(id))
            assertEquals(BillStatus.CLOSED, snapshot.status)
            assertFalse(snapshot.isOpen)
            assertEquals(BillMode.ONE_PAID, snapshot.mode)
            assertEquals(BillSplit.PRO_RATA, snapshot.service.split)
            assertEquals(BillSource.MANUAL, snapshot.source)
            assertEquals("GBP", snapshot.currency)
            assertNull(snapshot.merchant)
            assertNull(snapshot.listId)
            assertTrue("A claim without its line and participant is ignored", snapshot.claims.isEmpty())
            assertEquals(1, snapshot.lines.size)
            assertEquals(1L, snapshot.lines[0].quantity)
            present(snapshot.result)

            refuses<BillStoreError.Closed> { store.addLine(BillDraft.Line(name = "Tea", totalMinor = 300), id) }
            refuses<BillStoreError.Forbidden> { store.reopen(id) }
            store.close(id)
            assertEquals(
                "A status this build doesn't know is never overwritten",
                "settled",
                db
                    .billDao()
                    .bill(id)
                    ?.bill
                    ?.status,
            )
        }

    @Test
    fun `duplicate claims keep the newest`() =
        runTest {
            val store = store
            val bill = makeBill(store)
            val you = bill.participants[0].id
            val wine = bill.lines[1].id
            // Two writes of one claim (iOS: two devices' records that CloudKit kept; Room keys the pair, so the later one
            // replaces the first).
            for ((parts, age) in listOf(unit to -60L, 2 * unit to -5L)) {
                db.billDao().upsertClaims(listOf(BillClaimEntity(wine, you, bill.id, parts.toInt(), T0.plusSeconds(age))))
            }

            assertEquals(listOf(BillMath.Claim(wine, you, 2 * unit)), present(store.bill(bill.id)).claims)
            // The next write keeps one record for the pair, as it was.
            store.setClaim(unit, bill.lines[0].id, bill.participants[1].id, bill.id)
            val claims = present(db.billDao().bill(bill.id)).claims.filter { it.lineId == wine && it.participantId == you }
            assertEquals(listOf(2 * unit.toInt()), claims.map { it.parts })
            assertEquals(T0.plusSeconds(-5), claims.single().updatedAt)
        }

    @Test
    fun `orphaned claims are ignored`() =
        runTest {
            val store = store
            val bill = makeBill(store)
            val sam = bill.participants[1].id
            val wine = bill.lines[1].id
            store.setClaim(unit, wine, sam, bill.id)
            store.setClaim(unit, bill.lines[0].id, sam, bill.id)

            // The line went, its claim stayed (as when another device deleted only the line).
            val rows = present(db.billDao().bill(bill.id))
            db.billDao().save(rows.bill, rows.lines.filter { it.id != wine }, rows.participants, rows.claims)

            val snapshot = present(store.bill(bill.id))
            assertEquals(listOf(BillMath.Claim(bill.lines[0].id, sam, unit)), snapshot.claims)
            assertEquals(
                1200L,
                snapshot.result
                    ?.shares
                    ?.get(sam)
                    ?.items,
            )
            // The next write prunes it.
            store.update(snapshot)
            assertEquals(listOf(bill.lines[0].id), present(db.billDao().bill(bill.id)).claims.map { it.lineId })
        }

    @Test
    fun `deleting a list keeps its bills`() =
        runTest {
            val list = ClearList(name = "Dinner")
            db.clearListDao().upsert(list.toEntity())
            val store = store
            val bill = makeBill(store, list.id)

            db.clearListDao().delete(PERSONAL_SCOPE, list.id)

            assertEquals("Personal bills stay under Receipts ▸ Bills (decision D14)", listOf(bill.id), store.allBills().map { it.id })
            assertEquals(list.id, store.bill(bill.id)?.listId)
            assertEquals(
                2,
                db
                    .billDao()
                    .bill(bill.id)
                    ?.lines
                    ?.size,
            )
        }

    @Test
    fun `personal bills apply the shared rules`() =
        runTest {
            val store = store
            val bill = makeBill(store)
            val you = bill.participants[0].id
            val sam = bill.participants[1].id
            val pasta = bill.lines[0].id
            val wine = bill.lines[1].id

            // A line never holds more than all of it.
            store.setClaim(unit, wine, sam, bill.id)
            val claimed = runCatching { store.setClaim(2 * unit, wine, you, bill.id) }.exceptionOrNull()
            assertEquals(BillStoreError.Claimed("Wine"), claimed)
            // Its quantity can't drop below what's claimed.
            store.setClaim(unit, wine, you, bill.id)
            val wineLine = present(store.bill(bill.id)?.line(wine)).copy(quantity = 1)
            assertEquals(BillStoreError.UnclaimFirst("Wine"), runCatching { store.updateLine(wineLine, bill.id) }.exceptionOrNull())
            // The payer stays; "You" can't be removed from a personal bill.
            refuses<BillStoreError.Forbidden> { store.removeParticipant(you, bill.id) }
            store.update(present(store.bill(bill.id)).copy(payerParticipantId = sam))
            refuses<BillStoreError.ChoosePayerFirst> { store.removeParticipant(sam, bill.id) }
            // Bounds: a guest's name is cut to 60, and more than 1,000,000,000 is too large.
            val guest = store.addParticipant(BillPerson.Guest("é".repeat(80)), bill.id)
            assertEquals(
                ServerBounds.BILL_GUEST_NAME_LENGTH,
                store
                    .bill(bill.id)
                    ?.participant(guest)
                    ?.name
                    ?.length,
            )
            refuses<BillStoreError.TooLarge> {
                store.addLine(
                    BillDraft.Line(name = "Caviar", totalMinor = ServerBounds.BILL_MAX_MINOR),
                    bill.id,
                )
            }
            // Members are for shared bills only.
            refuses<BillStoreError.Forbidden> { store.addParticipant(BillPerson.Member("someone"), bill.id) }
            // A closed bill changes only by reopening it.
            clock = T0.plusSeconds(90)
            store.close(bill.id)
            assertEquals(false, store.bill(bill.id)?.isOpen)
            assertEquals(T0.plusSeconds(90), store.bill(bill.id)?.closedAt)
            refuses<BillStoreError.Closed> { store.setClaim(0, pasta, you, bill.id) }
            refuses<BillStoreError.Closed> { store.removeLine(pasta, bill.id) }
            store.reopen(bill.id)
            store.setClaim(unit, pasta, you, bill.id)
            assertEquals(unit, store.bill(bill.id)?.parts(you, pasta))
            // Hard-deleted, with its lines, people and claims.
            store.delete(bill.id)
            assertNull(db.billDao().bill(bill.id))
            assertTrue(db.billDao().allBills().isEmpty())
        }

    @Test
    fun `personal settlements are recorded without UI`() =
        runTest {
            val store = store
            val bill = makeBill(store)
            val id =
                store.addSettlement(
                    BillSettlementSnapshot.Party.Guest(" Sam "),
                    BillSettlementSnapshot.Party.Me,
                    1710,
                    "gbp",
                    null,
                    bill.id,
                )
            val settlement = store.settlements(null).first()
            assertEquals(id, settlement.id)
            assertEquals(BillSettlementSnapshot.Party.Guest("Sam"), settlement.from)
            assertEquals(BillSettlementSnapshot.Party.Me, settlement.to)
            assertEquals(1710L, settlement.amountMinor)
            assertEquals("GBP", settlement.currency)
            assertEquals(bill.id, settlement.billId)
            refuses<BillStoreError.TooLarge> {
                store.addSettlement(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Jo"), 0, "GBP", null, null)
            }
            store.deleteSettlement(id)
            assertTrue(store.settlements(null).isEmpty())
        }

    /**
     * iOS QuickExpenseTests.aPersonalExpenseIsSavedClosed: one write, closed, "You" on it; an edit keeps who stays, rewrites the
     * shares and stays closed; only an expense is edited as one; members don't exist on personal bills.
     */
    @Test
    fun `a personal expense is saved closed`() =
        runTest {
            val store = store
            val list = UUID.randomUUID()
            val taxi =
                QuickExpense(
                    "Taxi",
                    3000,
                    "GBP",
                    "2026-11-12",
                    BillPerson.Me,
                    listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")),
                    null,
                )
            val bill = store.createExpense(taxi, list)
            assertFalse(bill.isOpen)
            assertEquals(T0, bill.closedAt)
            assertEquals(BillSource.EXPENSE, bill.source)
            assertEquals(list, bill.listId)
            assertEquals(listOf(3000L), bill.lines.map { it.totalMinor })
            assertEquals(listOf(1L), bill.lines.map { it.quantity })
            assertEquals("Taxi", bill.merchant)
            assertEquals(
                listOf(BillSnapshot.Participant.Kind.Me, BillSnapshot.Participant.Kind.Guest, BillSnapshot.Participant.Kind.Guest),
                bill.participants.map { it.kind },
            )
            assertEquals(bill.participants[0].id, bill.payerParticipantId)
            assertEquals(listOf(240_240L, 240_240L, 240_240L), bill.claims.map { it.parts })
            assertEquals("One write", 1, store.allBills().size)
            val ledger = BalanceMath.ledger(store.bills(list), emptyList())
            assertEquals(2000L, ledger.nets["GBP"]?.get(PartyKey.ME))
            assertEquals(-1000L, ledger.nets["GBP"]?.get(PartyKey.guest("Sam")))

            // An edit keeps who stays, rewrites the shares, and stays closed.
            val edited = taxi.copy(people = listOf(BillPerson.Me, BillPerson.Guest("Sam")), weights = listOf(1, 3))
            store.updateExpense(edited, bill.id)
            val after = store.bill(bill.id)!!
            assertFalse(after.isOpen)
            assertEquals(bill.participants.take(2).map { it.id }, after.participants.map { it.id })
            assertEquals(bill.lines[0].id, after.lines[0].id)
            assertEquals(2250L, BillMath.split(after.input)!!.shares[after.participants[1].id]?.total)

            // A bill that isn't an expense isn't edited as one; members don't exist on personal bills; nothing too large.
            val scanned = store.create(BillDraft(currency = "GBP"), list, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
            refuses<BillStoreError.Forbidden> { store.updateExpense(edited, scanned.id) }
            refuses<BillStoreError.Forbidden> {
                store.createExpense(
                    taxi.copy(people = listOf(BillPerson.Me, BillPerson.Member("x"))),
                    list,
                )
            }
            refuses<BillStoreError.TooLarge> { store.createExpense(taxi.copy(amountMinor = 0), list) }
        }

    /** iOS QuickExpenseTests.aPayerOutsideTheSplitOwesNothing, the personal half: the same, "You" on every bill, last. */
    @Test
    fun `a payer outside the split owes nothing on a personal bill`() =
        runTest {
            val store = store
            val tickets =
                QuickExpense(
                    "Tickets",
                    3000,
                    "GBP",
                    "2026-11-12",
                    BillPerson.Guest("Sam"),
                    listOf(BillPerson.Guest("Alex"), BillPerson.Guest("Jo")),
                    null,
                )
            val personal = store.createExpense(tickets, null)
            assertEquals(
                listOf(
                    BillSnapshot.Participant.Kind.Guest,
                    BillSnapshot.Participant.Kind.Guest,
                    BillSnapshot.Participant.Kind.Guest,
                    BillSnapshot.Participant.Kind.Me,
                ),
                personal.participants.map { it.kind },
            )
            assertEquals(3, personal.participants.last().position)
            val ledger = BalanceMath.ledger(listOf(personal), emptyList())
            assertEquals(3000L, ledger.nets["GBP"]?.get(PartyKey.guest("Sam")))
            assertNull(ledger.nets["GBP"]?.get(PartyKey.ME))
        }

    /**
     * iOS BillModelTests.settlementGroupFieldsRoundTripThroughSwiftData, through the store: a converted settle-up's rows share a
     * group and its paid fields, always confirmed and counted at once; chunks past 10^9 are one group with no paid fields; a
     * payment is taken back whole and brought back under its own ids; rows the server would refuse are refused here too.
     */
    @Test
    fun `a payment is recorded whole, taken back and restored`() =
        runTest {
            val store = store
            val list = UUID.randomUUID()
            val group = UUID.randomUUID()
            val converted =
                SettlementPlan(
                    listOf(
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest(" Sam "), 2340, "GBP"),
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 1000, "EUR"),
                    ),
                    group,
                    SettlementPlan.Paid(1504, "GBP", "2026-11-12"),
                )
            val ids = store.record(converted, list)
            val shown = store.settlements(list)
            assertEquals(ids.toSet(), shown.map { it.id }.toSet())
            assertTrue(shown.all { it.status == BillSettlementStatus.CONFIRMED && it.groupId == group && it.paidMinor == 1504L })
            assertTrue(shown.any { it.from == BillSettlementSnapshot.Party.Me && it.to == BillSettlementSnapshot.Party.Guest("Sam") })
            assertTrue("Counted at once", BalanceMath.ledger(emptyList(), shown).pending.isEmpty())
            // Chunks past 10^9: one group, no paid fields; one row: no group.
            val jo = PartyKey.guest("Jo")
            val chunks =
                SettleUp.plan(
                    BalanceRow("GBP", jo, PartyKey.ME, 1_500_000_000),
                    1_500_000_000,
                    mapOf(jo to BalanceParty(jo, BalanceParty.Kind.Guest, "Jo")),
                )!!
            store.record(chunks, null)
            val unlisted = store.settlements(null)
            assertEquals(2, unlisted.size)
            assertEquals(1, unlisted.mapNotNull { it.groupId }.toSet().size)
            assertTrue(unlisted.all { it.paidMinor == null })
            store.record(
                SettlementPlan(
                    listOf(SettlementPlan.Row(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Jo"), 5, "GBP")),
                    UUID.randomUUID(),
                    null,
                ),
                null,
            )
            assertTrue(store.settlements(null).any { it.amountMinor == 5L && it.groupId == null })
            // Remove takes the whole payment; restore brings it back under its own ids and fields.
            assertTrue(store.canRemove(shown) && store.canRestore(shown))
            store.remove(listOf(shown[0]))
            assertTrue(store.settlements(list).isEmpty())
            store.restore(shown)
            val back = store.settlements(list)
            assertEquals(ids.toSet(), back.map { it.id }.toSet())
            assertTrue(back.all { it.groupId == group && it.fxDate == "2026-11-12" })
            // Rows the server would refuse are refused here: a former member, more than 20 rows, members.
            refuses<BillStoreError.PaymentRefused> {
                store.record(
                    SettlementPlan(
                        listOf(SettlementPlan.Row(BillSettlementSnapshot.Party.Former, BillSettlementSnapshot.Party.Me, 1, "GBP")),
                        null,
                        null,
                    ),
                    null,
                )
            }
            refuses<BillStoreError.PaymentTooLarge> {
                store.record(
                    SettlementPlan(
                        List(
                            21,
                        ) { SettlementPlan.Row(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Jo"), 1, "GBP") },
                        null,
                        null,
                    ),
                    null,
                )
            }
            refuses<BillStoreError.Forbidden> {
                store.record(
                    SettlementPlan(
                        listOf(SettlementPlan.Row(BillSettlementSnapshot.Party.Member("x"), BillSettlementSnapshot.Party.Me, 1, "GBP")),
                        null,
                        null,
                    ),
                    null,
                )
            }
            assertEquals("Nothing written for a refused plan", 3, store.settlements(null).size)
        }

    /**
     * The M8 milestone review: personal payments have a flow of their own, so a Balances screen and a list's More menu see a payment
     * recorded, taken back or brought back on any screen (Settle Up's view model holds another environment instance); and M7's
     * one-row delete takes a payment back whole, as [RoomBillStore.remove] does.
     */
    @Test
    fun `personal payments are observed as they change, and a payment is deleted whole`() =
        runTest {
            val store = store
            val list = UUID.randomUUID()
            assertTrue(store.observeSettlements().first().isEmpty())
            val converted =
                SettlementPlan(
                    listOf(
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Sam"), 2340, "GBP"),
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 1000, "EUR"),
                    ),
                    UUID.randomUUID(),
                    SettlementPlan.Paid(1504, "GBP", "2026-11-12"),
                )
            val ids = store.record(converted, list)
            assertEquals(
                ids.toSet(),
                store
                    .observeSettlements()
                    .first()
                    .map { it.id }
                    .toSet(),
            )
            val shown = store.settlements(list)
            store.remove(listOf(shown[0]))
            assertTrue(store.observeSettlements().first().isEmpty())
            store.restore(shown)
            assertEquals(
                ids.toSet(),
                store
                    .observeSettlements()
                    .first()
                    .map { it.id }
                    .toSet(),
            )
            // An unlisted payment shows in the flow too, with its own list (none).
            val single =
                store.addSettlement(
                    BillSettlementSnapshot.Party.Guest("Jo"),
                    BillSettlementSnapshot.Party.Me,
                    500,
                    "GBP",
                    null,
                    null,
                )
            assertEquals(
                listOf<UUID?>(null),
                store
                    .observeSettlements()
                    .first()
                    .filter { it.id == single }
                    .map { it.listId },
            )
            // M7's one-row delete of one row of the group takes all of it; the single payment stays.
            store.deleteSettlement(ids[1])
            assertEquals(listOf(single), store.observeSettlements().first().map { it.id })
        }
}
