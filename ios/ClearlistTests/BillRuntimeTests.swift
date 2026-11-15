//
//  BillRuntimeTests.swift
//  ClearlistTests
//
//  What the B5 simplification (bills runtime) must leave as it was, pinned before it: the order every bills sort gives,
//  ties and mixed-case ids included (IOS-E03: each sort is checked against the same sort written as it was, with the id
//  strings built on every comparison), and what a burst of realtime rows ends as (IOS-E01: what a pull of the same rows
//  shows, in the same order).
//

import Foundation
import Observation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private let unit = BillMath.partsPerUnit
private let samUser = "00000000-0000-4000-8000-00000000005a"

/// Ids whose strings first differ at a digit against a letter (written in either case), at the start, at the end and
/// beside a dash, with the extremes and the zero id; then some at random: every comparison a sort's tie-break meets.
private let crafted: [UUID] = [
    "00000000-0000-4000-8000-00000000000A", "00000000-0000-4000-8000-000000000009", "00000000-0000-4000-8000-00000000000b",
    "A0000000-0000-4000-8000-000000000000", "90000000-0000-4000-8000-000000000000", "b0000000-0000-4000-8000-000000000000",
    "0000000a-0000-4000-8000-000000000000", "00000009-0000-4000-8000-000000000000", "00000000-a000-4000-8000-000000000000",
    "00000000-9000-4000-8000-000000000000", "00000000-0000-4000-F000-000000000000", "00000000-0000-4000-8000-F00000000000",
    "00000000-0000-4000-8000-100000000000", "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF", "ffffffff-ffff-4fff-bfff-fffffffffffe",
    "00000000-0000-0000-0000-000000000000",
].map { UUID(uuidString: $0)! } + (0..<16).map { _ in UUID() }

/// An id as a row carries it: upper and lower case in turn (the server writes lower case; an older or hand-made row may not).
private func mixed(_ id: UUID, _ index: Int) -> String { index % 2 == 0 ? id.uuidString : lower(id) }

/// The sorts as they were written before B5, building the ids' strings on every comparison: the order the new keys must give.
private enum Before {
    static func byPosition(_ people: [BillSnapshot.Participant]) -> [BillSnapshot.Participant] {
        people.sorted { ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased()) }
    }
    static func lines(_ lines: [BillSnapshot.Line]) -> [BillSnapshot.Line] {
        lines.sorted { ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased()) }
    }
    static func stepOrder(_ lines: [BillMath.Line]) -> [BillMath.Line] {
        lines.sorted { ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased()) }
    }
    static func claims(_ claims: [BillMath.Claim]) -> [BillMath.Claim] {
        claims.sorted { ($0.lineID.uuidString, $0.participantID.uuidString) < ($1.lineID.uuidString, $1.participantID.uuidString) }
    }
    static func newestFirst(_ bills: [BillSnapshot]) -> [BillSnapshot] {
        bills.sorted { ($0.createdAt ?? .distantFuture, $0.id.uuidString) > ($1.createdAt ?? .distantFuture, $1.id.uuidString) }
    }
    static func newestFirst(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { ($0.createdAt ?? .distantFuture, $0.id.uuidString) > ($1.createdAt ?? .distantFuture, $1.id.uuidString) }
    }
    static func declinedNewestFirst(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { ($0.declinedAt ?? .distantPast, $0.id.uuidString) > ($1.declinedAt ?? .distantPast, $1.id.uuidString) }
    }
    static func oldestFirst(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { ($0.createdAt ?? .distantPast, $0.id.uuidString) < ($1.createdAt ?? .distantPast, $1.id.uuidString) }
    }
    static func recurrences(_ templates: [RecurrenceSnapshot]) -> [RecurrenceSnapshot] {
        templates.sorted { ($0.name, $0.id.uuidString) < ($1.name, $1.id.uuidString) }
    }
    static func byLowerID(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { $0.id.uuidString.lowercased() < $1.id.uuidString.lowercased() }
    }
    static func lowerIDs(_ ids: [UUID]) -> [UUID] {
        ids.sorted { PartyKey.precedes($0.uuidString.lowercased(), $1.uuidString.lowercased()) }
    }
    static func upperIDs(_ ids: [UUID]) -> [UUID] { ids.sorted { $0.uuidString < $1.uuidString } }
    /// `BalanceMath.history`: settled (else created) newest first, then created newest first, then the id string.
    static func history(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { first, second in
            let (a, b) = (first.settledAt ?? first.createdAt ?? .distantPast, second.settledAt ?? second.createdAt ?? .distantPast)
            if a != b { return a > b }
            let (c, d) = (first.createdAt ?? .distantPast, second.createdAt ?? .distantPast)
            if c != d { return c > d }
            return PartyKey.precedes(first.id.uuidString.lowercased(), second.id.uuidString.lowercased())
        }
    }
    /// `PaymentRows.group`: a group's rows together, the groups in their first row's order by id.
    static func group(_ settlements: [BillSettlementSnapshot]) -> [[BillSettlementSnapshot]] {
        var order: [UUID] = []
        var byKey: [UUID: [BillSettlementSnapshot]] = [:]
        for settlement in settlements.sorted(by: { $0.id.uuidString.lowercased() < $1.id.uuidString.lowercased() }) {
            let key = settlement.groupID ?? settlement.id
            if byKey[key] == nil { order.append(key) }
            byKey[key, default: []].append(settlement)
        }
        return order.compactMap { byKey[$0] }
    }
    /// `BalanceMath`'s bill and settlement order: created oldest first (none first), then the lowercase id string.
    static func createdThenID(_ a: (Date?, UUID), _ b: (Date?, UUID)) -> Bool {
        let (x, y) = (a.0 ?? .distantPast, b.0 ?? .distantPast)
        if x != y { return x < y }
        return PartyKey.precedes(a.1.uuidString.lowercased(), b.1.uuidString.lowercased())
    }
}

