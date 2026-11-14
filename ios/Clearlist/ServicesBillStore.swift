//
//  ServicesBillStore.swift
//  Clearlist
//
//  The bill stores (holiday plan M7, docs/plans/designs/M7-bills.md §5.1): one API for the bill screens
//  whichever tier a bill lives on. A shared list's bills go through `SharedBills` (server rows, a read
//  cache and an offline outbox); a personal list's bills, and Receipts ▸ Split a Bill, go through
//  `LocalBillStore` (SwiftData in the user's own iCloud, written at once). Both apply the same rules
//  (`BillRules`): a closed bill changes only by being reopened or deleted, managers edit it, everyone
//  else claims only for themselves, and nothing passes the server's bounds.
//

import Foundation
import Observation
import SwiftData

/// Someone to put on a bill.
nonisolated enum BillPerson: Hashable, Sendable {
    /// The device's user: "You" on a personal bill, their membership on a shared one.
    case me
    /// A member of the shared list (shared bills only).
    case member(userID: String)
    /// A guest, by name (bounded to `ServerBounds.billGuestNameLength`).
    case guest(name: String)
}

/// Why a bill change was refused before it was made (the outbox's refusals arrive in `SharedBills.lastError`).
enum BillStoreError: LocalizedError, Equatable {
    /// The bill is closed: reopen it first.
    case closed
    /// Only the bill's managers (its creator, the member who paid, the list's owner) can do that.
    case forbidden
    /// The bill (or its line or person) isn't there any more.
    case notFound
    /// The claims on a line would add up to more than all of it.
    case claimed(line: String)
    /// The line's quantity would drop below what's claimed of it.
    case unclaimFirst(line: String)
    /// A claim on a line a manager removed meanwhile (the outbox's refusal, M7 review N1).
    case lineRemoved(line: String)
    /// An amount, or the lines together, past 1,000,000,000 minor units.
    case tooLarge
    case tooManyLines
    case tooManyPeople
    /// The payer can't be removed.
    case choosePayerFirst
    /// Shared bills need the server's bills (an older server doesn't have them), or a signed-in account.
    case unavailable

    var errorDescription: String? {
        switch self {
        case .closed: return "This bill is closed."
        case .forbidden: return "You can't change this bill."
        case .notFound: return "This bill isn't available any more."
        case .claimed(let line): return "Someone already claimed the rest of \(line)."
        case .unclaimFirst(let line): return "Unclaim some of \(line) first."
        case .lineRemoved(let line): return "\(line) was removed from the bill."
        case .tooLarge: return "This bill is too large to split."
        case .tooManyLines: return "A bill can have at most \(ServerBounds.billMaxLines) lines."
        case .tooManyPeople: return "A bill can have at most \(ServerBounds.billMaxPeople) people."
        case .choosePayerFirst: return "Choose another payer first."
        case .unavailable: return "Bills on shared lists aren't available yet."
        }
    }
}

/// The bill screens' store: `SharedBills.shared` for a shared list, `LocalBillStore` otherwise
/// (`BillStores.store(for:context:)`). Every change is refused with a `BillStoreError` before anything
/// changes, or applied at once (a shared bill's upload follows from its outbox).
@MainActor protocol BillStore: AnyObject {
    /// The list's bills, newest first.
    func bills(listID: UUID) -> [BillSnapshot]
    func bill(id: UUID) -> BillSnapshot?
    /// Whether the device's user manages the bill: edits it, its lines and people, claims for anyone,
    /// closes, reopens and deletes it.
    func canManage(_ bill: BillSnapshot) -> Bool
    /// Whether the device's user may set `participant`'s claims now: their own, or anyone's as a
    /// manager, on an open bill.
    func canClaim(for participant: UUID, in bill: BillSnapshot) -> Bool
    /// The device user's place on the bill, if they have one.
    func myParticipantID(in bill: BillSnapshot) -> UUID?

