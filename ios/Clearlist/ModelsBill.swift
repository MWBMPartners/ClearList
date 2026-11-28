//
//  ModelsBill.swift
//  Clearlist
//
//  Personal bills (holiday plan M7, docs/plans/designs/M7-bills.md §1.5): a bill split on a personal
//  list or from Receipts ▸ Split a Bill lives on this device and in the user's own iCloud. Its guests
//  are names only and never reach our server; it isn't in the personal backup. Shared-list bills are
//  server rows (`SharedBills`), not these.
//
//  CloudKit-safe: every stored property is optional or has a default, enums are stored as their raw
//  strings (read through `BillMode(stored:)` and friends, which map unknown values safely), to-many
//  relationships are optional `stored*` arrays, and there are no unique constraints. They're new
//  record types, so older builds ignore them.
//

import Foundation
import SwiftData

/// A personal bill to split: this device and the user's iCloud only. Shared-list bills are server rows (`SharedBills`).
@Model final class Bill {
    var id: UUID = UUID()
    /// The list it was started from; nil from Receipts ▸ Split a Bill.
    var listID: UUID? = nil
    var source: String = BillSource.manual.rawValue          // "scan" | "manual"
    var mode: String = BillMode.onePaid.rawValue             // "one_paid" | "pay_at_table"
    var payerParticipantID: UUID? = nil
    var currency: String = "GBP"
    var merchant: String? = nil
    /// The day of the meal, "yyyy-MM-dd": a calendar date with no time zone.
    var billDate: String? = nil
    var serviceMinor: Int = 0
    var serviceSplit: String = BillSplit.proRata.rawValue    // "pro_rata" | "equal"
    var tipMinor: Int = 0
    var tipSplit: String = BillSplit.proRata.rawValue
    var taxMinor: Int = 0
    var taxSplit: String = BillSplit.proRata.rawValue
    var discountMinor: Int = 0
    var discountSplit: String = BillSplit.proRata.rawValue
    var receiptTotalMinor: Int? = nil
    var status: String = BillStatus.open.rawValue            // "open" | "closed"
    var closedAt: Date? = nil
    var createdAt: Date = Date()
    var updatedAt: Date = Date()
    @Relationship(deleteRule: .cascade, inverse: \BillLine.bill) var storedLines: [BillLine]? = []
    @Relationship(deleteRule: .cascade, inverse: \BillParticipant.bill) var storedParticipants: [BillParticipant]? = []
    @Relationship(deleteRule: .cascade, inverse: \BillClaim.bill) var storedClaims: [BillClaim]? = []
    init() {}
}

@Model final class BillLine {
    var id: UUID = UUID()
    var name: String = ""
    var quantity: Int = 1
    var unitPriceMinor: Int? = nil
    var totalMinor: Int = 0
    var position: Int = 0
    var bill: Bill? = nil
    init() {}
}

@Model final class BillParticipant {
    var id: UUID = UUID()
    /// The device's user ("You"). Exactly one per personal bill.
    var isMe: Bool = false
    var guestName: String? = nil
    var position: Int = 0
    var bill: Bill? = nil
    init() {}
}

@Model final class BillClaim {
    var id: UUID = UUID()
    var lineID: UUID? = nil
    var participantID: UUID? = nil
    /// Units × 720,720 (`BillMath.partsPerUnit`).
    var parts: Int = 0
    /// "I didn't have any" (M9.10, docs/plans/designs/M9d-grocery-splits-optout-price.md §2.4): with no parts,
    /// the record is a mark. Defaulted, so older builds keep decoding (CloudKit field `CD_hadNone` on
    /// `CD_BillClaim`, deployed by the owner); an older build that edits the bill drops its marks, as it drops
    /// every record with no parts.
    var hadNone: Bool = false
    var updatedAt: Date = Date()
    var bill: Bill? = nil
    init() {}
}

/// Who paid whom on a personal bill or list (M8 builds the UI; M7 only stores them).
@Model final class BillSettlement {
    var id: UUID = UUID()
    var listID: UUID? = nil
    var billID: UUID? = nil
    var fromIsMe: Bool = false
    var fromName: String? = nil
    var toIsMe: Bool = false
    var toName: String? = nil
    var amountMinor: Int = 0
    var currency: String = "GBP"
    var settledAt: Date? = nil
    var createdAt: Date = Date()
    /// M8 §2.6 (optional CloudKit fields, so older builds keep decoding): the rows of one converted
    /// settle-up, or of one payment past 10⁹ in chunks, share a group; a converted one also records what
    /// was paid, in which currency, at which day's rates ("yyyy-MM-dd"). Personal settlements are always
    /// confirmed: nobody else is asked.
    var groupID: UUID? = nil
    var paidAmountMinor: Int? = nil
    var paidCurrency: String? = nil
    var fxDate: String? = nil
    init() {}
}

// MARK: - Snapshots