private func date(_ text: String) -> Date { SupabaseTimestamp.parse(text)! }

/// Counts how often a screen reading `read` would be told to redraw: observed once, and again after each time it's told,
/// as a redrawn screen reads again.
@MainActor private final class Redraws {
    private(set) var count = 0
    private var told = false
    private let read: @MainActor () -> Void

    init(_ read: @escaping @MainActor () -> Void) {
        self.read = read
        observe()
    }

    private func observe() {
        told = false
        withObservationTracking { read() } onChange: { [weak self] in
            MainActor.assumeIsolated { self?.told = true }
        }
    }

    /// Counts a redraw when the screen was told since the last check, and observes again.
    func check() {
        guard told else { return }
        count += 1
        observe()
    }
}

// MARK: - The order of every bills sort (IOS-E03)

@MainActor
@Suite struct BillOrderTests {
    /// The key the bills sorts break their ties with (`UUID.sortsBefore`): one id sorts before another exactly when its
    /// string does, upper case or lower, which is also how `PartyKey.precedes` orders the lower-case strings: every hex
    /// digit at every place against every other, the crafted ids and 300 at random, both ways round.
    @Test func idsSortByTheirBytesAsTheirStringsDo() {
        var mismatches: [String] = []
        func compare(_ ids: [UUID]) {
            for a in ids {
                for b in ids {
                    let upper = a.uuidString < b.uuidString, lowered = lower(a) < lower(b), utf8 = PartyKey.precedes(lower(a), lower(b))
                    if a.sortsBefore(b) != upper || upper != lowered || lowered != utf8 { mismatches.append("\(a) \(b)") }
                }
            }
        }
        let zero = Array("00000000-0000-0000-0000-000000000000")
        for place in zero.indices where zero[place] != "-" {
            compare(Array("0123456789abcdefABCDEF").map { digit in
                var text = zero
                text[place] = digit
                return UUID(uuidString: String(text))!
            })
        }
        compare(crafted + (0..<300).map { _ in UUID() })
        #expect(mismatches.isEmpty, "\(mismatches.prefix(5))")
        #expect(!crafted[0].sortsBefore(crafted[0]) && crafted[1].sortsBefore(crafted[0]), "Strict, and 9 before A")
    }

    /// A shared list's rows into snapshots: bills newest first (none as newest), each bill's places by position and lines
    /// in step order, claims by line then place, payments newest first, declined ones by when, templates by name; ties
    /// on the first key by id, whatever the case the row wrote it in.
    @Test func sharedSnapshotsKeepTheirOrderOnTiesAndMixedCaseIDs() throws {
        let list = UUID(), bill = UUID()
        let times: [Any] = [NSNull(), "2026-11-12T10:00:00.000000+00:00", "2026-11-12T09:00:00.000000+00:00"]
        var tables = BillTables()
        tables.upsert(["id": lower(bill), "list_id": lower(list), "currency": "GBP", "status": "open", "mode": "one_paid",
                       "source": "manual", "created_at": times[1]], table: "bills")
        for (index, id) in crafted.enumerated() {
            tables.upsert(["id": mixed(id, index), "list_id": lower(list), "currency": "GBP", "status": "open", "mode": "one_paid",
                           "source": "manual", "created_at": times[index % 3]], table: "bills")
            tables.upsert(["id": mixed(id, index + 1), "bill_id": lower(bill), "list_id": lower(list), "kind": "guest",
                           "name": "P\(index)", "position": index % 3], table: "bill_participants")
            tables.upsert(["id": mixed(id, index), "bill_id": lower(bill), "list_id": lower(list), "name": "L\(index)", "quantity": 1,
                           "total_minor": 100, "position": index % 2], table: "bill_lines")
            for line in crafted.prefix(4) {
                tables.upsert(["line_id": lower(line), "participant_id": mixed(id, index), "bill_id": lower(bill), "list_id": lower(list),
                               "parts": unit], table: "bill_claims")
            }
            tables.upsert(["id": mixed(id, index), "list_id": lower(list), "from_guest": "Jo", "to_guest": "Al", "amount_minor": 100 + index,
                           "currency": "GBP", "created_at": times[index % 3]], table: "bill_settlements")
            tables.upsert(["id": lower(UUID()), "list_id": lower(list), "from_guest": "Jo", "to_guest": "Al", "amount_minor": 1, "currency": "GBP",
                           "deleted_at": "2026-11-12T11:00:00Z", "declined_at": index % 2 == 0 ? "2026-11-12T11:00:00Z" : "2026-11-12T08:00:00Z"],
                          table: "bill_settlements")
            tables.upsert(["id": mixed(id, index), "list_id": lower(list), "name": index % 2 == 0 ? "Rent" : "Gym", "amount_minor": 1000,
                           "repeats": "monthly", "anchor_date": "2026-11-01", "shares": [[String: Any]]()], table: BillTables.recurrences)
        }
        let bills = BillWire.snapshots(tables)
        #expect(bills.count == crafted.count + 1 && bills.map(\.id) == Before.newestFirst(bills).map(\.id))
        let shown = try #require(bills.first { $0.id == bill })
        #expect(shown.participants.count == crafted.count && shown.participants == Before.byPosition(shown.participants))
        #expect(shown.lines.count == crafted.count && shown.lines == Before.lines(shown.lines))
        #expect(shown.claims.count == 4 * crafted.count && shown.claims == Before.claims(shown.claims))
        let settlements = BillWire.settlements(tables)
        #expect(settlements.count == crafted.count && settlements == Before.newestFirst(settlements))
        let declined = BillWire.declinedSettlements(tables, since: .distantPast)
        #expect(declined.count == crafted.count && declined == Before.declinedNewestFirst(declined))
        let templates = BillWire.recurrences(tables)
        #expect(templates.count == crafted.count && templates == Before.recurrences(templates))
    }