    /// Saves a new bill from `draft` (bounded first) with `people` (the device's user is always on it)
    /// and returns it. `payer` (one of `people`) is who paid in `.onePaid`.
    @discardableResult
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot
    /// One claim: `parts` of `line` (absolute; 0 unclaims) for `participant`.
    func setClaim(parts: Int64, line: UUID, participant: UUID, bill: UUID) throws
    /// Several absolute claims at once (Share Among, Split the Rest Evenly): all or nothing.
    func setClaims(_ claims: [BillMath.Claim], bill: UUID) throws
    /// The bill's own fields from `bill` (merchant, date, currency, mode, payer, extras, printed total);
    /// its lines, people and claims are changed through the calls below.
    func update(bill: BillSnapshot) throws
    /// Adds someone (a member already on the bill isn't added twice) and returns their place's id.
    @discardableResult func addParticipant(_ person: BillPerson, bill: UUID) throws -> UUID
    /// Removes someone: their claims become unclaimed.
    func removeParticipant(_ participant: UUID, bill: UUID) throws
    @discardableResult func addLine(_ line: BillDraft.Line, bill: UUID) throws -> UUID
    func updateLine(_ line: BillSnapshot.Line, bill: UUID) throws
    func removeLine(_ line: UUID, bill: UUID) throws
    func close(bill: UUID) throws
    func reopen(bill: UUID) throws
    func delete(bill: UUID) throws
}

enum BillStores {
    /// The store for a list's bills: the server's for a shared list, the device's otherwise (also for no list).
    @MainActor static func store(for list: ClearList?, context: ModelContext) -> BillStore {
        list?.isSharedRemotely == true ? SharedBills.shared : LocalBillStore(context: context)
    }
}

// MARK: - Rules (both stores)

/// The checks both stores make before a change (M7 §1.1, §1.4, §2.5, §7.5).
nonisolated enum BillRules {
    static func requireOpen(_ bill: BillSnapshot) throws {
        guard bill.isOpen else { throw BillStoreError.closed }
    }

    /// Lines and extras within the server's bounds, or `.tooLarge` / `.tooManyLines`.
    static func requireWithinBounds(_ bill: BillSnapshot) throws {
        guard bill.lines.count <= ServerBounds.billMaxLines else { throw BillStoreError.tooManyLines }
        guard bill.participants.count <= ServerBounds.billMaxPeople else { throw BillStoreError.tooManyPeople }
        if bill.problems.contains(.tooLarge) { throw BillStoreError.tooLarge }
        if let printed = bill.receiptTotalMinor, !(0...ServerBounds.billMaxMinor).contains(printed) { throw BillStoreError.tooLarge }
    }

    /// `claims` written over the bill's, each for a known line and person, none past what's left of
    /// its line: the new bill, or `.claimed(line)`.
    static func applyingClaims(_ claims: [BillMath.Claim], to bill: BillSnapshot) throws -> BillSnapshot {
        var updated = bill
        var touched: Set<UUID> = []
        for claim in claims {
            guard bill.line(claim.lineID) != nil, bill.participant(claim.participantID) != nil else {
                throw BillStoreError.notFound
            }
            touched.insert(claim.lineID)
        }
        let input = bill.input.applying(claims.map {
            BillMath.Claim(lineID: $0.lineID, participantID: $0.participantID, parts: max(0, $0.parts))
        })
        updated.claims = input.claims
        for case let .overclaimed(lineID) in BillMath.problems(updated.input) where touched.contains(lineID) {
            throw BillStoreError.claimed(line: bill.line(lineID)?.name ?? "this line")
        }
        return updated
    }

    /// A line's new quantity mustn't drop below what's claimed of it.
    static func requireQuantityHoldsClaims(_ line: BillSnapshot.Line, in bill: BillSnapshot) throws {
        let claimed = bill.claims.filter { $0.lineID == line.id && $0.parts > 0 && bill.participant($0.participantID) != nil }
            .reduce(Int64(0)) { $0 + $1.parts }
        guard claimed <= line.quantity * BillMath.partsPerUnit else { throw BillStoreError.unclaimFirst(line: line.name) }
    }

    /// A bounded line (name cut, quantity and amounts clamped), or nil when its name is empty.
    static func boundedLine(_ line: BillSnapshot.Line) -> BillSnapshot.Line? {
        guard let name = ServerBounds.billText(line.name, limit: ServerBounds.billLineNameLength) else { return nil }
        return BillSnapshot.Line(id: line.id, name: name, quantity: ServerBounds.billQuantity(line.quantity),
                                 unitPriceMinor: line.unitPriceMinor.map(ServerBounds.billAmount),
                                 totalMinor: ServerBounds.billAmount(line.totalMinor), position: line.position)
    }

    /// A guest's name as stored, or nil when nothing is left.
    static func guestName(_ name: String) -> String? {
        ServerBounds.billText(name, limit: ServerBounds.billGuestNameLength)
    }

    /// The bill's own fields from `edited` over `bill` (bounded), keeping its lines, people and claims.
    static func header(_ edited: BillSnapshot, over bill: BillSnapshot) -> BillSnapshot {
        var updated = bill
        updated.source = edited.source
        updated.mode = edited.mode
        updated.payerParticipantID = edited.payerParticipantID
        updated.currency = BillDraft.validCurrency(edited.currency) ?? bill.currency
        updated.merchant = ServerBounds.billText(edited.merchant, limit: ServerBounds.billMerchantLength)
        updated.billDate = BillDraft.validDate(edited.billDate)
        updated.service = edited.service
        updated.tip = edited.tip
        updated.tax = edited.tax
        updated.discount = edited.discount
        updated.receiptTotalMinor = edited.receiptTotalMinor
        return updated
    }

    /// The next position after the last one (a new line or person goes last).
    static func nextPosition(_ positions: [Int]) -> Int { min((positions.max() ?? -1) + 1, 10_000) }
}