extension Bill {
    /// The bill as a value. Lines in step order, people in position order. Two devices can each create a
    /// claim record for one (line, participant) pair and CloudKit keeps both: the one with the latest
    /// `updatedAt` counts (the next `apply` deletes the others), so a mark made on one device and a claim on
    /// another resolve to the later. The record that counts is a claim when it has parts, a mark in
    /// `hadNone` when it has none and `hadNone` (M9.10). Records whose line or participant is gone, or with
    /// neither, are ignored. The stored enums read safely: an unknown status is closed.
    func snapshot() -> BillSnapshot {
        var bill = BillSnapshot(id: id)
        bill.listID = listID
        bill.source = BillSource(stored: source)
        bill.mode = BillMode(stored: mode)
        bill.payerParticipantID = payerParticipantID
        bill.currency = currency
        bill.merchant = merchant
        bill.billDate = billDate
        bill.service = BillMath.Extra(amountMinor: Int64(serviceMinor), split: BillSplit(stored: serviceSplit))
        bill.tip = BillMath.Extra(amountMinor: Int64(tipMinor), split: BillSplit(stored: tipSplit))
        bill.tax = BillMath.Extra(amountMinor: Int64(taxMinor), split: BillSplit(stored: taxSplit))
        bill.discount = BillMath.Extra(amountMinor: Int64(discountMinor), split: BillSplit(stored: discountSplit))
        bill.receiptTotalMinor = receiptTotalMinor.map(Int64.init)
        bill.status = BillStatus(stored: status)
        bill.closedAt = closedAt
        bill.createdAt = createdAt
        bill.updatedAt = updatedAt
        bill.lines = BillSnapshot.sortedLines((storedLines ?? []).map {
            BillSnapshot.Line(id: $0.id, name: $0.name, quantity: Int64($0.quantity),
                              unitPriceMinor: $0.unitPriceMinor.map(Int64.init), totalMinor: Int64($0.totalMinor),
                              position: $0.position)
        })
        bill.participants = (storedParticipants ?? [])
            .sorted { $0.position != $1.position ? $0.position < $1.position : $0.id.sortsBefore($1.id) }
            .map { BillSnapshot.Participant(id: $0.id, kind: $0.isMe ? .me : .guest, name: $0.isMe ? nil : $0.guestName,
                                            position: $0.position) }
        let current = Self.currentClaims(storedClaims ?? [], lines: Set(bill.lines.map(\.id)), people: Set(bill.participants.map(\.id)))
        bill.claims = current.filter { $0.parts > 0 }.map {
            BillMath.Claim(lineID: $0.lineID ?? UUID(), participantID: $0.participantID ?? UUID(), parts: Int64($0.parts))
        }
        bill.hadNone = Set(current.compactMap { record in
            guard record.parts == 0, record.hadNone, let line = record.lineID, let person = record.participantID else { return nil }
            return BillMath.LinePerson(lineID: line, participantID: person)
        })
        return bill
    }

