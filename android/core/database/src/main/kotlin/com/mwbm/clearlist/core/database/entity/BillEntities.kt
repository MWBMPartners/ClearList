package com.mwbm.clearlist.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Relation
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import java.time.Instant
import java.util.UUID

// Personal bills (holiday plan M7, docs/plans/designs/M7-bills.md §1.5-§1.6; iOS ModelsBill.swift): a bill split on a
// personal list or from Receipts ▸ Split a Bill lives on this device. Its guests are names only and never reach our
// server; it isn't in the personal backup. Shared-list bills are server rows (`SharedBills`), not these. Enums are stored
// as their raw strings, as `ReceiptItemEntity.category` is, and read through `BillMode.fromRaw` and friends, which map
// unknown values safely (an unknown status reads closed: read-only). Money is Long minor units, a claim's parts an Int
// (999 × 720,720 fits).

/** A personal bill (iOS `Bill`, ModelsBill.swift:19-48). [listId] is the list it was started from; null from Receipts. */
@Entity(tableName = "bills", indices = [Index("listId")])
public data class BillEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val listId: UUID? = null,
    /** `scan` or `manual`. */
    val source: String = BillSource.MANUAL.raw,
    /** `one_paid` or `pay_at_table`. */
    val mode: String = BillMode.ONE_PAID.raw,
    val payerParticipantId: UUID? = null,
    val currency: String = "GBP",
    val merchant: String? = null,
    /** The day of the meal, "yyyy-MM-dd": a calendar date with no time zone. */
    val billDate: String? = null,
    val serviceMinor: Long = 0,
    /** `pro_rata` or `equal`. */
    val serviceSplit: String = BillSplit.PRO_RATA.raw,
    val tipMinor: Long = 0,
    val tipSplit: String = BillSplit.PRO_RATA.raw,
    val taxMinor: Long = 0,
    val taxSplit: String = BillSplit.PRO_RATA.raw,
    val discountMinor: Long = 0,
    val discountSplit: String = BillSplit.PRO_RATA.raw,
    val receiptTotalMinor: Long? = null,
    /** `open` or `closed`; a status this build doesn't know is kept as stored (and reads closed). */
    val status: String = BillStatus.OPEN.raw,
    val closedAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
)