    /// The store's own sorts: a payment's rows by id, the payments to confirm oldest first, and a pull's lists by id (the
    /// order of the `in.(…)` it asks for).
    @Test func theStoresPaymentsAndPullKeepTheirOrder() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let list = UUID(), group = UUID()
        let server = device.server
        let at = server.clock
        for id in crafted.prefix(8) {
            server.putSettlement(list: list, id: id, from: samUser, to: device.me, amount: 100, status: "pending", createdBy: samUser,
                                 group: group, at: at)
        }
        for (index, id) in crafted.dropFirst(8).prefix(12).enumerated() {
            server.putSettlement(list: list, id: id, from: samUser, to: device.me, amount: 200, status: "pending", createdBy: samUser,
                                 at: index % 3 == 0 ? at.addingTimeInterval(-60) : at)
        }
        await device.bills.refresh(listIDs: [list])
        let settlements = device.bills.settlements(listID: list)
        #expect(settlements.count == 20)
        let grouped = try #require(settlements.first { $0.groupID == group })
        let payment = device.bills.payment(of: grouped)
        #expect(payment.count == 8 && payment == Before.byLowerID(payment))
        var seen: Set<UUID> = []
        let expected = Before.oldestFirst(settlements.filter(device.bills.canAnswer)).filter { seen.insert($0.groupID ?? $0.id).inserted }
        #expect(device.bills.toConfirm(listIDs: [list]).map(\.id) == expected.map(\.id) && expected.count == 13)