    /// Writes `snapshot` over this bill: its fields, lines, people, claims and "I didn't have any" marks (one
    /// record per pair: a claim with its parts, or a mark with none; a claim beside a mark wins). Records not
    /// in the snapshot are deleted, and so are duplicate, orphaned and empty ones.
    func apply(_ snapshot: BillSnapshot, in context: ModelContext, now: Date = Date()) {
        listID = snapshot.listID
        source = snapshot.source.rawValue
        mode = snapshot.mode.rawValue
        payerParticipantID = snapshot.payerParticipantID
        currency = snapshot.currency
        merchant = snapshot.merchant
        billDate = snapshot.billDate
        serviceMinor = Int(snapshot.service.amountMinor); serviceSplit = snapshot.service.split.rawValue
        tipMinor = Int(snapshot.tip.amountMinor); tipSplit = snapshot.tip.split.rawValue
        taxMinor = Int(snapshot.tax.amountMinor); taxSplit = snapshot.tax.split.rawValue
        discountMinor = Int(snapshot.discount.amountMinor); discountSplit = snapshot.discount.split.rawValue
        receiptTotalMinor = snapshot.receiptTotalMinor.map(Int.init)
        // A status this build doesn't know stays as it was stored (it reads as closed, so it's never edited).
        if BillStatus(rawValue: status) != nil { status = snapshot.status.rawValue }
        closedAt = snapshot.closedAt
        updatedAt = now

        var lines = Dictionary((storedLines ?? []).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for record in storedLines ?? [] where lines[record.id] !== record { context.delete(record) }   // CloudKit duplicates
        for value in snapshot.lines {
            let record = lines.removeValue(forKey: value.id) ?? {
                let record = BillLine()
                record.id = value.id
                context.insert(record)
                record.bill = self
                return record
            }()
            record.name = value.name
            record.quantity = Int(value.quantity)
            record.unitPriceMinor = value.unitPriceMinor.map(Int.init)
            record.totalMinor = Int(value.totalMinor)
            record.position = value.position
        }
        for leftover in lines.values { context.delete(leftover) }

        var people = Dictionary((storedParticipants ?? []).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for record in storedParticipants ?? [] where people[record.id] !== record { context.delete(record) }
        for value in snapshot.participants {
            let record = people.removeValue(forKey: value.id) ?? {
                let record = BillParticipant()
                record.id = value.id
                context.insert(record)
                record.bill = self
                return record
            }()
            record.isMe = value.kind == .me
            record.guestName = value.kind == .me ? nil : value.name
            record.position = value.position
        }
        for leftover in people.values { context.delete(leftover) }

        let stored = storedClaims ?? []
        let keep = Self.currentClaims(stored, lines: Set(snapshot.lines.map(\.id)), people: Set(snapshot.participants.map(\.id)))
        var byPair: [ClaimPair: BillClaim] = [:]
        for record in keep { if let pair = ClaimPair(record) { byPair[pair] = record } }
        let kept = Set(keep.map(ObjectIdentifier.init))
        for record in stored where !kept.contains(ObjectIdentifier(record)) { context.delete(record) }
        // What each pair holds: a claim's parts, else a mark (on a line and a person of the bill).
        var wanted: [ClaimPair: (parts: Int, hadNone: Bool)] = [:]
        var order: [ClaimPair] = []
        for claim in snapshot.claims where claim.parts > 0 {
            let pair = ClaimPair(lineID: claim.lineID, participantID: claim.participantID)
            guard wanted[pair] == nil else { continue }
            wanted[pair] = (Int(claim.parts), false)
            order.append(pair)
        }
        let lineIDs = Set(snapshot.lines.map(\.id)), personIDs = Set(snapshot.participants.map(\.id))
        for mark in snapshot.hadNone where lineIDs.contains(mark.lineID) && personIDs.contains(mark.participantID) {
            let pair = ClaimPair(lineID: mark.lineID, participantID: mark.participantID)
            guard wanted[pair] == nil else { continue }   // a claim wins
            wanted[pair] = (0, true)
            order.append(pair)
        }
        for pair in order {
            guard let value = wanted[pair] else { continue }
            if let record = byPair[pair] {
                if record.parts != value.parts || record.hadNone != value.hadNone {
                    record.parts = value.parts
                    record.hadNone = value.hadNone
                    record.updatedAt = now
                }
            } else {
                let record = BillClaim()
                record.lineID = pair.lineID
                record.participantID = pair.participantID
                record.parts = value.parts
                record.hadNone = value.hadNone
                record.updatedAt = now
                context.insert(record)
                record.bill = self
            }
        }
        for (pair, record) in byPair where wanted[pair] == nil { context.delete(record) }
    }

    private struct ClaimPair: Hashable {
        let lineID: UUID
        let participantID: UUID
        init(lineID: UUID, participantID: UUID) { self.lineID = lineID; self.participantID = participantID }
        init?(_ record: BillClaim) {
            guard let line = record.lineID, let person = record.participantID else { return nil }
            self.init(lineID: line, participantID: person)
        }
        /// By line, then participant, as their id strings sort.
        func precedes(_ other: ClaimPair) -> Bool {
            lineID != other.lineID ? lineID.sortsBefore(other.lineID) : participantID.sortsBefore(other.participantID)
        }
    }

    /// The claim record that counts for each pair: parts > 0 or a mark (no parts, `hadNone`), a known line
    /// and participant, and of several records for one pair the latest `updatedAt` (then the larger parts,
    /// so a claim beats a mark at the same time, then the id, so every device picks the same one).
    private static func currentClaims(_ records: [BillClaim], lines: Set<UUID>, people: Set<UUID>) -> [BillClaim] {
        var best: [ClaimPair: BillClaim] = [:]
        for record in records where record.parts > 0 || (record.parts == 0 && record.hadNone) {
            guard let pair = ClaimPair(record), lines.contains(pair.lineID), people.contains(pair.participantID) else { continue }
            if let current = best[pair] {
                let newer = record.updatedAt != current.updatedAt ? record.updatedAt > current.updatedAt
                    : record.parts != current.parts ? record.parts > current.parts : current.id.sortsBefore(record.id)
                if newer { best[pair] = record }
            } else {
                best[pair] = record
            }
        }
        // Every record kept has its pair's line and participant: ordered by the pair.
        return best.sorted { $0.key.precedes($1.key) }.map(\.value)
    }
}

extension BillSettlement {
    func snapshot() -> BillSettlementSnapshot {
        func party(isMe: Bool, name: String?) -> BillSettlementSnapshot.Party {
            if isMe { return .me }
            return name.map { .guest(name: $0) } ?? .former
        }
        // The paid fields come all together or not at all, and only with a group (as the server's shape check).
        let paid = groupID != nil ? paidAmountMinor.flatMap { minor in paidCurrency.flatMap { code in fxDate.map { (minor, code, $0) } } } : nil
        return BillSettlementSnapshot(id: id, listID: listID, billID: billID, from: party(isMe: fromIsMe, name: fromName),
                                      to: party(isMe: toIsMe, name: toName), amountMinor: Int64(amountMinor),
                                      currency: currency, settledAt: settledAt, createdBy: nil, createdAt: createdAt,
                                      groupID: groupID, paidMinor: paid.map { Int64($0.0) }, paidCurrency: paid?.1,
                                      fxDate: paid?.2, status: .confirmed)
    }
}

extension BillSnapshot {
    /// An empty bill with this id (every other field at its default).
    init(id: UUID) {
        self.id = id
    }
}