// MARK: - Personal bills

/// Personal bills in SwiftData (M7 §1.5): written at once, synced by CloudKit, never sent to our server.
/// The device's user manages every one of them.
@MainActor @Observable
final class LocalBillStore: BillStore {
    @ObservationIgnored private let context: ModelContext
    @ObservationIgnored private let now: () -> Date
    /// Bumped by every write, so a screen reading the store redraws.
    private(set) var revision = 0

    init(context: ModelContext, now: @escaping () -> Date = Date.init) {
        self.context = context
        self.now = now
    }

    func bills(listID: UUID) -> [BillSnapshot] {
        _ = revision
        let descriptor = FetchDescriptor<Bill>(predicate: #Predicate<Bill> { $0.listID == listID },
                                               sortBy: [SortDescriptor(\Bill.createdAt, order: .reverse)])
        return ((try? context.fetch(descriptor)) ?? []).map { $0.snapshot() }
    }

    /// Every personal bill, whatever its list (Receipts ▸ Bills), newest first.
    func allBills() -> [BillSnapshot] {
        _ = revision
        let descriptor = FetchDescriptor<Bill>(sortBy: [SortDescriptor(\Bill.createdAt, order: .reverse)])
        return ((try? context.fetch(descriptor)) ?? []).map { $0.snapshot() }
    }

    func bill(id: UUID) -> BillSnapshot? {
        _ = revision
        return record(id)?.snapshot()
    }

    func canManage(_ bill: BillSnapshot) -> Bool { true }

    func canClaim(for participant: UUID, in bill: BillSnapshot) -> Bool {
        bill.isOpen && bill.participant(participant) != nil
    }

    func myParticipantID(in bill: BillSnapshot) -> UUID? { bill.participants.first { $0.kind == .me }?.id }

