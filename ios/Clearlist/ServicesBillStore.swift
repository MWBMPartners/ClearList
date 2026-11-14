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
    // M8 (docs/plans/designs/M8-balances.md §8.4): payments and recurring bills.
    /// Someone recorded the same payment a moment ago (`23505` "This payment was already recorded").
    case alreadyRecorded
    /// A record of the same payment is waiting for its recipient (`23505` "This payment is waiting to be confirmed").
    case alreadyPending
    /// The same payment is waiting for this user to confirm it (`23505` "…waiting for you to confirm it", its id
    /// in the hint): not an error, the recipient's prompt opens for that row instead (`SharedBills.confirmRequest`).
    case confirmInstead(settlementID: UUID)
    /// RLS, someone off the list, an empty PATCH, a group taken back in part, or an answer that isn't theirs.
    case paymentForbidden
    /// The guard's other refusals of a payment (its people, its currency, a group's shape).
    case paymentRefused
    /// A row past 10⁹, or more than 20 rows.
    case paymentTooLarge
    /// An answer to a payment that was cancelled, declined or undone meanwhile (`gone`).
    case paymentGone
    /// "I haven't received it" for a payment that was already confirmed.
    case paymentConfirmed
    case recurrenceForbidden
    case tooManyRecurrences
    // M9.9 (docs/plans/designs/M9d-grocery-splits-optout-price.md §1.5, §1.6.2).
    /// The list already has a live bill for this receipt (on this device, or the server's `23505`
    /// `bills_one_per_receipt`).
    case alreadySplit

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
        case .alreadyRecorded: return "Someone already recorded this payment."
        case .alreadyPending: return "This payment is already waiting to be confirmed."
        case .confirmInstead: return nil
        case .paymentForbidden: return "You can't change this payment."
        case .paymentRefused: return "This payment couldn't be recorded."
        case .paymentTooLarge: return "This amount is too large to record."
        case .paymentGone: return "This payment was cancelled."
        case .paymentConfirmed: return "This payment was already confirmed."
        case .recurrenceForbidden: return "You can't change this recurring bill."
        case .tooManyRecurrences: return "A list can have at most \(ServerBounds.recurrenceMaxPerList) recurring bills."
        case .alreadySplit: return "This receipt is already split."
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

    /// Whether the device's user may say now that `participant` had none of a line (M9.10 §2.1): the bill is
    /// open and the place is theirs, or they manage it and the place is a guest's or a former member's. A
    /// shared bill also waits for the extras probe (`SharedBills.extrasAvailable`).
    func canMarkHadNone(for participant: UUID, in bill: BillSnapshot) -> Bool

    /// Saves a new bill from `draft` (bounded first) with `people` (the device's user is always on it)
    /// and returns it. `payer` (one of `people`) is who paid in `.onePaid`. Each line's `claimants` (a
    /// grocery split, M9.9 §1.5) that are on the bill share it evenly (`BillMath.prefilledClaims`).
    @discardableResult
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot
    /// One claim: `parts` of `line` (absolute; 0 unclaims) for `participant`.
    func setClaim(parts: Int64, line: UUID, participant: UUID, bill: UUID) throws
    /// "I didn't have any" (M9.10 §2.4): `true` marks the pair (and sets its parts to 0, in one write);
    /// `false` clears the mark, leaving parts at 0. Marking needs `canMarkHadNone`; unmarking, whoever may
    /// claim for the place. Nothing changes when the pair is already so.
    func setHadNone(_ hadNone: Bool, line: UUID, participant: UUID, bill: UUID) throws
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

    // MARK: M8 (docs/plans/designs/M8-balances.md §6, §8.4, §9.1)

    /// The list's live settlements, newest first (`nil`: unlisted personal ones).
    func settlements(listID: UUID?) -> [BillSettlementSnapshot]
    /// Records a settle-up plan (§2.6): one settlement per row, one request for a group. Returns the rows' ids.
    @discardableResult func record(_ plan: SettlementPlan, listID: UUID?) throws -> [UUID]
    /// Whether the device's user may take back (cancel or undo) every row of this payment.
    func canRemove(_ settlements: [BillSettlementSnapshot]) -> Bool
    /// Whether the device's user may bring back (the toast's Undo) every row of this payment.
    func canRestore(_ settlements: [BillSettlementSnapshot]) -> Bool
    /// Takes a payment back: every row of its group, at once.
    func remove(settlements: [BillSettlementSnapshot]) throws
    /// Brings a payment taken back again: every row of its group, at once.
    func restore(settlements: [BillSettlementSnapshot]) throws
    /// Saves a quick expense (§6): a one-line bill, split equally or by shares, closed at creation.
    @discardableResult func createExpense(_ expense: QuickExpense, listID: UUID?) throws -> BillSnapshot
    /// Rewrites an expense's line, people, shares and payer (managers only); it stays closed.
    func updateExpense(_ expense: QuickExpense, bill: UUID) throws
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
        // A claim clears the pair's "I didn't have any" (M9.10: a claim always wins); an unclaim keeps it.
        updated.hadNone = input.hadNone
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

    // MARK: Grocery splits and "I didn't have any" (M9d §1.5, §2.1, §2.4)

    /// A new bill's pre-filled claims (a grocery split, §1.5): each draft line's `claimants`, as `place` maps
    /// them to the bill's places (anyone not on the bill is left out; someone named twice counts once), share
    /// that line evenly. The bill with them, and the claims in the order they're sent: lines in step order,
    /// people in rank order (`BillMath.prefilledClaims`). A draft without claimants gives the bill back as it was.
    static func prefilling(_ draft: BillDraft, into bill: BillSnapshot,
                           place: (BillPerson) -> UUID?) throws -> (bill: BillSnapshot, claims: [BillMath.Claim]) {
        var groups: [UUID: [UUID]] = [:]
        for line in draft.lines where !line.claimants.isEmpty && bill.line(line.id) != nil {
            var ids: [UUID] = []
            for person in line.claimants {
                guard let id = place(person), bill.participant(id) != nil, !ids.contains(id) else { continue }
                ids.append(id)
            }
            if !ids.isEmpty { groups[line.id] = ids }
        }
        guard !groups.isEmpty else { return (bill, []) }
        let claims = BillMath.prefilledClaims(groups, in: bill.input).filter { $0.parts > 0 }
        return (try applyingClaims(claims, to: bill), claims)
    }

    /// Whether the device's user may mark `participant`'s place "I didn't have any" (§2.1, decision H2): their
    /// own place (`mine`), or, when they manage the bill, a guest's or a former member's. Never another
    /// member's, managers included (the server refuses it: "Only they can say they had none"). On a personal
    /// bill that's "You" and every guest. Whether the bill is open is the caller's to check.
    static func canMarkHadNone(_ participant: UUID, in bill: BillSnapshot, mine: UUID?, manages: Bool) -> Bool {
        guard let person = bill.participant(participant) else { return false }
        if participant == mine { return true }
        guard manages else { return false }
        switch person.kind {
        case .guest, .former: return true
        case .me, .member: return false
        }
    }

    /// Whether `setHadNone(hadNone, …)` would change nothing: the pair is already marked with no parts, or
    /// (unmarking) isn't marked.
    static func hasHadNone(_ hadNone: Bool, line: UUID, participant: UUID, in bill: BillSnapshot) -> Bool {
        let marked = bill.hadNone.contains(BillMath.LinePerson(lineID: line, participantID: participant))
        return hadNone ? marked && bill.parts(of: participant, line: line) == 0 : !marked
    }

    /// The bill with the pair marked (its claim goes: a mark has no parts) or unmarked (parts stay at 0).
    static func settingHadNone(_ hadNone: Bool, line: UUID, participant: UUID, in bill: BillSnapshot) -> BillSnapshot {
        var updated = bill
        let pair = BillMath.LinePerson(lineID: line, participantID: participant)
        if hadNone {
            updated.claims.removeAll { $0.lineID == line && $0.participantID == participant }
            updated.hadNone.insert(pair)
        } else {
            updated.hadNone.remove(pair)
        }
        return updated
    }

    // MARK: Quick expenses (M8 §6)

    /// A person as one store keeps them on a bill: the key that tells two people apart, the place's kind
    /// and its stored name.
    @MainActor struct Place: Hashable {
        var key: BillPerson
        var kind: BillSnapshot.Participant.Kind
        var name: String?
    }

    /// The bill a quick expense makes over `bill` (a new one, or the expense being edited): source
    /// `expense`, one-paid, `draft()`'s one line (an edited bill's line keeps its id), no extras, a place
    /// for each person in the split and for the payer outside it (then each of `always` not yet on it),
    /// the split's parts as claims, and the payer. People already on the edited bill keep their places
    /// (and positions); anyone else's place goes. `place` is how this store keeps a person (nil: refused).
    /// `placeID`, for a new expense saved under the bill its sheet previewed: the id a new place in the split
    /// gets, from the person as the sheet named them (`ExpenseForm.placeID`), so a tied penny lands where the
    /// preview showed it (one already on the bill gets a fresh one). The status is the caller's.
    @MainActor static func expense(_ expense: QuickExpense, over bill: BillSnapshot, always: [Place] = [],
                        place: (BillPerson) -> Place?, placeID: ((BillPerson) -> UUID)? = nil) throws -> BillSnapshot {
        let problems = expense.validate()
        if problems.contains(.amount) { throw BillStoreError.tooLarge }
        guard problems.isEmpty, let payerPerson = expense.payer else { throw BillStoreError.notFound }
        // The split without repeats (someone twice is one place), each with their weight.
        var split: [Place] = []
        var weights: [Int64] = []
        var named: [BillPerson: BillPerson] = [:]   // a place's key → the person as the sheet named them
        for (index, person) in expense.people.enumerated() {
            guard let each = place(person) else { throw BillStoreError.forbidden }
            guard !split.contains(where: { $0.key == each.key }) else { continue }
            split.append(each)
            named[each.key] = person
            weights.append(expense.weights?[index] ?? 1)
        }
        guard let payer = place(payerPerson) else { throw BillStoreError.forbidden }
        let parts = QuickSplit.parts(weights: weights)
        let draft = expense.draft()
        guard let drafted = draft.lines.first else { throw BillStoreError.notFound }

        var updated = bill
        updated.source = .expense
        updated.mode = .onePaid
        updated.currency = draft.currency
        updated.merchant = draft.merchant
        updated.billDate = draft.billDate
        updated.service = .zero
        updated.tip = .zero
        updated.tax = .zero
        updated.discount = .zero
        updated.receiptTotalMinor = nil
        updated.lines = [BillSnapshot.Line(id: bill.lines.first?.id ?? drafted.id, name: drafted.name, quantity: 1,
                                           unitPriceMinor: nil, totalMinor: drafted.totalMinor, position: 0)]
        var everyone = split
        for extra in [payer] + always where !everyone.contains(where: { $0.key == extra.key }) { everyone.append(extra) }
        func held(_ person: Place) -> BillSnapshot.Participant? {
            bill.participants.first { existing in
                switch person.kind {
                case .me: return existing.kind == .me
                case .member(let user): return existing.userID == user
                case .guest: return existing.isGuest && existing.name == person.name
                case .former: return false
                }
            }
        }
        var positions = bill.participants.map(\.position)
        var ids: [BillPerson: UUID] = [:]
        updated.participants = everyone.map { person in
            if let existing = held(person) {
                ids[person.key] = existing.id
                return existing
            }
            let position = BillRules.nextPosition(positions)
            positions.append(position)
            let wanted = named[person.key].flatMap { placeID?($0) }
            let id = wanted.flatMap { id in bill.participants.contains { $0.id == id } ? nil : id } ?? UUID()
            let new = BillSnapshot.Participant(id: id, kind: person.kind, name: person.name, position: position)
            ids[person.key] = new.id
            return new
        }.sorted { ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased()) }
        let lineID = updated.lines[0].id
        updated.claims = zip(split, parts).compactMap { person, parts in
            guard parts > 0, let id = ids[person.key] else { return nil }
            return BillMath.Claim(lineID: lineID, participantID: id, parts: parts)
        }.sorted { ($0.lineID.uuidString, $0.participantID.uuidString) < ($1.lineID.uuidString, $1.participantID.uuidString) }
        updated.payerParticipantID = ids[payer.key]
        return updated
    }

    // MARK: Settlements (M8 §2.6)

    /// A plan's rows within the server's bounds: 1…20 rows of 1…10⁹ each, two different people, none a
    /// former member, and a converted plan's paid fields valid. `.paymentTooLarge` / `.paymentRefused`.
    static func requireRecordable(_ plan: SettlementPlan) throws {
        guard !plan.rows.isEmpty, plan.rows.count <= ServerBounds.settlementMaxRows else { throw BillStoreError.paymentTooLarge }
        for row in plan.rows {
            guard (1...ServerBounds.billMaxMinor).contains(row.amountMinor) else { throw BillStoreError.paymentTooLarge }
            guard row.from != row.to, row.from != .former, row.to != .former else { throw BillStoreError.paymentRefused }
            guard BillDraft.validCurrency(row.currency) == row.currency else { throw BillStoreError.paymentRefused }
        }
        if let paid = plan.paid {
            guard (0...ServerBounds.billMaxMinor).contains(paid.minor), BillDraft.validCurrency(paid.currency) == paid.currency,
                  BillDraft.validDate(paid.fxDate) == paid.fxDate, paid.fxDate >= "1999-01-04" else { throw BillStoreError.paymentRefused }
        }
    }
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

    /// "You" and every guest, on an open bill (the device's user manages every personal bill).
    func canMarkHadNone(for participant: UUID, in bill: BillSnapshot) -> Bool {
        bill.isOpen && BillRules.canMarkHadNone(participant, in: bill, mine: myParticipantID(in: bill), manages: true)
    }

    /// Personal bills never carry a receipt id (grocery splits are shared-list bills, M9d §1.5); a draft's
    /// line claimants ("You" and guests) are pre-filled all the same.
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
        bill = try BillRules.prefilling(draft, into: bill) { person in
            switch person {
            case .me: return me.id
            case .guest(let name): return BillRules.guestName(name).flatMap { ids[.guest(name: $0)] }
            case .member: return nil
            }
        }.bill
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

    /// One write: a mark is the pair's claim record with no parts (`BillClaim.hadNone`).
    func setHadNone(_ hadNone: Bool, line: UUID, participant: UUID, bill id: UUID) throws {
        guard let current = bill(id: id) else { throw BillStoreError.notFound }
        try BillRules.requireOpen(current)
        guard current.line(line) != nil, current.participant(participant) != nil else { throw BillStoreError.notFound }
        guard !hadNone || BillRules.canMarkHadNone(participant, in: current, mine: myParticipantID(in: current), manages: true) else {
            throw BillStoreError.forbidden
        }
        guard !BillRules.hasHadNone(hadNone, line: line, participant: participant, in: current) else { return }
        try edit(id) { bill in
            bill = BillRules.settingHadNone(hadNone, line: line, participant: participant, in: bill)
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
            bill.hadNone = bill.hadNone.filter { $0.participantID != participant }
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
            bill.hadNone = bill.hadNone.filter { $0.lineID != line }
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

    /// Deletes the payment `id` is part of: the row and the rest of its group, as `remove(settlements:)` does (M8
    /// milestone review: a group is one payment, never taken back in part).
    func deleteSettlement(_ id: UUID) throws {
        let all = (try? context.fetch(FetchDescriptor<BillSettlement>())) ?? []
        let group = all.first { $0.id == id }?.groupID
        for record in all where record.id == id || (group != nil && record.groupID == group) { context.delete(record) }
        try save()
    }

    // MARK: M8: settle up and quick expenses (docs/plans/designs/M8-balances.md §2.6, §6)

    /// Records a plan on a personal scope (`listID` nil: unlisted personal bills): one settlement per row,
    /// written together, a group's sharing its id and a converted one's paid fields. Always confirmed:
    /// nobody else is asked. Parties are "You" and guests; nothing is written unless every row is valid.
    @discardableResult
    func record(_ plan: SettlementPlan, listID: UUID?) throws -> [UUID] {
        try BillRules.requireRecordable(plan)
        let group = plan.rows.count > 1 || plan.paid != nil ? plan.groupID ?? UUID() : nil
        let time = now()
        var records: [BillSettlement] = []
        for row in plan.rows {
            let record = BillSettlement()
            func set(_ party: BillSettlementSnapshot.Party, isMe: inout Bool, name: inout String?) throws {
                switch party {
                case .me: isMe = true
                case .guest(let guest):
                    guard let bounded = BillRules.guestName(guest) else { throw BillStoreError.paymentRefused }
                    name = bounded
                case .former: throw BillStoreError.paymentRefused
                case .member: throw BillStoreError.forbidden
                }
            }
            try set(row.from, isMe: &record.fromIsMe, name: &record.fromName)
            try set(row.to, isMe: &record.toIsMe, name: &record.toName)
            guard record.fromIsMe != record.toIsMe || record.fromName != record.toName else { throw BillStoreError.paymentRefused }
            record.amountMinor = Int(row.amountMinor)
            record.currency = row.currency
            record.listID = listID
            record.settledAt = time
            record.createdAt = time
            record.groupID = group
            if let paid = plan.paid {
                record.paidAmountMinor = Int(paid.minor)
                record.paidCurrency = paid.currency
                record.fxDate = paid.fxDate
            }
            records.append(record)
        }
        for record in records { context.insert(record) }
        try save()
        return records.map(\.id)
    }

    /// The device's user records and takes back every personal payment.
    func canRemove(_ settlements: [BillSettlementSnapshot]) -> Bool { !settlements.isEmpty }
    func canRestore(_ settlements: [BillSettlementSnapshot]) -> Bool { !settlements.isEmpty }

    /// Deletes the payment: these rows and the rest of their groups (CloudKit deletes them on the user's
    /// other devices).
    func remove(settlements: [BillSettlementSnapshot]) throws {
        let ids = Set(settlements.map(\.id)), groups = Set(settlements.compactMap(\.groupID))
        let all = (try? context.fetch(FetchDescriptor<BillSettlement>())) ?? []
        for record in all where ids.contains(record.id) || record.groupID.map(groups.contains) == true { context.delete(record) }
        try save()
    }

    /// Writes back the rows of a payment that was removed (the toast's Undo), under their own ids.
    func restore(settlements: [BillSettlementSnapshot]) throws {
        let held = Set(((try? context.fetch(FetchDescriptor<BillSettlement>())) ?? []).map(\.id))
        for settlement in settlements where !held.contains(settlement.id) {
            let record = BillSettlement()
            record.id = settlement.id
            record.listID = settlement.listID
            record.billID = settlement.billID
            func set(_ party: BillSettlementSnapshot.Party, isMe: inout Bool, name: inout String?) {
                switch party {
                case .me: isMe = true
                case .guest(let guest): name = guest
                case .member, .former: break
                }
            }
            set(settlement.from, isMe: &record.fromIsMe, name: &record.fromName)
            set(settlement.to, isMe: &record.toIsMe, name: &record.toName)
            record.amountMinor = Int(settlement.amountMinor)
            record.currency = settlement.currency
            record.settledAt = settlement.settledAt
            record.createdAt = settlement.createdAt ?? now()
            record.groupID = settlement.groupID
            record.paidAmountMinor = settlement.paidMinor.map { Int($0) }
            record.paidCurrency = settlement.paidCurrency
            record.fxDate = settlement.fxDate
            context.insert(record)
        }
        try save()
    }

    /// How a personal bill keeps a person: "You", or a guest by their bounded name (never a member).
    private static func place(_ person: BillPerson) -> BillRules.Place? {
        switch person {
        case .me: return BillRules.Place(key: .me, kind: .me, name: nil)
        case .guest(let typed):
            guard let name = BillRules.guestName(typed) else { return nil }
            return BillRules.Place(key: .guest(name: name), kind: .guest, name: name)
        case .member: return nil
        }
    }

    /// One write of the whole bill, closed: nobody picks, nothing announces. "You" is on every personal bill.
    @discardableResult
    func createExpense(_ expense: QuickExpense, listID: UUID?) throws -> BillSnapshot {
        // Under the id the sheet previewed it with, unless a bill has it (then its pennies may differ by one).
        let id = expense.billID.flatMap { self.bill(id: $0) == nil ? $0 : nil } ?? UUID()
        var base = BillSnapshot(id: id)
        base.listID = listID
        base.createdAt = now()
        var bill = try BillRules.expense(expense, over: base, always: [BillRules.Place(key: .me, kind: .me, name: nil)],
                                         place: Self.place,
                                         placeID: id == expense.billID ? { ExpenseForm.placeID(billID: id, person: $0) } : nil)
        bill.status = .closed
        bill.closedAt = now()
        try BillRules.requireWithinBounds(bill)
        let record = Bill()
        record.id = bill.id
        record.createdAt = bill.createdAt ?? now()
        context.insert(record)
        record.apply(bill, in: context, now: now())
        try save()
        return record.snapshot()
    }

    func updateExpense(_ expense: QuickExpense, bill id: UUID) throws {
        try edit(id) { bill in
            guard bill.source == .expense else { throw BillStoreError.forbidden }
            var updated = try BillRules.expense(expense, over: bill, always: [BillRules.Place(key: .me, kind: .me, name: nil)],
                                                place: Self.place)
            updated.status = .closed
            updated.closedAt = bill.closedAt ?? now()
            try BillRules.requireWithinBounds(updated)
            bill = updated
        }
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