        let lists = Array(crafted.suffix(10))
        server.clearLog()
        await device.bills.refresh(listIDs: lists)
        let query = try #require(server.log.first { $0.method == "GET" && $0.path == "/rest/v1/bills" }?.query)
        #expect(query.hasPrefix("list_id=in.(\(Before.upperIDs(lists).map(lower).joined(separator: ",")))&"), "\(query)")
    }

    /// Personal bills: places by position and claims by line then place as SwiftData reads them; of two records for one
    /// pair at the same time and parts, the one with the later id string is the one a write keeps; a quick expense's
    /// places and claims in the same orders.
    @Test func personalBillsAndExpensesKeepTheirOrder() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                           ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let store = LocalBillStore(context: context)
        var draft = BillDraft(currency: "GBP")
        draft.lines = crafted.prefix(6).enumerated().map { BillDraft.Line(id: $0.element, name: "L\($0.offset)", quantity: 1, totalMinor: 100) }
        let made = try store.create(draft: draft, listID: nil, people: [.me] + (0..<9).map { .guest(name: "G\($0)") }, payer: .me,
                                    mode: .onePaid)
        let record = try #require(try context.fetch(FetchDescriptor<Bill>()).first)
        for (index, person) in (record.storedParticipants ?? []).enumerated() { person.position = index % 2 }
        for (index, line) in (record.storedLines ?? []).enumerated() { line.position = index % 2 }
        let time = Date(timeIntervalSince1970: 1_794_480_000)
        let lines = made.lines.map(\.id), people = made.participants.map(\.id)
        for line in lines.prefix(3) {
            for person in people {
                let claim = BillClaim()
                claim.lineID = line
                claim.participantID = person
                claim.parts = Int(unit)
                claim.updatedAt = time
                context.insert(claim)
                claim.bill = record
            }
        }
        // Two records for one pair, as two devices left them: the same time and parts.
        let twins = [crafted[0], crafted[1]].map { id -> BillClaim in
            let claim = BillClaim()
            claim.id = id
            claim.lineID = lines[5]
            claim.participantID = people[0]
            claim.parts = Int(unit)
            claim.updatedAt = time
            context.insert(claim)
            claim.bill = record
            return claim
        }
        try context.save()
        let read = record.snapshot()
        #expect(read.participants.count == 10 && read.participants == Before.byPosition(read.participants))
        #expect(read.lines == Before.lines(read.lines))
        #expect(read.claims.count == 31 && read.claims == Before.claims(read.claims))
        try store.setClaim(parts: unit, line: lines[4], participant: people[1], bill: made.id)
        let kept = try context.fetch(FetchDescriptor<BillClaim>()).filter { $0.lineID == lines[5] && $0.participantID == people[0] }
        let winner = twins.map(\.id).max { $0.uuidString < $1.uuidString }
        #expect(kept.map(\.id) == [winner].compactMap { $0 }, "The later id string wins a tie")

        // A quick expense over a bill whose places share positions: each keeps its place.
        var over = BillSnapshot(id: UUID())
        over.participants = [BillSnapshot.Participant(id: crafted[3], kind: .me, name: nil, position: 0)]
            + crafted.prefix(9).dropFirst(1).enumerated().compactMap { index, id in
                id == crafted[3] ? nil : BillSnapshot.Participant(id: id, kind: .guest, name: "G\(index)", position: index % 2)
            }
        let guests = over.participants.compactMap(\.name)
        let expense = QuickExpense(name: "Taxi", amountMinor: 1000, currency: "GBP", date: "2026-11-12", payer: .me,
                                   people: [.me] + guests.map { .guest(name: $0) }, weights: nil)
        let made2 = try BillRules.expense(expense, over: over, place: { person in
            switch person {
            case .me: BillRules.Place(key: .me, kind: .me, name: nil)
            case .guest(let name): BillRules.Place(key: .guest(name: name), kind: .guest, name: name)
            case .member: nil
            }
        })
        #expect(made2.participants.count == over.participants.count && made2.participants == Before.byPosition(made2.participants))
        #expect(made2.claims.count == over.participants.count && made2.claims == Before.claims(made2.claims))
    }

    /// The split's step order, the bill's lines, the people a bill lists (me first) and the text "Share as Text" sends.
    @Test func theSplitAndTheBillTextKeepTheirOrder() throws {
        let mathLines = crafted.enumerated().map { BillMath.Line(id: $0.element, position: $0.offset % 3, quantity: 1, totalMinor: 100) }
        #expect(BillMath.stepOrder(mathLines.reversed()) == Before.stepOrder(mathLines))
        let lines = crafted.enumerated().map {
            BillSnapshot.Line(id: $0.element, name: "L\($0.offset)", quantity: 1, unitPriceMinor: nil, totalMinor: 100, position: $0.offset % 3)
        }
        #expect(BillSnapshot.sortedLines(lines.reversed()) == Before.lines(lines))

        var bill = BillSnapshot(id: UUID())
        bill.participants = crafted.prefix(12).enumerated().map { index, id in
            BillSnapshot.Participant(id: id, kind: index == 5 ? .me : .guest, name: String(format: "G%02d", index), position: index % 2)
        }
        bill.lines = [BillSnapshot.Line(id: UUID(), name: "Dal", quantity: 1, unitPriceMinor: nil, totalMinor: 1200, position: 0)]
        bill.payerParticipantID = crafted[5]
        let names = BillNames()
        let me = try #require(bill.participants.first { $0.kind == .me })
        let others = bill.participants.filter { $0.kind != .me }
        let ordered = names.ordered(bill)
        #expect(ordered.first == me)
        #expect(Array(ordered.dropFirst()) == others.sorted { ($0.position, $0.id.uuidString) < ($1.position, $1.id.uuidString) })
        let text = BillText.summary(bill, result: try #require(bill.result), names: names, locale: Locale(identifier: "en_GB"))
        let byText = bill.participants.sorted { ($0.position, $0.id.uuidString) < ($1.position, $1.id.uuidString) }.map(names.name)
        let found = byText.compactMap { name in text.range(of: "\n\(name) ").map { (name, $0.lowerBound) } }
        #expect(found.count == byText.count && found.map(\.1) == found.map(\.1).sorted(), "People in position, then id, order:\n\(text)")
    }

    /// Balances: the history's ties, a pending payment's ids, the payments' rows grouped, a payment's rows, the waiting
    /// rows' ties; and which spelling of a guest a ledger keeps, which follows the order of bills (created, then id), of a
    /// bill's people (position, then id) and of payments.
    @Test func balancesKeepTheirOrderOnTies() throws {
        let at = Date(timeIntervalSince1970: 1_794_480_000)
        let me = "00000000-0000-4000-8000-0000000000ee"
        func settlement(_ id: UUID, _ index: Int, group: UUID? = nil, status: BillSettlementStatus = .confirmed) -> BillSettlementSnapshot {
            var settlement = BillSettlementSnapshot(id: id, listID: nil, billID: nil, from: .member(userID: samUser), to: .member(userID: me),
                                                    amountMinor: 100, currency: "GBP", settledAt: index % 3 == 0 ? nil : at,
                                                    createdBy: samUser, createdAt: index % 2 == 0 ? at : at.addingTimeInterval(-60))
            settlement.groupID = group
            settlement.status = status
            return settlement
        }
        let confirmed = crafted.enumerated().map { settlement($0.element, $0.offset) }
        #expect(BalanceMath.history(confirmed.reversed()) == Before.history(confirmed))
        let group = UUID()
        let grouped = crafted.enumerated().map { settlement($0.element, $0.offset, group: $0.offset % 4 == 0 ? group : nil) }
        #expect(PaymentRows.group(grouped.reversed()) == Before.group(grouped))
        #expect(BalanceHistory.payment(of: grouped[0], in: grouped.reversed()) == Before.byLowerID(grouped.filter { $0.groupID == group }))
        let pending = crafted.enumerated().map { settlement($0.element, $0.offset, status: .pending) }
        let ledger = BalanceMath.ledger(bills: [], settlements: pending.reversed())
        #expect(ledger.pending.count == 1 && ledger.pending[0].settlementIDs == Before.lowerIDs(crafted))
        let alike = crafted.prefix(10).map { id -> BillSettlementSnapshot in
            var one = settlement(id, 0, status: .pending)
            one.settledAt = at
            return one
        }
        let rows = PaymentRows.rows(live: alike.reversed(), declined: [], me: me, names: BalanceNames(myKey: PartyKey.member(me)),
                                    ledger: BalanceMath.ledger(bills: [], settlements: alike))
        #expect(rows.count == 10 && Set(rows.map(\.role)).count == 1 && Set(rows.map(\.date)).count == 1)
        #expect(rows.map(\.id) == Before.lowerIDs(alike.map(\.id)), "Same role and day: by id")

        // A guest spelled two ways is one party, named as the first bill (created, then id) spelled them.
        func bill(_ id: UUID, created: Date?, guests: [(UUID, String, Int)]) -> BillSnapshot {
            var bill = BillSnapshot(id: id)
            bill.createdAt = created
            bill.participants = [BillSnapshot.Participant(id: UUID(), kind: .me, name: nil, position: 0)]
                + guests.map { BillSnapshot.Participant(id: $0.0, kind: .guest, name: $0.1, position: $0.2) }
            bill.lines = [BillSnapshot.Line(id: UUID(), name: "Dal", quantity: 1, unitPriceMinor: nil, totalMinor: 1000, position: 0)]
            bill.payerParticipantID = bill.participants[0].id
            return bill
        }
        let spellings = ["sam", "SAM", "Sam", "sAm"]
        let bills = crafted.prefix(4).enumerated().map { bill($0.element, created: $0.offset == 3 ? nil : at, guests: [(UUID(), spellings[$0.offset], 1)]) }
        let first = bills.sorted { Before.createdThenID(($0.createdAt, $0.id), ($1.createdAt, $1.id)) }[0]
        #expect(BalanceMath.ledger(bills: bills.reversed(), settlements: []).parties[PartyKey.guest("Sam")]?.name
                == first.participants[1].name)
        let tied = bills.prefix(3).map { $0 }.map { var each = $0; each.createdAt = at; return each }
        let firstTied = tied.sorted { Before.createdThenID(($0.createdAt, $0.id), ($1.createdAt, $1.id)) }[0]
        #expect(BalanceMath.ledger(bills: tied.reversed(), settlements: []).parties[PartyKey.guest("Sam")]?.name
                == firstTied.participants[1].name)
        let onePlace = bill(UUID(), created: at, guests: crafted.prefix(4).enumerated().map { ($0.element, spellings[$0.offset], 1) })
        let firstPlace = Before.byPosition(onePlace.participants.filter { $0.kind == .guest })[0]
        #expect(BalanceMath.ledger(bills: [onePlace], settlements: []).parties[PartyKey.guest("Sam")]?.name == firstPlace.name)
        let paid = crafted.prefix(4).enumerated().map { index, id in
            BillSettlementSnapshot(id: id, listID: nil, billID: nil, from: .guest(name: spellings[index]), to: .me, amountMinor: 100,
                                   currency: "GBP", settledAt: at, createdBy: nil, createdAt: at)
        }
        let firstPaid = paid.sorted { Before.createdThenID(($0.createdAt, $0.id), ($1.createdAt, $1.id)) }[0]
        guard case let .guest(name) = firstPaid.from else { Issue.record("a guest"); return }
        #expect(BalanceMath.ledger(bills: [], settlements: paid.reversed()).parties[PartyKey.guest("Sam")]?.name == name)
    }

    /// The pick banners dismissed together are kept in id order, after the ones already kept.
    @Test func dismissedBannersKeepTheirOrder() throws {
        let suite = "bill-banners-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        BillBannerStore.save(Set(crafted.prefix(3)), defaults)
        BillBannerStore.save(Set(crafted), defaults)
        let kept = Before.upperIDs(Array(crafted.prefix(3)))
        #expect(BillBannerStore.ordered(defaults) == kept + Before.upperIDs(crafted.filter { !kept.contains($0) }))
    }
}