    @discardableResult
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot {
        let draft = draft.bounded()
        var bill = BillSnapshot(id: UUID())
        bill.listID = listID
        bill.source = draft.source
        bill.mode = mode
        bill.currency = draft.currency
        bill.merchant = draft.merchant
        bill.billDate = draft.billDate
        bill.service = draft.service
        bill.tip = draft.tip
        bill.tax = draft.tax
        bill.discount = draft.discount
        bill.receiptTotalMinor = draft.receiptTotalMinor
        bill.createdAt = now()
        bill.lines = draft.lines.enumerated().map {
            BillSnapshot.Line(id: $1.id, name: $1.name, quantity: $1.quantity, unitPriceMinor: $1.unitPriceMinor,
                              totalMinor: $1.totalMinor, position: $0)
        }
        var ids: [BillPerson: UUID] = [:]
        // "You" first and exactly once; then each guest once by name, as typed.
        let me = BillSnapshot.Participant(id: UUID(), kind: .me, name: nil, position: 0)
        bill.participants = [me]
        ids[.me] = me.id
        for person in people {
            guard case let .guest(name) = person else {
                if case .member = person { throw BillStoreError.forbidden }   // members exist only on shared bills
                continue
            }
            guard let name = BillRules.guestName(name), ids[.guest(name: name)] == nil else { continue }
            let guest = BillSnapshot.Participant(id: UUID(), kind: .guest, name: name, position: bill.participants.count)
            bill.participants.append(guest)
            ids[.guest(name: name)] = guest.id
        }
        if case let .guest(name)? = payer { bill.payerParticipantID = BillRules.guestName(name).flatMap { ids[.guest(name: $0)] } }
        else if payer != nil { bill.payerParticipantID = me.id }
        try BillRules.requireWithinBounds(bill)

        let record = Bill()
        record.id = bill.id
        record.createdAt = bill.createdAt ?? now()
        context.insert(record)
        record.apply(bill, in: context, now: now())
        try save()
        return record.snapshot()
    }

    func setClaim(parts: Int64, line: UUID, participant: UUID, bill: UUID) throws {
        try setClaims([BillMath.Claim(lineID: line, participantID: participant, parts: parts)], bill: bill)
    }

