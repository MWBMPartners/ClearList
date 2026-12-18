package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.BillRules
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.BillEntity
import com.mwbm.clearlist.core.database.entity.BillLineEntity
import com.mwbm.clearlist.core.database.entity.BillParticipantEntity
import com.mwbm.clearlist.core.database.entity.BillSettlementEntity
import com.mwbm.clearlist.core.database.entity.BillWithRows
import com.mwbm.clearlist.core.database.entity.snapshot
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/**
 * Personal bills on Room (iOS `LocalBillStore`, ServicesBillStore.swift:254-822; M7 §1.6): written at once, never sent
 * to our server, kept when their list is deleted (decision D14). The device's user manages every one of them. Each change
 * reads the bill, lets [BillRules] refuse or apply it to its snapshot, and writes the snapshot back in one transaction
 * ([BillDao.save]), as iOS's `edit` does.
 */
public class RoomBillStore(
    db: ClearlistDatabase,
    private val now: () -> Instant = Instant::now,
) : PersonalBillStore {
    private val dao = db.billDao()

    override fun observeBills(listId: UUID): Flow<List<BillSnapshot>> =
        dao.observeBills(listId).map { bills -> bills.map { it.snapshot() } }

    override fun observeBill(id: UUID): Flow<BillSnapshot?> = dao.observeBill(id).map { it?.snapshot() }

    override fun observeAllBills(): Flow<List<BillSnapshot>> = dao.observeAllBills().map { bills -> bills.map { it.snapshot() } }

    override fun observeBillCount(): Flow<Int> = dao.observeBillCount()

    override fun observeSettlements(): Flow<List<BillSettlementSnapshot>> =
        dao.observeSettlements().map { rows -> rows.map { it.snapshot() } }

    override suspend fun bills(listId: UUID): List<BillSnapshot> = dao.bills(listId).map { it.snapshot() }

    override suspend fun allBills(): List<BillSnapshot> = dao.allBills().map { it.snapshot() }

    override suspend fun bill(id: UUID): BillSnapshot? = dao.bill(id)?.snapshot()

    override suspend fun canManage(bill: BillSnapshot): Boolean = true

    override suspend fun canClaim(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean = bill.isOpen && bill.participant(participant) != null

    override fun myParticipantId(bill: BillSnapshot): UUID? =
        bill.participants.firstOrNull { it.kind == BillSnapshot.Participant.Kind.Me }?.id

    /** "You" and every guest, on an open bill (the device's user manages every personal bill; iOS `LocalBillStore.canMarkHadNone`). */
    override suspend fun canMarkHadNone(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean = bill.isOpen && BillRules.canMarkHadNone(participant, bill, myParticipantId(bill), manages = true)

    /**
     * Personal bills never carry a receipt id (grocery splits are shared-list bills, M9d §1.5); a draft's line claimants ("You" and
     * guests) are pre-filled all the same.
     */
    override suspend fun create(
        draft: BillDraft,
        listId: UUID?,
        people: List<BillPerson>,
        payer: BillPerson?,
        mode: BillMode,
    ): BillSnapshot = create(draft, listId, people, payer, mode, UUID.randomUUID(), UUID.randomUUID())

    override suspend fun createUnder(
        draft: BillDraft,
        billId: UUID,
        meId: UUID,
        mode: BillMode,
    ): BillSnapshot = create(draft, null, emptyList(), BillPerson.Me, mode, billId, meId)

    private suspend fun create(
        draft: BillDraft,
        listId: UUID?,
        people: List<BillPerson>,
        payer: BillPerson?,
        mode: BillMode,
        billId: UUID,
        meId: UUID,
    ): BillSnapshot {
        val bounded = draft.bounded()
        // "You" first and exactly once; then each guest once by name, as typed.
        val me = BillSnapshot.Participant(meId, BillSnapshot.Participant.Kind.Me, null, 0)
        val participants = mutableListOf(me)
        val guests = HashMap<String, UUID>()
        for (person in people) {
            when (person) {
                // Members exist only on shared bills.
                is BillPerson.Member -> throw BillStoreError.Forbidden()
                BillPerson.Me -> continue
                is BillPerson.Guest -> {
                    val name = BillRules.guestName(person.name) ?: continue
                    if (name in guests) continue
                    val guest = BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Guest, name, participants.size)
                    participants += guest
                    guests[name] = guest.id
                }
            }
        }
        val payerId =
            when (payer) {
                is BillPerson.Guest -> BillRules.guestName(payer.name)?.let(guests::get)
                null -> null
                else -> me.id
            }
        val created = now()
        val bill =
            BillSnapshot(
                id = billId,
                listId = listId,
                source = bounded.source,
                mode = mode,
                payerParticipantId = payerId,
                currency = bounded.currency,
                merchant = bounded.merchant,
                billDate = bounded.billDate,
                service = bounded.service,
                tip = bounded.tip,
                tax = bounded.tax,
                discount = bounded.discount,
                receiptTotalMinor = bounded.receiptTotalMinor,
                createdAt = created,
                lines =
                    bounded.lines.mapIndexed { index, line ->
                        BillSnapshot.Line(line.id, line.name, line.quantity, line.unitPriceMinor, line.totalMinor, index)
                    },
                participants = participants,
            )
        val prefilled =
            BillRules
                .prefilling(bounded, bill) { person ->
                    when (person) {
                        BillPerson.Me -> me.id
                        is BillPerson.Guest -> BillRules.guestName(person.name)?.let(guests::get)
                        is BillPerson.Member -> null
                    }
                }.bill
        BillRules.requireWithinBounds(prefilled)
        write(prefilled, stored = null, createdAt = created)
        return dao.bill(prefilled.id)?.snapshot() ?: prefilled
    }

    override suspend fun setClaims(
        claims: List<BillMath.Claim>,
        bill: UUID,
    ) {
        edit(bill) { current ->
            BillRules.requireOpen(current)
            BillRules.applyingClaims(claims, current)
        }
    }

    /** One write: a mark is the pair's claim row with no parts (`BillClaimEntity.hadNone`). */
    override suspend fun setHadNone(
        hadNone: Boolean,
        line: UUID,
        participant: UUID,
        bill: UUID,
    ) {
        val current = this.bill(bill) ?: throw BillStoreError.NotFound()
        BillRules.requireOpen(current)
        if (current.line(line) == null || current.participant(participant) == null) throw BillStoreError.NotFound()
        if (hadNone && !BillRules.canMarkHadNone(participant, current, myParticipantId(current), manages = true)) {
            throw BillStoreError.Forbidden()
        }
        if (BillRules.hasHadNone(hadNone, line, participant, current)) return
        edit(bill) { BillRules.settingHadNone(hadNone, line, participant, it) }
    }

    override suspend fun update(bill: BillSnapshot) {
        edit(bill.id) { current ->
            BillRules.requireOpen(current)
            var updated = BillRules.header(bill, current)
            val payer = updated.payerParticipantId
            if (payer != null && updated.participant(payer) == null) updated = updated.copy(payerParticipantId = current.payerParticipantId)
            BillRules.requireWithinBounds(updated)
            updated
        }
    }

    override suspend fun addParticipant(
        person: BillPerson,
        bill: UUID,
    ): UUID {
        var added = UUID.randomUUID()
        edit(bill) { current ->
            BillRules.requireOpen(current)
            val position = BillRules.nextPosition(current.participants.map { it.position })
            val updated =
                when (person) {
                    BillPerson.Me -> {
                        current.participants.firstOrNull { it.kind == BillSnapshot.Participant.Kind.Me }?.let {
                            added = it.id
                            return@edit current
                        }
                        current.copy(
                            participants =
                                current.participants + BillSnapshot.Participant(added, BillSnapshot.Participant.Kind.Me, null, position),
                        )
                    }
                    is BillPerson.Guest -> {
                        val name = BillRules.guestName(person.name) ?: throw BillStoreError.NotFound()
                        current.copy(
                            participants =
                                current.participants + BillSnapshot.Participant(added, BillSnapshot.Participant.Kind.Guest, name, position),
                        )
                    }
                    is BillPerson.Member -> throw BillStoreError.Forbidden()
                }
            BillRules.requireWithinBounds(updated)
            updated
        }
        return added
    }

    override suspend fun removeParticipant(
        participant: UUID,
        bill: UUID,
    ) {
        edit(bill) { current ->
            BillRules.requireOpen(current)
            val person = current.participant(participant) ?: throw BillStoreError.NotFound()
            // "You" stays on a personal bill.
            if (person.kind == BillSnapshot.Participant.Kind.Me) throw BillStoreError.Forbidden()
            if (current.payerParticipantId == participant) throw BillStoreError.ChoosePayerFirst()
            current.copy(
                participants = current.participants.filter { it.id != participant },
                claims = current.claims.filter { it.participantId != participant },
                hadNone = current.hadNone.filterTo(LinkedHashSet()) { it.participantId != participant },
            )
        }
    }

    override suspend fun addLine(
        line: BillDraft.Line,
        bill: UUID,
    ): UUID {
        edit(bill) { current ->
            BillRules.requireOpen(current)
            val new =
                BillSnapshot.Line(
                    line.id,
                    line.name,
                    line.quantity,
                    line.unitPriceMinor,
                    line.totalMinor,
                    BillRules.nextPosition(current.lines.map { it.position }),
                )
            val bounded = BillRules.boundedLine(new) ?: throw BillStoreError.NotFound()
            val updated = current.copy(lines = current.lines + bounded)
            BillRules.requireWithinBounds(updated)
            updated
        }
        return line.id
    }

    override suspend fun updateLine(
        line: BillSnapshot.Line,
        bill: UUID,
    ) {
        edit(bill) { current ->
            BillRules.requireOpen(current)
            if (current.line(line.id) == null) throw BillStoreError.NotFound()
            val bounded = BillRules.boundedLine(line) ?: throw BillStoreError.NotFound()
            BillRules.requireQuantityHoldsClaims(bounded, current)
            val updated = current.copy(lines = BillSnapshot.sortedLines(current.lines.map { if (it.id == line.id) bounded else it }))
            BillRules.requireWithinBounds(updated)
            updated
        }
    }

    override suspend fun removeLine(
        line: UUID,
        bill: UUID,
    ) {
        edit(bill) { current ->
            BillRules.requireOpen(current)
            if (current.line(line) == null) throw BillStoreError.NotFound()
            current.copy(
                lines = current.lines.filter { it.id != line },
                claims = current.claims.filter { it.lineId != line },
                hadNone = current.hadNone.filterTo(LinkedHashSet()) { it.lineId != line },
            )
        }
    }

    override suspend fun close(bill: UUID) {
        edit(bill) { current ->
            if (!current.isOpen) current else current.copy(status = BillStatus.CLOSED, closedAt = now())
        }
    }

    override suspend fun reopen(bill: UUID) {
        val stored = dao.bill(bill) ?: throw BillStoreError.NotFound()
        // An unknown stored status (a newer build's) isn't this build's to reopen.
        if (BillStatus.entries.none { it.raw == stored.bill.status }) throw BillStoreError.Forbidden()
        edit(bill) { current -> current.copy(status = BillStatus.OPEN, closedAt = null) }
    }

    /** Hard-deleted, with its lines, people and claims. */
    override suspend fun delete(bill: UUID) {
        dao.deleteBill(bill)
    }

    // Settlements

    override suspend fun settlements(listId: UUID?): List<BillSettlementSnapshot> = dao.settlements(listId).map { it.snapshot() }

    override suspend fun addSettlement(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        amountMinor: Long,
        currency: String,
        listId: UUID?,
        billId: UUID?,
        settledAt: Instant?,
    ): UUID {
        if (amountMinor !in 1..ServerBounds.BILL_MAX_MINOR || from == to) throw BillStoreError.TooLarge()

        fun side(party: BillSettlementSnapshot.Party): Pair<Boolean, String?> =
            when (party) {
                BillSettlementSnapshot.Party.Me -> true to null
                is BillSettlementSnapshot.Party.Guest -> false to BillRules.guestName(party.name)
                BillSettlementSnapshot.Party.Former -> false to null
                is BillSettlementSnapshot.Party.Member -> throw BillStoreError.Forbidden()
            }
        val (fromIsMe, fromName) = side(from)
        val (toIsMe, toName) = side(to)
        val record =
            BillSettlementEntity(
                id = UUID.randomUUID(),
                listId = listId,
                billId = billId,
                fromIsMe = fromIsMe,
                fromName = fromName,
                toIsMe = toIsMe,
                toName = toName,
                amountMinor = amountMinor,
                currency = BillDraft.validCurrency(currency) ?: "GBP",
                settledAt = settledAt,
                createdAt = now(),
            )
        dao.upsertSettlement(record)
        return record.id
    }

    /** Deletes the payment [id] is part of: the row and the rest of its group, as [remove] does (M8 milestone review). */
    override suspend fun deleteSettlement(id: UUID) {
        val group = dao.settlements().firstOrNull { it.id == id }?.groupId
        dao.deleteSettlements(listOf(id), listOfNotNull(group))
    }

    // M8: settle up and quick expenses (docs/plans/designs/M8-balances.md §2.6, §6; iOS LocalBillStore.swift:583-710)

    /**
     * Records a plan on a personal scope ([listId] null: unlisted personal bills): one settlement per row, written together, a
     * group's sharing its id and a converted one's paid fields. Always confirmed: nobody else is asked. Parties are "You" and
     * guests; nothing is written unless every row is valid.
     */
    override suspend fun record(
        plan: SettlementPlan,
        listId: UUID?,
    ): List<UUID> {
        BillRules.requireRecordable(plan)
        val group = if (plan.rows.size > 1 || plan.paid != null) plan.groupId ?: UUID.randomUUID() else null
        val time = now()
        val records =
            plan.rows.map { row ->
                fun side(party: BillSettlementSnapshot.Party): Pair<Boolean, String?> =
                    when (party) {
                        BillSettlementSnapshot.Party.Me -> true to null
                        is BillSettlementSnapshot.Party.Guest ->
                            false to
                                (BillRules.guestName(party.name) ?: throw BillStoreError.PaymentRefused())
                        BillSettlementSnapshot.Party.Former -> throw BillStoreError.PaymentRefused()
                        is BillSettlementSnapshot.Party.Member -> throw BillStoreError.Forbidden()
                    }
                val (fromIsMe, fromName) = side(row.from)
                val (toIsMe, toName) = side(row.to)
                if (fromIsMe == toIsMe && fromName == toName) throw BillStoreError.PaymentRefused()
                BillSettlementEntity(
                    id = UUID.randomUUID(),
                    listId = listId,
                    fromIsMe = fromIsMe,
                    fromName = fromName,
                    toIsMe = toIsMe,
                    toName = toName,
                    amountMinor = row.amountMinor,
                    currency = row.currency,
                    settledAt = time,
                    createdAt = time,
                    groupId = group,
                    paidAmountMinor = plan.paid?.minor,
                    paidCurrency = plan.paid?.currency,
                    fxDate = plan.paid?.fxDate,
                )
            }
        dao.upsertSettlements(records)
        return records.map { it.id }
    }

    /** The device's user records and takes back every personal payment. */
    override suspend fun canRemove(settlements: List<BillSettlementSnapshot>): Boolean = settlements.isNotEmpty()

    override suspend fun canRestore(settlements: List<BillSettlementSnapshot>): Boolean = settlements.isNotEmpty()

    /** Deletes the payment: these rows and the rest of their groups. */
    override suspend fun remove(settlements: List<BillSettlementSnapshot>) {
        dao.deleteSettlements(settlements.map { it.id }, settlements.mapNotNull { it.groupId })
    }

    /** Writes back the rows of a payment that was removed (the toast's Undo), under their own ids. */
    override suspend fun restore(settlements: List<BillSettlementSnapshot>) {
        val held = dao.settlements().mapTo(HashSet()) { it.id }
        val records =
            settlements.filter { it.id !in held }.map { settlement ->
                fun side(party: BillSettlementSnapshot.Party): Pair<Boolean, String?> =
                    when (party) {
                        BillSettlementSnapshot.Party.Me -> true to null
                        is BillSettlementSnapshot.Party.Guest -> false to party.name
                        is BillSettlementSnapshot.Party.Member, BillSettlementSnapshot.Party.Former -> false to null
                    }
                val (fromIsMe, fromName) = side(settlement.from)
                val (toIsMe, toName) = side(settlement.to)
                BillSettlementEntity(
                    id = settlement.id,
                    listId = settlement.listId,
                    billId = settlement.billId,
                    fromIsMe = fromIsMe,
                    fromName = fromName,
                    toIsMe = toIsMe,
                    toName = toName,
                    amountMinor = settlement.amountMinor,
                    currency = settlement.currency,
                    settledAt = settlement.settledAt,
                    createdAt = settlement.createdAt ?: now(),
                    groupId = settlement.groupId,
                    paidAmountMinor = settlement.paidMinor,
                    paidCurrency = settlement.paidCurrency,
                    fxDate = settlement.fxDate,
                )
            }
        dao.upsertSettlements(records)
    }

    /** How a personal bill keeps a person: "You", or a guest by their bounded name (never a member). */
    private fun place(person: BillPerson): BillRules.Place? =
        when (person) {
            BillPerson.Me -> BillRules.Place(BillPerson.Me, BillSnapshot.Participant.Kind.Me, null)
            is BillPerson.Guest ->
                BillRules.guestName(person.name)?.let {
                    BillRules.Place(BillPerson.Guest(it), BillSnapshot.Participant.Kind.Guest, it)
                }
            is BillPerson.Member -> null
        }

    /** One write of the whole bill, closed: nobody picks, nothing announces. "You" is on every personal bill. */
    override suspend fun createExpense(
        expense: QuickExpense,
        listId: UUID?,
    ): BillSnapshot {
        val created = now()
        // Under the id the sheet previewed it with, unless a bill has it (then its pennies may differ by one).
        val previewed = expense.billId?.takeIf { dao.bill(it) == null }
        val base = BillSnapshot(id = previewed ?: UUID.randomUUID(), listId = listId, createdAt = created)
        val always = listOf(BillRules.Place(BillPerson.Me, BillSnapshot.Participant.Kind.Me, null))
        val placeId = previewed?.let { id -> { person: BillPerson -> ExpenseForm.placeId(id, person) } }
        val bill = BillRules.expense(expense, base, always, ::place, placeId).copy(status = BillStatus.CLOSED, closedAt = created)
        BillRules.requireWithinBounds(bill)
        write(bill, stored = null, createdAt = created)
        return dao.bill(bill.id)?.snapshot() ?: bill
    }

    override suspend fun updateExpense(
        expense: QuickExpense,
        bill: UUID,
    ) {
        edit(bill) { current ->
            if (current.source != BillSource.EXPENSE) throw BillStoreError.Forbidden()
            val always = listOf(BillRules.Place(BillPerson.Me, BillSnapshot.Participant.Kind.Me, null))
            val updated =
                BillRules.expense(expense, current, always, ::place).copy(status = BillStatus.CLOSED, closedAt = current.closedAt ?: now())
            BillRules.requireWithinBounds(updated)
            updated
        }
    }

    // Internals

    /** Reads the bill, lets [change] edit (or refuse) its snapshot, and writes it back (iOS `edit`, :439-446). */
    private suspend fun edit(
        id: UUID,
        change: suspend (BillSnapshot) -> BillSnapshot,
    ) {
        val stored = dao.bill(id) ?: throw BillStoreError.NotFound()
        write(change(stored.snapshot()), stored, stored.bill.createdAt)
    }

    /**
     * Writes [bill] over [stored] (iOS `Bill.apply(_:in:now:)`, ModelsBill.swift `apply`): its fields, lines, people and
     * claims and "I didn't have any" marks, one row per pair (a claim with its parts, or a mark with none; a claim beside a mark wins); rows not in the snapshot go, and so do orphaned and empty claims. A claim keeps its
     * `updatedAt` unless its parts changed. A status this build doesn't know stays as it was stored.
     */
    private suspend fun write(
        bill: BillSnapshot,
        stored: BillWithRows?,
        createdAt: Instant,
    ) {
        val time = now()
        val storedStatus = stored?.bill?.status
        val status = if (storedStatus == null || BillStatus.entries.any { it.raw == storedStatus }) bill.status.raw else storedStatus
        val record =
            BillEntity(
                id = bill.id,
                listId = bill.listId,
                source = bill.source.raw,
                mode = bill.mode.raw,
                payerParticipantId = bill.payerParticipantId,
                currency = bill.currency,
                merchant = bill.merchant,
                billDate = bill.billDate,
                serviceMinor = bill.service.amountMinor,
                serviceSplit = bill.service.split.raw,
                tipMinor = bill.tip.amountMinor,
                tipSplit = bill.tip.split.raw,
                taxMinor = bill.tax.amountMinor,
                taxSplit = bill.tax.split.raw,
                discountMinor = bill.discount.amountMinor,
                discountSplit = bill.discount.split.raw,
                receiptTotalMinor = bill.receiptTotalMinor,
                status = status,
                closedAt = bill.closedAt,
                createdAt = createdAt,
                updatedAt = time,
            )
        val lines = bill.lines.map { BillLineEntity(it.id, bill.id, it.name, it.quantity, it.unitPriceMinor, it.totalMinor, it.position) }
        val people =
            bill.participants.map {
                val isMe = it.kind == BillSnapshot.Participant.Kind.Me
                BillParticipantEntity(it.id, bill.id, isMe, if (isMe) null else it.name, it.position)
            }
        val lineIds = lines.mapTo(HashSet()) { it.id }
        val personIds = people.mapTo(HashSet()) { it.id }
        val before = stored?.claims.orEmpty().associateBy { it.lineId to it.participantId }

        // What each pair holds: a claim's parts, else a mark (on a line and a person of the bill). A claim beside a mark wins.
        fun row(
            line: UUID,
            person: UUID,
            parts: Int,
            hadNone: Boolean,
        ): BillClaimEntity {
            val previous = before[line to person]
            val unchanged = previous != null && previous.parts == parts && previous.hadNone == hadNone
            return BillClaimEntity(
                lineId = line,
                participantId = person,
                billId = bill.id,
                parts = parts,
                updatedAt = if (previous != null && unchanged) previous.updatedAt else time,
                hadNone = hadNone,
            )
        }
        val held = LinkedHashMap<Pair<UUID, UUID>, BillClaimEntity>()
        for (claim in bill.claims) {
            if (claim.parts <= 0 || claim.lineId !in lineIds || claim.participantId !in personIds) continue
            held.getOrPut(claim.lineId to claim.participantId) { row(claim.lineId, claim.participantId, claim.parts.toInt(), false) }
        }
        for (mark in bill.hadNone) {
            if (mark.lineId !in lineIds || mark.participantId !in personIds) continue
            held.getOrPut(mark.lineId to mark.participantId) { row(mark.lineId, mark.participantId, 0, true) }
        }
        val claims = held.values.toList()
        dao.save(record, lines, people, claims)
    }
}