// MARK: - A burst of realtime rows (IOS-E01)

/// What a list shows: its bills, payments, templates and declined payments, in their order.
@MainActor private struct Shown: Equatable {
    var bills: [BillSnapshot]
    var settlements: [BillSettlementSnapshot]
    var recurrences: [RecurrenceSnapshot]
    var declined: [BillSettlementSnapshot]?

    init(_ store: SharedBills, _ listID: UUID) {
        bills = store.bills(listID: listID)
        settlements = store.settlements(listID: listID)
        recurrences = store.recurrences(listID: listID)
        declined = store.heldDeclined(listID: listID)
    }
}

/// Sam's bill as the list's channel carries it, row by row as the server stores them (71 rows): the bill, five places
/// (two at one position), 30 lines (two at each position), the payer, 30 claims, two payments recorded at one time, a
/// late copy of a line older than the one held, and the fifth place removed for good (a key-only DELETE).
@MainActor private func samsBill(on list: UUID, server: BillServer, me: String) -> (bill: UUID, places: [UUID], changes: [RealtimePostgresChange]) {
    var changes: [RealtimePostgresChange] = []
    func put(_ table: String, _ row: [String: Any], _ kind: RealtimePostgresChange.Kind = .insert) {
        server.put(table, row, by: samUser)
        guard let key = BillTables.key(table: table, row: row), let stored = server.row(table, key) else { return }
        changes.append(RealtimePostgresChange(kind: kind, table: table, record: stored, oldRecord: [:]))
    }
    let bill = UUID(), b = lower(bill), l = lower(list)
    put("bills", ["id": b, "list_id": l, "source": "manual", "mode": "one_paid", "currency": "GBP", "status": "open", "merchant": "Sam's",
                  "created_by": samUser, "payer_participant_id": NSNull(), "service_minor": 0, "service_split": "pro_rata", "tip_minor": 0,
                  "tip_split": "pro_rata", "tax_minor": 0, "tax_split": "pro_rata", "discount_minor": 0, "discount_split": "pro_rata"])
    let places = (0..<5).map { _ in UUID() }
    for (index, id) in places.enumerated() {
        var row: [String: Any] = ["id": mixed(id, index), "bill_id": b, "position": [0, 1, 1, 2, 3][index]]
        switch index {
        case 0: row["user_id"] = samUser; row["kind"] = "member"; row["name"] = "Sam"
        case 1: row["user_id"] = me; row["kind"] = "member"; row["name"] = "Me"
        default: row["kind"] = "guest"; row["name"] = ["Jo", "Al", "Bo"][index - 2]
        }
        put("bill_participants", row)
    }
    let lines = (0..<30).map { _ in UUID() }
    for (index, id) in lines.enumerated() {
        put("bill_lines", ["id": mixed(id, index), "bill_id": b, "name": "Line \(index)", "quantity": 1, "total_minor": 100 + index,
                           "position": index / 2])
    }
    var payer = server.row("bills", b) ?? [:]
    payer["payer_participant_id"] = lower(places[0])
    put("bills", payer, .update)
    for (index, line) in lines.enumerated() {
        put("bill_claims", ["line_id": lower(line), "participant_id": lower(places[index % 4]), "bill_id": b, "parts": unit])
    }
    for _ in 0..<2 {
        put("bill_settlements", ["id": lower(UUID()), "list_id": l, "bill_id": NSNull(), "from_user_id": samUser, "to_user_id": me,
                                 "amount_minor": 500, "currency": "GBP", "settled_at": "2026-11-12T10:00:00Z",
                                 "created_at": "2026-11-12T10:00:00.000000+00:00", "created_by": samUser])
    }
    var late = server.row("bill_lines", lower(lines[0])) ?? [:]
    late["name"] = "An older name"
    late["updated_at"] = "2026-11-12T09:00:00.000000+00:00"
    changes.append(RealtimePostgresChange(kind: .update, table: "bill_lines", record: late, oldRecord: [:]))
    server.tables["bill_participants"]?[lower(places[4])] = nil
    changes.append(RealtimePostgresChange(kind: .delete, table: "bill_participants", record: [:], oldRecord: ["id": lower(places[4])]))
    return (bill, Array(places.prefix(4)), changes)
}