/** One line of a personal bill (iOS `BillLine`, ModelsBill.swift:50-59). Goes when its bill does. */
@Entity(
    tableName = "bill_lines",
    foreignKeys = [
        ForeignKey(
            entity = BillEntity::class,
            parentColumns = ["id"],
            childColumns = ["billId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("billId")],
)
public data class BillLineEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val billId: UUID,
    val name: String = "",
    val quantity: Long = 1,
    val unitPriceMinor: Long? = null,
    val totalMinor: Long = 0,
    val position: Int = 0,
)

/** Someone on a personal bill: the device's user ([isMe], "You") or a guest by name (iOS `BillParticipant`, :61-69). */
@Entity(
    tableName = "bill_participants",
    foreignKeys = [
        ForeignKey(
            entity = BillEntity::class,
            parentColumns = ["id"],
            childColumns = ["billId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("billId")],
)
public data class BillParticipantEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val billId: UUID,
    val isMe: Boolean = false,
    val guestName: String? = null,
    val position: Int = 0,
)

/**
 * How much of one line one person had, in parts (iOS `BillClaim`, :71-80), keyed by (line, participant): Room holds one
 * claim per pair, where iOS's CloudKit can merge two (`Bill.snapshot()` keeps the newest). A claim whose line or person
 * has gone is ignored, and pruned on the bill's next write.
 */
@Entity(
    tableName = "bill_claims",
    primaryKeys = ["lineId", "participantId"],
    foreignKeys = [
        ForeignKey(
            entity = BillEntity::class,
            parentColumns = ["id"],
            childColumns = ["billId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("billId")],
)
public data class BillClaimEntity(
    val lineId: UUID,
    val participantId: UUID,
    val billId: UUID,
    /** Units × 720,720 ([BillMath.PARTS_PER_UNIT]). */
    val parts: Int = 0,
    val updatedAt: Instant = Instant.now(),
    /**
     * "I didn't have any" (M9.10, docs/plans/designs/M9d-grocery-splits-optout-price.md §2.4; iOS `BillClaim.hadNone`): with no parts,
     * the row is a mark. Defaulted (version 8's column), so rows an older build wrote read as claims.
     */
    @ColumnInfo(defaultValue = "0") val hadNone: Boolean = false,
)

/** Who paid whom on a personal bill or list (iOS `BillSettlement`, :82-96; M8 builds the UI, M7 only stores them). */
@Entity(tableName = "bill_settlements", indices = [Index("listId")])
public data class BillSettlementEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val listId: UUID? = null,
    val billId: UUID? = null,
    val fromIsMe: Boolean = false,
    val fromName: String? = null,
    val toIsMe: Boolean = false,
    val toName: String? = null,
    val amountMinor: Long = 0,
    val currency: String = "GBP",
    val settledAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
    /**
     * M8 §2.6 (version 7; iOS's four optional CloudKit fields): the rows of one converted settle-up, or of one payment past 10^9
     * in chunks, share a group; a converted one also records what was paid, in which currency, at which day's rates
     * ("yyyy-MM-dd"). Personal settlements are always confirmed: nobody else is asked.
     */
    val groupId: UUID? = null,
    val paidAmountMinor: Long? = null,
    val paidCurrency: String? = null,
    val fxDate: String? = null,
)

/** A bill with its lines, people and claims, read in one transaction. */
public data class BillWithRows(
    @Embedded val bill: BillEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["billId"])
    val lines: List<BillLineEntity>,
    @Relation(parentColumns = ["id"], entityColumns = ["billId"])
    val participants: List<BillParticipantEntity>,
    @Relation(parentColumns = ["id"], entityColumns = ["billId"])
    val claims: List<BillClaimEntity>,
)

/**
 * The bill as a value (iOS `Bill.snapshot()`, ModelsBill.swift:113-156): lines in step order, people in position order
 * ("You" has no name); claims with parts > 0 on a known line and person, by line then participant. The stored enums read
 * safely: an unknown status is closed.
 */
public fun BillWithRows.snapshot(): BillSnapshot {
    val lineValues =
        BillSnapshot.sortedLines(
            lines.map { BillSnapshot.Line(it.id, it.name, it.quantity, it.unitPriceMinor, it.totalMinor, it.position) },
        )
    val people =
        BillSnapshot.sortedParticipants(
            participants.map {
                BillSnapshot.Participant(
                    id = it.id,
                    kind = if (it.isMe) BillSnapshot.Participant.Kind.Me else BillSnapshot.Participant.Kind.Guest,
                    name = if (it.isMe) null else it.guestName,
                    position = it.position,
                )
            },
        )
    val lineIds = lineValues.mapTo(HashSet()) { it.id }
    val personIds = people.mapTo(HashSet()) { it.id }
    val current = currentClaims(claims, lineIds, personIds)
    return BillSnapshot(
        id = bill.id,
        listId = bill.listId,
        source = BillSource.fromRaw(bill.source),
        mode = BillMode.fromRaw(bill.mode),
        payerParticipantId = bill.payerParticipantId,
        currency = bill.currency,
        merchant = bill.merchant,
        billDate = bill.billDate,
        service = BillMath.Extra(bill.serviceMinor, BillSplit.fromRaw(bill.serviceSplit)),
        tip = BillMath.Extra(bill.tipMinor, BillSplit.fromRaw(bill.tipSplit)),
        tax = BillMath.Extra(bill.taxMinor, BillSplit.fromRaw(bill.taxSplit)),
        discount = BillMath.Extra(bill.discountMinor, BillSplit.fromRaw(bill.discountSplit)),
        receiptTotalMinor = bill.receiptTotalMinor,
        status = BillStatus.fromRaw(bill.status),
        closedAt = bill.closedAt,
        createdAt = bill.createdAt,
        updatedAt = bill.updatedAt,
        lines = lineValues,
        participants = people,
        claims =
            current
                .filter { it.parts > 0 }
                .map { BillMath.Claim(it.lineId, it.participantId, it.parts.toLong()) },
        hadNone =
            current
                .filter { it.parts == 0 && it.hadNone }
                .mapTo(LinkedHashSet()) { BillMath.LinePerson(it.lineId, it.participantId) },
    )
}

/**
 * The record that counts for each pair (iOS `currentClaims`, ModelsBill.swift): parts > 0 or a mark (no parts, `hadNone`), on a
 * known line and participant, by line then participant. Room keys the pair, so one row is all there is; if several are given, the
 * newest `updatedAt` wins, then the larger parts (so a claim beats a mark at the same instant). A row with parts is always a claim,
 * whatever its flag says.
 */
internal fun currentClaims(
    claims: List<BillClaimEntity>,
    lines: Set<UUID>,
    people: Set<UUID>,
): List<BillClaimEntity> {
    val best = HashMap<Pair<UUID, UUID>, BillClaimEntity>()
    for (record in claims) {
        if (!(record.parts > 0 || (record.parts == 0 && record.hadNone))) continue
        if (record.lineId !in lines || record.participantId !in people) continue
        val key = record.lineId to record.participantId
        val held = best[key]
        val newer =
            held == null ||
                record.updatedAt > held.updatedAt ||
                (record.updatedAt == held.updatedAt && record.parts > held.parts)
        if (newer) best[key] = record
    }
    return best.values.sortedWith(compareBy<BillClaimEntity> { it.lineId.toString() }.thenBy { it.participantId.toString() })
}

/** The settlement as a value (iOS `BillSettlement.snapshot()`, ModelsBill.swift:291-305): a party without a name is a former member. */
public fun BillSettlementEntity.snapshot(): BillSettlementSnapshot {
    fun party(
        isMe: Boolean,
        name: String?,
    ): BillSettlementSnapshot.Party =
        when {
            isMe -> BillSettlementSnapshot.Party.Me
            name != null -> BillSettlementSnapshot.Party.Guest(name)
            else -> BillSettlementSnapshot.Party.Former
        }
    // The paid fields come all together or not at all, and only with a group (as the server's shape check).
    val paid = groupId != null && paidAmountMinor != null && paidCurrency != null && fxDate != null
    return BillSettlementSnapshot(
        id = id,
        listId = listId,
        billId = billId,
        from = party(fromIsMe, fromName),
        to = party(toIsMe, toName),
        amountMinor = amountMinor,
        currency = currency,
        settledAt = settledAt,
        createdBy = null,
        createdAt = createdAt,
        groupId = groupId,
        paidMinor = if (paid) paidAmountMinor else null,
        paidCurrency = if (paid) paidCurrency else null,
        fxDate = if (paid) fxDate else null,
        status = BillSettlementStatus.CONFIRMED,
    )
}