    func setClaims(_ claims: [BillMath.Claim], bill id: UUID) throws {
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            bill = try BillRules.applyingClaims(claims, to: bill)
        }
    }

    func update(bill edited: BillSnapshot) throws {
        try edit(edited.id) { bill in
            try BillRules.requireOpen(bill)
            var updated = BillRules.header(edited, over: bill)
            if let payer = updated.payerParticipantID, updated.participant(payer) == nil { updated.payerParticipantID = bill.payerParticipantID }
            try BillRules.requireWithinBounds(updated)
            bill = updated
        }
    }

    @discardableResult
    func addParticipant(_ person: BillPerson, bill id: UUID) throws -> UUID {
        var added = UUID()
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            switch person {
            case .me:
                if let me = bill.participants.first(where: { $0.kind == .me }) { added = me.id; return }
                bill.participants.append(.init(id: added, kind: .me, name: nil, position: BillRules.nextPosition(bill.participants.map(\.position))))
            case .guest(let name):
                guard let name = BillRules.guestName(name) else { throw BillStoreError.notFound }
                bill.participants.append(.init(id: added, kind: .guest, name: name,
                                               position: BillRules.nextPosition(bill.participants.map(\.position))))
            case .member:
                throw BillStoreError.forbidden
            }
            try BillRules.requireWithinBounds(bill)
        }
        return added
    }

    func removeParticipant(_ participant: UUID, bill id: UUID) throws {
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            guard let person = bill.participant(participant) else { throw BillStoreError.notFound }
            guard person.kind != .me else { throw BillStoreError.forbidden }   // "You" stays on a personal bill
            guard bill.payerParticipantID != participant else { throw BillStoreError.choosePayerFirst }
            bill.participants.removeAll { $0.id == participant }
            bill.claims.removeAll { $0.participantID == participant }
        }
    }

    @discardableResult
    func addLine(_ line: BillDraft.Line, bill id: UUID) throws -> UUID {
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            let new = BillSnapshot.Line(id: line.id, name: line.name, quantity: line.quantity, unitPriceMinor: line.unitPriceMinor,
                                        totalMinor: line.totalMinor, position: BillRules.nextPosition(bill.lines.map(\.position)))
            guard let bounded = BillRules.boundedLine(new) else { throw BillStoreError.notFound }
            bill.lines.append(bounded)
            try BillRules.requireWithinBounds(bill)
        }
        return line.id
    }

    func updateLine(_ line: BillSnapshot.Line, bill id: UUID) throws {
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            guard let index = bill.lines.firstIndex(where: { $0.id == line.id }) else { throw BillStoreError.notFound }
            guard let bounded = BillRules.boundedLine(line) else { throw BillStoreError.notFound }
            try BillRules.requireQuantityHoldsClaims(bounded, in: bill)
            bill.lines[index] = bounded
            bill.lines = BillSnapshot.sortedLines(bill.lines)
            try BillRules.requireWithinBounds(bill)
        }
    }

    func removeLine(_ line: UUID, bill id: UUID) throws {
        try edit(id) { bill in
            try BillRules.requireOpen(bill)
            guard bill.line(line) != nil else { throw BillStoreError.notFound }
            bill.lines.removeAll { $0.id == line }
            bill.claims.removeAll { $0.lineID == line }
        }
    }

    func close(bill id: UUID) throws {
        try edit(id) { bill in
            guard bill.isOpen else { return }
            bill.status = .closed
            bill.closedAt = now()
        }
    }

    func reopen(bill id: UUID) throws {
        guard let record = record(id) else { throw BillStoreError.notFound }
        // An unknown stored status (a newer build's) isn't this build's to reopen.
        guard BillStatus(rawValue: record.status) != nil else { throw BillStoreError.forbidden }
        try edit(id) { bill in
            bill.status = .open
            bill.closedAt = nil
        }
    }

    /// Hard-deleted, with its lines, people and claims; CloudKit deletes it on the user's other devices.
    func delete(bill id: UUID) throws {
        guard let record = record(id) else { return }
        context.delete(record)
        try save()
    }

    // MARK: Settlements (M8 builds the UI)

    func settlements(listID: UUID?) -> [BillSettlementSnapshot] {
        _ = revision
        let descriptor = FetchDescriptor<BillSettlement>(sortBy: [SortDescriptor(\BillSettlement.createdAt, order: .reverse)])
        return ((try? context.fetch(descriptor)) ?? []).filter { $0.listID == listID }.map { $0.snapshot() }
    }

    /// Records who paid whom; a party is `.me` or a guest by name (bounded). Amounts are at least 1.
    @discardableResult
    func addSettlement(from: BillSettlementSnapshot.Party, to: BillSettlementSnapshot.Party, amountMinor: Int64,
                       currency: String, listID: UUID?, billID: UUID?, settledAt: Date? = nil) throws -> UUID {
        guard (1...ServerBounds.billMaxMinor).contains(amountMinor), from != to else { throw BillStoreError.tooLarge }
        let record = BillSettlement()
        func set(_ party: BillSettlementSnapshot.Party, isMe: inout Bool, name: inout String?) throws {
            switch party {
            case .me: isMe = true
            case .guest(let guest): name = BillRules.guestName(guest)
            case .former: break
            case .member: throw BillStoreError.forbidden
            }
        }
        try set(from, isMe: &record.fromIsMe, name: &record.fromName)
        try set(to, isMe: &record.toIsMe, name: &record.toName)
        record.amountMinor = Int(amountMinor)
        record.currency = BillDraft.validCurrency(currency) ?? "GBP"
        record.listID = listID
        record.billID = billID
        record.settledAt = settledAt
        record.createdAt = now()
        context.insert(record)
        try save()
        return record.id
    }

    func deleteSettlement(_ id: UUID) throws {
        let descriptor = FetchDescriptor<BillSettlement>(predicate: #Predicate<BillSettlement> { $0.id == id })
        for record in (try? context.fetch(descriptor)) ?? [] { context.delete(record) }
        try save()
    }

    // MARK: Internals

    private func record(_ id: UUID) -> Bill? {
        let descriptor = FetchDescriptor<Bill>(predicate: #Predicate<Bill> { $0.id == id })
        return (try? context.fetch(descriptor))?.first
    }

    /// Reads the bill, lets `change` edit (or refuse) its snapshot, and writes it back.
    private func edit(_ id: UUID, _ change: (inout BillSnapshot) throws -> Void) throws {
        guard let record = record(id) else { throw BillStoreError.notFound }
        var bill = record.snapshot()
        try change(&bill)
        record.apply(bill, in: context, now: now())
        try save()
    }

    private func save() throws {
        do { try context.save() } catch { context.rollback(); throw error }
        revision += 1
    }
}