@MainActor
@Suite(.serialized) struct BillBurstTests {
    /// One bill made on another phone arrives as 71 rows; once they've all been applied, the list shows exactly what a
    /// pull of the same rows shows, in the same order, and nothing was pulled meanwhile.
    @Test func aBurstOfRealtimeRowsEndsAsAPullOfTheSameRowsShows() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        await device.bills.refresh(listIDs: [list])
        let (bill, places, burst) = samsBill(on: list, server: device.server, me: device.me)
        #expect(burst.count == 71)
        device.server.clearLog()
        for change in burst { device.bills.apply(change) }
        await device.bills.settle()
        #expect(device.server.log.isEmpty, "Every row ordered by its stamp: nothing pulled")
        let afterBurst = Shown(device.bills, list)
        await device.bills.refresh(listIDs: [list])
        #expect(Shown(device.bills, list) == afterBurst, "What the burst left is what a pull of the same rows shows")
        let shown = try #require(device.bills.bill(id: bill))
        #expect(shown.participants.map(\.id) == Before.byPosition(shown.participants).map(\.id) && Set(shown.participants.map(\.id)) == Set(places))
        #expect(shown.lines.count == 30 && shown.lines == Before.lines(shown.lines) && !shown.lines.contains { $0.name == "An older name" })
        #expect(shown.claims.count == 30 && shown.claims == Before.claims(shown.claims) && shown.payerParticipantID == places[0])
        #expect(afterBurst.settlements.count == 2 && afterBurst.settlements == Before.newestFirst(afterBurst.settlements))
        #expect(afterBurst.bills.map(\.id) == [bill])
    }

    /// The same burst on a store whose clock counts its reads (a rebuild reads it once, and nothing else in a realtime row's
    /// path does): nothing is rebuilt while the rows arrive, and the list once after. A screen reading each dictionary is
    /// told nothing while the rows arrive and once after, and only for what changed (the bills and the payments, not the
    /// templates or the declined payments). The end state is still a pull's. Before B5: 71 rebuilds, and every screen told
    /// 71 times.
    @Test func aBurstRebuildsItsListOnceAndTellsTheScreensOnce() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let clock = device.clock
        let rebuilds = TestBox(0)
        let bills = SharedBills(supabase: device.manager, cacheDirectory: device.cacheDirectory, outboxURL: device.outboxURL,
                                sleep: { _ in false }, now: { rebuilds.value += 1; return clock.now }, calendar: BillClock.calendar)
        bills.listRole = { _ in "owner" }
        await bills.probeIfNeeded()
        await bills.settle()
        let list = UUID()
        await bills.refresh(listIDs: [list])
        let (first, _, burst) = samsBill(on: list, server: device.server, me: device.me)
        rebuilds.value = 0
        for change in burst { bills.apply(change) }
        #expect(rebuilds.value == 0, "Nothing rebuilt while the rows arrive")
        await bills.settle()
        #expect(rebuilds.value == 1, "The list rebuilt once, after the burst")
        #expect(bills.bill(id: first)?.lines.count == 30 && rebuilds.value == 1)

        let screens = [Redraws { _ = bills.bills(listID: list) }, Redraws { _ = bills.settlements(listID: list) },
                       Redraws { _ = bills.recurrences(listID: list) }, Redraws { _ = bills.declined(listID: list) }]
        let (second, _, more) = samsBill(on: list, server: device.server, me: device.me)
        for change in more {
            bills.apply(change)
            for screen in screens { screen.check() }
        }
        #expect(screens.map(\.count) == [0, 0, 0, 0], "No screen told while the rows arrive")
        await bills.settle()
        for screen in screens { screen.check() }
        #expect(screens.map(\.count) == [1, 1, 0, 0], "Then once, for what changed: the bills and the payments")
        let shown = Shown(bills, list)
        #expect(Set(shown.bills.map(\.id)) == [first, second] && shown.settlements.count == 4)
        await bills.refresh(listIDs: [list])
        #expect(Shown(bills, list) == shown, "What the bursts left is what a pull of the same rows shows")
    }

    /// Read while its burst is still arriving, a list is already what its rows say (the store's own reads and a screen's
    /// alike): only telling the screens waits.
    @Test func aListReadMidBurstIsWhatItsRowsSay() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        await device.bills.refresh(listIDs: [list])
        let (bill, places, burst) = samsBill(on: list, server: device.server, me: device.me)
        let screen = Redraws { _ = device.bills.bills(listID: list) }
        for (index, change) in burst.enumerated() {
            device.bills.apply(change)
            if index == 5 { #expect(device.bills.bill(id: bill)?.participants.count == 5 && device.bills.bill(id: bill)?.lines.isEmpty == true) }
            if index == 36 { #expect(device.bills.bill(id: bill)?.payerParticipantID == places[0]) }
        }
        screen.check()
        #expect(screen.count == 0 && device.bills.bill(id: bill)?.claims.count == 30)
        await device.bills.settle()
        screen.check()
        #expect(screen.count == 1)
    }

    /// A row that changes nothing shown (a late, older copy) tells no screen; another member's claim tells only the bills'
    /// screens (a dictionary is set only when the list's value in it changed); this phone's own change tells them at once.
    @Test func onlyWhatChangedIsTold() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let bills = device.bills
        let mine = try #require(bills.myParticipantID(in: bill))
        let sams = try #require(bill.participants.first { $0.userID == samUser }).id
        let screens = [Redraws { _ = bills.bills(listID: list) }, Redraws { _ = bills.settlements(listID: list) },
                       Redraws { _ = bills.recurrences(listID: list) }, Redraws { _ = bills.declined(listID: list) }]
        func check() { for screen in screens { screen.check() } }
        var late = try #require(device.server.row("bills", lower(bill.id)))
        late["merchant"] = "An older name"
        late["updated_at"] = "2026-11-12T09:00:00.000000+00:00"
        bills.apply(RealtimePostgresChange(kind: .update, table: "bills", record: late, oldRecord: [:]))
        await bills.settle()
        check()
        #expect(screens.map(\.count) == [0, 0, 0, 0], "An older copy changes nothing")
        device.server.put("bill_claims", ["line_id": lower(bill.lines[0].id), "participant_id": lower(sams), "bill_id": lower(bill.id),
                                          "parts": unit])
        bills.apply(RealtimePostgresChange(kind: .insert, table: "bill_claims",
                                           record: try #require(device.server.row("bill_claims", "\(lower(bill.lines[0].id)):\(lower(sams))")),
                                           oldRecord: [:]))
        await bills.settle()
        check()
        #expect(screens.map(\.count) == [1, 0, 0, 0], "A claim changes the bills only")
        try bills.setClaim(parts: unit, line: bill.lines[1].id, participant: mine, bill: bill.id)
        check()
        #expect(screens.map(\.count) == [2, 0, 0, 0], "This phone's change is told at once")
        await bills.settle()
    }

    /// A burst's list forgotten (the user left it), or the account changed, before the burst has passed: nothing of it
    /// comes back when the burst would have been told, and nothing of it waits to be rebuilt or told. (`rebuild`'s guard
    /// alone keeps a forgotten list's values out; the waiting sets are what these checks pin, through `listsAwaitingRebuild`
    /// and a screen's redraws.)
    @Test func aListForgottenOrAnAccountChangedMidBurstStaysGone() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        await device.bills.refresh(listIDs: [list])
        let (bill, _, burst) = samsBill(on: list, server: device.server, me: device.me)
        for change in burst { device.bills.apply(change) }
        #expect(device.bills.listsAwaitingRebuild == [list], "The burst's rows wait for their rebuild")
        device.bills.forget(listIDs: [list])
        #expect(device.bills.listsAwaitingRebuild.isEmpty, "A forgotten list waits for nothing")
        await device.bills.settle()
        #expect(device.bills.bill(id: bill) == nil && device.bills.bills(listID: list).isEmpty && device.bills.settlements(listID: list).isEmpty)
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bill(id: bill) != nil)
        let (other, _, more) = samsBill(on: list, server: device.server, me: device.me)
        for change in more.prefix(20) { device.bills.apply(change) }
        _ = device.bills.bills(listID: list)   // a read mid-burst rebuilds the list silently: its change is left to tell
        for change in more.dropFirst(20) { device.bills.apply(change) }
        #expect(device.bills.listsAwaitingRebuild == [list])
        device.bills.resetForAccountTransition()
        #expect(device.bills.listsAwaitingRebuild.isEmpty, "The old account's rows wait for nothing")
        let screen = Redraws { _ = device.bills.bills(listID: list) }
        await device.bills.settle()
        screen.check()
        #expect(screen.count == 0, "What the old account changed is not told to the next one's screens")
        #expect(device.bills.bills(listID: list).isEmpty && device.bills.settlements(listID: list).isEmpty && device.bills.bill(id: other) == nil)
    }

    /// A grouped payment's Remove, confirmed within the burst's 50 ms of the recipient's confirming row, judges the rows
    /// as they are now: `payment(of:)` catches up first (else `canRemove` judges the pending ones, and the take-back
    /// queues a tombstone the server refuses).
    @Test func aPaymentReadMidBurstIsWhatItsRowsSay() async throws {
        let device = BillDevice()
        device.server.hasBalances = true
        device.role = "editor"
        defer { device.remove() }
        await device.start()
        let list = UUID(), group = UUID()
        // I recorded a settle-up with two rows to Sam; it waits for Sam, and I can cancel it.
        let first = device.server.putSettlement(list: list, from: device.me, to: samUser, amount: 1000, status: "pending",
                                                createdBy: device.me, group: group)
        let second = device.server.putSettlement(list: list, from: device.me, to: samUser, amount: 500, currency: "EUR", status: "pending",
                                                 createdBy: device.me, group: group)
        await device.bills.refresh(listIDs: [list])
        let row = try #require(device.bills.settlements(listID: list).first { $0.id == first })
        #expect(device.bills.payment(of: row).count == 2 && device.bills.canRemove(device.bills.payment(of: row)), "Mine to cancel while it's pending")
        // Sam confirms both: the confirming rows arrive, and the Remove is confirmed before the burst has passed.
        for id in [first, second] {
            device.server.changeSettlement(id) { $0["status"] = "confirmed"; $0["confirmed_by"] = samUser }
            let stored = try #require(device.server.row("bill_settlements", lower(id)))
            device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_settlements", record: stored, oldRecord: [:]))
        }
        let rows = device.bills.payment(of: row)
        #expect(rows.count == 2 && rows.allSatisfy { $0.status == .confirmed && $0.confirmedBy == samUser },
                "The confirmed rows, not the pending ones the screen last drew")
        #expect(!device.bills.canRemove(rows), "Sam's to remove now, not mine")
        await device.bills.settle()
    }
}
