//
//  BalanceMathTests.swift
//  ClearlistTests
//
//  Balances (holiday plan M8, docs/plans/designs/M8-balances.md §1–§2, §11.2): the shared vectors in
//  BalanceVectors.json, which Android's BalanceMathTest reads too, and the property tests. The
//  generator is M7's SplitMix64 (BillMathTests.swift), so both platforms generate and solve the same
//  sets; the file pins their totals.
//

import Foundation
import Testing
@testable import Clearlist

// MARK: - The shared vectors

/// BalanceVectors.json, as decoded (unknown keys, like "about", are ignored). FxTests, PaymentLinkTests
/// and RecurrenceTests read it too.
struct BalanceVectors: Decodable {
    struct GuestKey: Decodable { let name: String; let key: String }
    struct Person: Decodable { let id: String; let kind: String; let user: String?; let name: String? }
    struct Line: Decodable { let id: String; let position: Int; let quantity: Int64; let total: Int64 }
    struct Claim: Decodable { let line: String; let person: String; let parts: Int64 }
    struct Extra: Decodable { let amount: Int64; let split: String }
    struct Bill: Decodable {
        let id: String, currency: String, mode: String
        let payer: String?
        let people: [Person]
        let lines: [Line]
        let claims: [Claim]
        let extras: [String: Extra]?
    }
    struct Party: Decodable { let kind: String; let user: String?; let name: String? }
    struct Settlement: Decodable {
        let id: String, from: Party, to: Party, amount: Int64, currency: String
        /// "pending" or "confirmed"; none (as M7's rows) is confirmed.
        let status: String?
    }
    struct Move: Decodable { let from: String; let to: String; let amount: Int64; let currency: String? }
    struct Expected: Decodable {
        let nets: [String: [String: Int64]]
        let transfers: [String: [Move]]
        let former: [String: [String: Int64]]
        let unclaimed: [String: Int64]
        let noPayer: Int
        /// Pending payments per pair and currency; none written means none.
        let pending: [Move]?
    }
    struct Ledger: Decodable { let name: String; let bills: [Bill]; let settlements: [Settlement]; let expected: Expected }
    struct Simplify: Decodable { let name: String; let nets: [String: Int64]; let transfers: [Move]; let greedyAlone: [Move]? }
    struct Property: Decodable {
        let seedBase: String
        let trials: Int, parties: Int, exactTransfers: Int, greedyTransfers: Int, trialsWhereExactBeatsGreedy: Int
    }
    struct Conversion: Decodable { let amount: Int64; let from: String; let to: String; let result: Int64? }
    struct Fx: Decodable { let date: String; let rates: [String: String]; let conversions: [Conversion] }
    struct Converted: Decodable {
        let name: String, home: String, me: String, other: String
        let transfers: [Move]
        let parts: [String: Int64]?
        let payer: String?
        let paid: Int64?
        let paidCurrency: String?
    }
    struct Chunk: Decodable { let amount: Int64; let rows: [Int64]?; let rowCount: Int?; let each: Int64? }
    struct Normalise: Decodable { let provider: String; let input: String; let handle: String? }
    struct Link: Decodable { let provider: String; let handle: String; let amount: Int64; let currency: String; let url: String? }
    struct AmountText: Decodable { let amount: Int64; let currency: String; let text: String }
    struct PaymentLinks: Decodable { let normalise: [Normalise]; let urls: [Link]; let amountText: [AmountText] }
    struct Occurrence: Decodable { let anchor: String; let repeats: String; let index: Int; let date: String }
    struct Due: Decodable { let nextDue: String; let today: String; let due: Bool }
    struct Parts: Decodable { let weights: [Int64]; let parts: [Int64] }
    struct Recurrence: Decodable { let dates: [Occurrence]; let due: [Due]; let parts: [Parts] }

    let idPrefix: String
    let partsPerUnit: Int64
    let guestKeys: [GuestKey]
    let ledgers: [Ledger]
    let simplify: [Simplify]
    let property: Property
    let fx: Fx
    let converted: [Converted]
    let chunks: [Chunk]
    let paymentLinks: PaymentLinks
    let recurrence: Recurrence

    /// The id for a short id: the prefix, then the short id left-padded with 0 to 12 hex digits.
    func id(_ short: String) -> UUID {
        UUID(uuidString: idPrefix + String(repeating: "0", count: max(0, 12 - short.count)) + short)!
    }

    /// The lowercase id string for a short id.
    func userID(_ short: String) -> String { id(short).uuidString.lowercased() }

    /// A key as the file writes it: `m:<short>` is a member's, `g:<name>` the guest key `guestKeys` gives
    /// that name (so the test never computes it with the code under test); anything else is as written.
    func key(_ written: String) -> String {
        if written.hasPrefix("m:") { return "m:" + userID(String(written.dropFirst(2))) }
        if written.hasPrefix("g:") {
            let name = String(written.dropFirst(2))
            guard let entry = guestKeys.first(where: { $0.name == name }) else { fatalError("no guest key for \(name)") }
            return entry.key
        }
        return written
    }

    func keyed(_ amounts: [String: [String: Int64]]) -> [String: [String: Int64]] {
        amounts.mapValues { Dictionary(uniqueKeysWithValues: $0.map { (key($0.key), $0.value) }) }
    }

    func keyed(_ nets: [String: Int64]) -> [String: Int64] {
        Dictionary(uniqueKeysWithValues: nets.map { (key($0.key), $0.value) })
    }

    func transfer(_ move: Move) -> Transfer { Transfer(from: key(move.from), to: key(move.to), amount: move.amount) }

    func row(_ move: Move) -> BalanceRow {
        BalanceRow(currency: move.currency ?? "", from: key(move.from), to: key(move.to), amount: move.amount)
    }

    func bill(_ bill: Bill) -> BillSnapshot {
        let people = bill.people.enumerated().map { index, person in
            let kind: BillSnapshot.Participant.Kind = switch person.kind {
            case "member": .member(userID: userID(person.user ?? ""))
            case "guest": .guest
            case "me": .me
            default: .former
            }
            return BillSnapshot.Participant(id: id(person.id), kind: kind, name: person.name, position: index)
        }
        func extra(_ name: String) -> BillMath.Extra {
            bill.extras?[name].map { BillMath.Extra(amountMinor: $0.amount, split: BillSplit(stored: $0.split)) } ?? .zero
        }
        return BillSnapshot(
            id: id(bill.id), mode: BillMode(stored: bill.mode), payerParticipantID: bill.payer.map(id),
            currency: bill.currency, service: extra("service"), tip: extra("tip"), tax: extra("tax"), discount: extra("discount"),
            lines: bill.lines.map {
                BillSnapshot.Line(id: id($0.id), name: "Line", quantity: $0.quantity, unitPriceMinor: nil, totalMinor: $0.total,
                                  position: $0.position)
            },
            participants: people,
            claims: bill.claims.map { BillMath.Claim(lineID: id($0.line), participantID: id($0.person), parts: $0.parts) })
    }

    func party(_ party: Party) -> BillSettlementSnapshot.Party {
        switch party.kind {
        case "member": return .member(userID: userID(party.user ?? ""))
        case "guest": return .guest(name: party.name ?? "")
        case "me": return .me
        default: return .former
        }
    }

    func settlement(_ settlement: Settlement) -> BillSettlementSnapshot {
        BillSettlementSnapshot(id: id(settlement.id), listID: nil, billID: nil, from: party(settlement.from), to: party(settlement.to),
                               amountMinor: settlement.amount, currency: settlement.currency,
                               status: BillSettlementStatus(stored: settlement.status))
    }

    /// A pending summary as the file writes it (ids aside).
    func pending(_ moves: [Move]?) -> [BalanceRow] { (moves ?? []).map(row) }

    func ledger(_ vector: Ledger) -> BalanceLedger {
        BalanceMath.ledger(bills: vector.bills.map(bill), settlements: vector.settlements.map(settlement))
    }

    func vector(_ prefix: String) -> Ledger {
        guard let vector = ledgers.first(where: { $0.name.hasPrefix(prefix + " ") }) else { fatalError("no vector \(prefix)") }
        return vector
    }

    var table: FxTable {
        guard let table = FxTable.parse(date: fx.date, rates: fx.rates) else { fatalError("the fx vectors don't parse") }
        return table
    }

    static let shared: BalanceVectors = {
        // A folder-synced test file, so it's in the test bundle; else read it beside this source.
        let url = Bundle(for: BalanceVectorsBundleToken.self).url(forResource: "BalanceVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("BalanceVectors.json")
        do {
            return try JSONDecoder().decode(BalanceVectors.self, from: Data(contentsOf: url))
        } catch {
            fatalError("BalanceVectors.json: \(error)")
        }
    }()
}

private final class BalanceVectorsBundleToken {}

// MARK: - The generators (§2.13)

/// Trial `trial`'s nets and the generator after it. Seed `seedBase` + trial; keys "m:" + idPrefix +
/// 12-hex(counter), the counter from 0x200000 for each trial. g = `groups.base` + r(`groups.spread`)
/// groups (1 + r(3) for the pinned sets), each of size s = 2 + r(3): s − 1 values (1 + r(50)) × 100,
/// negated when r(2) == 1, then the last value −(their sum). A 0 takes no part (and no key).
private func generatedNets(_ trial: Int, seedBase: UInt64 = 0xBA1A_0000, groups: (base: Int64, spread: Int64) = (1, 3))
    -> (nets: [String: Int64], rng: SplitMix64) {
    var rng = SplitMix64(state: seedBase + UInt64(trial))
    let prefix = BalanceVectors.shared.idPrefix
    var counter = 0x200000
    var nets: [String: Int64] = [:]
    for _ in 0..<(groups.base + rng.r(groups.spread)) {
        let size = 2 + rng.r(3)
        var values: [Int64] = []
        for _ in 0..<(size - 1) {
            let value = (1 + rng.r(50)) * 100
            values.append(rng.r(2) == 1 ? -value : value)
        }
        values.append(-values.reduce(0, +))
        for value in values where value != 0 {
            let hex = String(counter, radix: 16)
            nets["m:" + prefix + String(repeating: "0", count: 12 - hex.count) + hex] = value
            counter += 1
        }
    }
    return (nets, rng)
}

/// The pinned small sets (≤ 12 parties: the exact path).
private let smallTrials = 0..<1000
/// Larger sets, 12–40 parties (seed 0xBA1B0000 + t, 6 + r(5) groups), for the properties above `exactLimit`.
private let largeTrials = 0..<200

private func largeNets(_ trial: Int) -> [String: Int64] {
    generatedNets(trial, seedBase: 0xBA1B_0000, groups: (6, 5)).nets
}

/// The fewest transfers by brute force over set partitions: n − f(all), f(S) = max over zero-sum T ⊆ S
/// containing S's lowest index of 1 + f(S \ T).
private func fewestTransfers(_ nets: [String: Int64]) -> Int {
    let values = nets.values.filter { $0 != 0 }
    let count = values.count
    guard count > 0 else { return 0 }
    let full = (1 << count) - 1
    var sum = [Int64](repeating: 0, count: full + 1)
    for mask in 1...full {
        let low = mask.trailingZeroBitCount
        sum[mask] = sum[mask ^ (1 << low)] + values[low]
    }
    var memo = [Int](repeating: -1, count: full + 1)
    func most(_ set: Int) -> Int {
        if set == 0 { return 0 }
        if memo[set] >= 0 { return memo[set] }
        let low = set & -set
        let rest = set ^ low
        var best = 0
        var subset = rest
        while true {
            let group = subset | low
            if sum[group] == 0 { best = max(best, 1 + most(set ^ group)) }
            if subset == 0 { break }
            subset = (subset - 1) & rest
        }
        memo[set] = best
        return best
    }
    return count - most(full)
}

/// Each party's received − paid over `transfers`.
private func received(_ transfers: [Transfer]) -> [String: Int64] {
    var balance: [String: Int64] = [:]
    for transfer in transfers {
        balance[transfer.to, default: 0] += transfer.amount
        balance[transfer.from, default: 0] -= transfer.amount
    }
    return balance.filter { $0.value != 0 }
}

/// Every pinned set, every large set and every vector's nets.
private func everyNetSet() -> [(name: String, nets: [String: Int64])] {
    let file = BalanceVectors.shared
    return smallTrials.map { ("trial \($0)", generatedNets($0).nets) }
        + largeTrials.map { ("large trial \($0)", largeNets($0)) }
        + file.simplify.map { ($0.name, file.keyed($0.nets)) }
}

/// The 16-member key for a short id ("e1" … "ef", "e10").
private func memberKey(_ index: Int) -> String { BalanceVectors.shared.key("m:e" + String(index, radix: 16)) }

/// Three copies of S2 (5 parties each; greedy alone needs 4 transfers where 3 do) at ×1, ×10 and ×100.
private func fifteenParties() -> [String: Int64] {
    let s2: [Int64] = [3000, 4000, -3000, -2000, -2000]
    let values = [1, 10, 100].flatMap { scale in s2.map { $0 * Int64(scale) } }
    return Dictionary(uniqueKeysWithValues: values.enumerated().map { (memberKey($0.offset + 1), $0.element) })
}

/// `fifteenParties` with the ×100 copy's first creditor split into 299,999 and 1: 16 parties, which the
/// exact path would clear in 10 transfers and the greedy match clears in 13.
private func sixteenParties() -> [String: Int64] {
    var nets = fifteenParties()
    nets[memberKey(11)] = 299_999
    nets[memberKey(16)] = 1
    return nets
}

private let gbp = "GBP"

@MainActor
@Suite struct BalanceMathTests {
    private let file = BalanceVectors.shared

    private func participant(_ short: String, _ kind: BillSnapshot.Participant.Kind, name: String? = nil, position: Int) -> BillSnapshot.Participant {
        BillSnapshot.Participant(id: file.id(short), kind: kind, name: name, position: position)
    }

    /// A one-line bill of `total` in `currency`, paid by `payer`, each claim (person, parts) on the line.
    private func bill(_ short: String, currency: String = "GBP", mode: BillMode = .onePaid, payer: String?,
                      people: [BillSnapshot.Participant], total: Int64, claims: [(String, Int64)],
                      createdAt: Date? = nil) -> BillSnapshot {
        BillSnapshot(id: file.id(short), mode: mode, payerParticipantID: payer.map(file.id), currency: currency, createdAt: createdAt,
                     lines: [BillSnapshot.Line(id: file.id("c1"), name: "Line", quantity: 1, unitPriceMinor: nil, totalMinor: total, position: 0)],
                     participants: people,
                     claims: claims.map { BillMath.Claim(lineID: file.id("c1"), participantID: file.id($0.0), parts: $0.1) })
    }

    private func settlement(_ short: String, from: BillSettlementSnapshot.Party, to: BillSettlementSnapshot.Party, _ amount: Int64,
                            currency: String = "GBP") -> BillSettlementSnapshot {
        BillSettlementSnapshot(id: file.id(short), listID: nil, billID: nil, from: from, to: to, amountMinor: amount, currency: currency)
    }

    private func member(_ short: String) -> BillSettlementSnapshot.Party { .member(userID: file.userID(short)) }

    // MARK: Shared vectors (§2.12)

    @Test func sharedVectorsBalanceExactly() {
        #expect(file.partsPerUnit == BillMath.partsPerUnit)
        #expect(file.ledgers.map { String($0.name.prefix { $0 != " " }) } == (1...13).map { "B\($0)" })
        for vector in file.ledgers {
            let ledger = file.ledger(vector)
            #expect(ledger.nets == file.keyed(vector.expected.nets), "\(vector.name)")
            #expect(ledger.transfers == vector.expected.transfers.mapValues { $0.map(file.transfer) }, "\(vector.name)")
            #expect(ledger.former == file.keyed(vector.expected.former), "\(vector.name)")
            #expect(ledger.unclaimed == vector.expected.unclaimed, "\(vector.name)")
            #expect(ledger.noPayer == vector.expected.noPayer, "\(vector.name)")
            #expect(ledger.tooLarge == 0, "\(vector.name)")
            #expect(ledger.pending.map { BalanceRow(currency: $0.currency, from: $0.from, to: $0.to, amount: $0.amount) }
                == file.pending(vector.expected.pending), "\(vector.name)")
            for (currency, nets) in ledger.nets {
                #expect(nets.values.reduce(0, +) == 0, "\(vector.name) \(currency)")
                #expect(received(ledger.transfers[currency] ?? []) == nets, "\(vector.name) \(currency)")
            }
        }
        // B1, the taxi: £40.00 three ways on b1 gives Sam the extra penny by rank.
        let taxi = file.ledger(file.vector("B1"))
        #expect(taxi.position(of: file.key("m:e1")) == [gbp: 2667])
        #expect(taxi.rows(myKey: file.key("m:e1")).map(\.amount) == [1334, 1333])
    }

    @Test func guestKeysMatchSHA256OfTheNormalisedName() {
        for entry in file.guestKeys {
            #expect(PartyKey.guest(entry.name) == entry.key, "\(entry.name)")
            #expect(entry.key.count == 66 && entry.key.hasPrefix("g:"))
            #expect(entry.key.dropFirst(2).allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) })
        }
        let emile = file.key("g:Émile")
        // NFC first: a decomposed "É" (E + U+0301) is the same person, in any case.
        #expect(PartyKey.guest("E\u{301}MILE") == emile)
        #expect(PartyKey.guestNorm("E\u{301}MILE") == "émile")
        // Only case and normal form: an unaccented name or a space is someone else.
        #expect(PartyKey.guest("Emile") != emile)
        #expect(PartyKey.guest("Émile ") != emile)
        // The other keys.
        #expect(PartyKey.of(BillSettlementSnapshot.Party.member(userID: file.userID("e1").uppercased())) == file.key("m:e1"))
        #expect(PartyKey.member(file.userID("e1").uppercased()) == file.key("m:e1"))
        #expect(PartyKey.of(BillSettlementSnapshot.Party.me) == "me")
        #expect(PartyKey.of(BillSettlementSnapshot.Party.former) == "f")
        #expect(PartyKey.of(BillSettlementSnapshot.Party.guest(name: "sam")) == file.key("g:Sam"))
        #expect(PartyKey.of(participant("a1", .me, position: 0)) == "me")
        #expect(PartyKey.of(participant("a1", .former, position: 0)) == "f")
        // A guest without a name (never produced) counts as a former member.
        #expect(PartyKey.of(participant("a1", .guest, name: nil, position: 0)) == "f")
        #expect(PartyKey.of(participant("a1", .guest, name: "Sam", position: 0)) == file.key("g:Sam"))

        // Two guests "Sam" and "sam" on one bill are one party: what one owes the other is a self-debt, dropped.
        let samSam = bill("b1", payer: "a1",
                          people: [participant("a1", .guest, name: "Sam", position: 0), participant("a2", .guest, name: "sam", position: 1),
                                   participant("a3", .member(userID: file.userID("e1")), position: 2)],
                          total: 900, claims: [("a1", 240_240), ("a2", 240_240), ("a3", 240_240)])
        let ledger = BalanceMath.ledger(bills: [samSam], settlements: [])
        #expect(ledger.nets == [gbp: [file.key("g:Sam"): 300, file.key("m:e1"): -300]])

        // The spelling is the earliest bill's (createdAt, then id); a settlement's only when no bill names them.
        let b7 = file.ledger(file.vector("B7"))
        #expect(b7.parties[file.key("g:Sam")] == BalanceParty(key: file.key("g:Sam"), kind: .guest, name: "Sam"))
        var bills = file.vector("B7").bills.map(file.bill)
        bills[0].createdAt = Date(timeIntervalSince1970: 2_000)
        bills[1].createdAt = Date(timeIntervalSince1970: 1_000)
        #expect(BalanceMath.ledger(bills: bills.reversed(), settlements: []).parties[file.key("g:Sam")]?.name == "sam")
        #expect(file.ledger(file.vector("B10")).parties[emile]?.name == "Émile")
        let onlySettled = BalanceMath.ledger(bills: [], settlements: [settlement("f1", from: member("e1"), to: .guest(name: "émile"), 100)])
        #expect(onlySettled.parties[emile]?.name == "émile")
        // A member's name is the newest one stamped on their bills.
        var older = bill("b1", payer: "a1", people: [participant("a1", .member(userID: file.userID("e1")), name: "Sammy", position: 0)],
                         total: 100, claims: [])
        older.createdAt = Date(timeIntervalSince1970: 1_000)
        var newer = older
        newer.id = file.id("b2")
        newer.participants[0].name = "Sam"
        newer.createdAt = Date(timeIntervalSince1970: 2_000)
        #expect(BalanceMath.ledger(bills: [newer, older], settlements: []).parties[file.key("m:e1")]?.name == "Sam")
    }

    @Test func payAtTableBillsOweNothing() {
        let b2 = file.ledger(file.vector("B2"))
        #expect(b2.nets.isEmpty && b2.transfers.isEmpty && b2.unclaimed.isEmpty && b2.noPayer == 0)
        // Nor without a payer (rule 1 comes first), nor what's unclaimed on it.
        var payerless = file.bill(file.vector("B2").bills[0])
        payerless.payerParticipantID = nil
        payerless.claims.removeLast()
        let ledger = BalanceMath.ledger(bills: [payerless], settlements: [])
        #expect(ledger.nets.isEmpty && ledger.unclaimed.isEmpty && ledger.noPayer == 0)
        #expect(ledger.isEmpty)
        // Its people are still known, for names.
        #expect(ledger.parties.count == 3)
    }

    @Test func unclaimedAndPayerlessBillsAreReportedNotCounted() {
        let b3 = file.ledger(file.vector("B3"))
        #expect(b3.nets.isEmpty && b3.noPayer == 1 && !b3.isEmpty)
        let b4 = file.ledger(file.vector("B4"))
        #expect(b4.unclaimed == [gbp: 500])
        #expect(b4.nets == [gbp: [file.key("m:e1"): 500, file.key("m:e2"): -500]])
        // A payer who isn't on the bill is no payer; each such bill counts, and its unclaimed money isn't reported.
        var stranger = file.bill(file.vector("B4").bills[0])
        stranger.payerParticipantID = file.id("a9")
        var none = stranger
        none.id = file.id("b9")
        none.payerParticipantID = nil
        let ledger = BalanceMath.ledger(bills: [stranger, none], settlements: [])
        #expect(ledger.noPayer == 2)
        #expect(ledger.nets.isEmpty && ledger.unclaimed.isEmpty)
    }

    @Test func settlementsNetAgainstDebts() {
        let b6 = file.ledger(file.vector("B6"))
        #expect(b6.transfers == [gbp: [Transfer(from: file.key("m:e3"), to: file.key("m:e1"), amount: 1333)]])
        let b10 = file.ledger(file.vector("B10"))
        #expect(b10.transfers == ["EUR": [Transfer(from: file.key("m:e1"), to: file.key("g:Émile"), amount: 1500)]])
        // Paying more than owed turns the debt round: Sam pays Me £20.00 of his £13.34.
        let taxi = file.vector("B1").bills.map(file.bill)
        let over = BalanceMath.ledger(bills: taxi, settlements: [settlement("f1", from: member("e2"), to: member("e1"), 2000)])
        #expect(over.nets == [gbp: [file.key("m:e1"): 667, file.key("m:e2"): 666, file.key("m:e3"): -1333]])
        #expect(over.transfers[gbp] == [Transfer(from: file.key("m:e3"), to: file.key("m:e1"), amount: 667),
                                        Transfer(from: file.key("m:e3"), to: file.key("m:e2"), amount: 666)])
        // Settlements in another currency net there; on personal scopes "me" is a party like any other.
        let personal = BalanceMath.ledger(bills: [], settlements: [
            settlement("f1", from: .me, to: .guest(name: "Sam"), 500, currency: "EUR"),
            settlement("f2", from: .guest(name: "sam"), to: .me, 200, currency: "EUR"),
        ])
        #expect(personal.nets == ["EUR": ["me": 300, file.key("g:Sam"): -300]])
    }

    @Test func formerMembersStayOutOfTheTransfers() {
        let b8 = file.ledger(file.vector("B8"))
        #expect(b8.former == [gbp: [file.key("m:e1"): 700]])
        #expect(b8.transfers == [gbp: [Transfer(from: file.key("m:e2"), to: file.key("m:e1"), amount: 300)]])
        #expect(b8.formerRows.map(\.amount) == [700])
        // A former member who paid: the others owe former members (negative); two former members cancel out.
        let paidByFormer = bill("b1", payer: "a1",
                                people: [participant("a1", .former, position: 0), participant("a2", .former, position: 1),
                                         participant("a3", .member(userID: file.userID("e2")), position: 2)],
                                total: 1000, claims: [("a2", 360_360), ("a3", 360_360)])
        let ledger = BalanceMath.ledger(bills: [paidByFormer], settlements: [
            settlement("f1", from: member("e1"), to: .former, 250),
            settlement("f2", from: .former, to: .former, 999),
        ])
        #expect(ledger.nets.isEmpty && ledger.transfers.isEmpty)
        #expect(ledger.former == [gbp: [file.key("m:e2"): -500, file.key("m:e1"): 250]])
        // Nobody can settle with a former member.
        #expect(SettleUp.party(PartyKey.former, parties: ledger.parties) == nil)
    }

    @Test func creditsMakeThePayerOwe() throws {
        let vector = file.vector("B9")
        let bill = file.bill(vector.bills[0])
        let result = try #require(bill.result)
        #expect(result.shares[file.id("a1")]?.total == -100)
        let ledger = file.ledger(vector)
        #expect(ledger.transfers == [gbp: [Transfer(from: file.key("m:e2"), to: file.key("m:e1"), amount: 100)]])
    }

    // MARK: Simplification (§2.3)

    @Test func simplifyVectorsMatch() {
        #expect(file.simplify.map { String($0.name.prefix { $0 != " " }) } == (1...7).map { "S\($0)" })
        for vector in file.simplify {
            let nets = file.keyed(vector.nets)
            #expect(BalanceMath.simplify(nets) == vector.transfers.map(file.transfer), "\(vector.name)")
            if let greedy = vector.greedyAlone {
                #expect(BalanceMath.greedy(nets) == greedy.map(file.transfer), "\(vector.name)")
                #expect(greedy.count > vector.transfers.count)
            }
        }
        #expect(BalanceMath.simplify([:]) == [])
        #expect(BalanceMath.simplify([file.key("m:e1"): 0]) == [])
    }

    @Test func simplifyIsMinimalOnSmallSets() {
        let property = file.property
        #expect(UInt64(property.seedBase.dropFirst(2), radix: 16) == 0xBA1A_0000)
        #expect(property.trials == smallTrials.count)
        var parties = 0, exact = 0, greedy = 0, wins = 0
        for trial in smallTrials {
            let nets = generatedNets(trial).nets
            #expect(nets.count <= BalanceMath.exactLimit)
            let transfers = BalanceMath.simplify(nets)
            let alone = BalanceMath.greedy(nets)
            #expect(transfers.count == fewestTransfers(nets), "trial \(trial)")
            #expect(alone.count >= transfers.count, "trial \(trial)")
            parties += nets.count
            exact += transfers.count
            greedy += alone.count
            if transfers.count < alone.count { wins += 1 }
        }
        // The same sets, solved the same way, as Android and the reference.
        #expect(parties == property.parties)
        #expect(exact == property.exactTransfers)
        #expect(greedy == property.greedyTransfers)
        #expect(wins == property.trialsWhereExactBeatsGreedy)
    }

    @Test func simplifyPreservesEveryNet() {
        for (name, nets) in everyNetSet() {
            #expect(received(BalanceMath.simplify(nets)) == nets.filter { $0.value != 0 }, "\(name)")
            #expect(received(BalanceMath.greedy(nets)) == nets.filter { $0.value != 0 }, "\(name)")
        }
    }

    @Test func nobodyBothPaysAndReceives() {
        for (name, nets) in everyNetSet() {
            let transfers = BalanceMath.simplify(nets)
            #expect(transfers.allSatisfy { $0.amount > 0 && $0.from != $0.to }, "\(name)")
            let payers = Set(transfers.map(\.from)), payees = Set(transfers.map(\.to))
            #expect(payers.isDisjoint(with: payees), "\(name)")
            // Debtors only pay, creditors only receive.
            #expect(payers.allSatisfy { (nets[$0] ?? 0) < 0 } && payees.allSatisfy { (nets[$0] ?? 0) > 0 }, "\(name)")
        }
    }

    @Test func atMostOneFewerTransferThanParties() {
        for (name, nets) in everyNetSet() {
            let count = nets.values.filter { $0 != 0 }.count
            #expect(BalanceMath.simplify(nets).count <= max(0, count - 1), "\(name)")
            #expect(BalanceMath.greedy(nets).count <= max(0, count - 1), "\(name)")
        }
    }

    @Test func aboveFifteenPartiesTheGreedyMatchRuns() throws {
        #expect(BalanceMath.exactLimit == 15)
        let s5 = try #require(file.simplify.first { $0.name.hasPrefix("S5 ") })
        let nets = file.keyed(s5.nets)
        #expect(nets.count == 17)
        #expect(BalanceMath.simplify(nets) == BalanceMath.greedy(nets).sorted(by: BalanceMath.transferPrecedes))
        #expect(BalanceMath.simplify(nets).count == 12)
        // At 15 the exact path still runs: 9 transfers where the greedy match needs 12.
        let fifteen = fifteenParties()
        #expect(fifteen.count == 15)
        #expect(BalanceMath.simplify(fifteen).count == 9)
        #expect(fewestTransfers(fifteen) == 9)
        #expect(BalanceMath.greedy(fifteen).count == 12)
        // At 16 it doesn't: the greedy match's 13, though 10 would do.
        let sixteen = sixteenParties()
        #expect(sixteen.count == 16)
        #expect(BalanceMath.simplify(sixteen) == BalanceMath.greedy(sixteen).sorted(by: BalanceMath.transferPrecedes))
        #expect(BalanceMath.simplify(sixteen).count == 13)
        #expect(fewestTransfers(sixteen) == 10)
    }

    @Test func inputOrderNeverChangesTransfers() {
        for (name, nets) in everyNetSet() {
            var rng = SplitMix64(state: 0xBA1A_0D3E)
            let transfers = BalanceMath.simplify(nets)
            for _ in 0..<3 {
                var shuffled: [String: Int64] = [:]
                for key in rng.shuffled(Array(nets.keys).sorted()) { shuffled[key] = nets[key] }
                #expect(BalanceMath.simplify(shuffled) == transfers, "\(name)")
            }
        }
        // Ledgers: the bills, the settlements, and the people and claims inside each bill, in any order.
        var rng = SplitMix64(state: 0xBA1A_0D3F)
        var everything: [BillSnapshot] = []
        var settlements: [BillSettlementSnapshot] = []
        for vector in file.ledgers {
            let bills = vector.bills.map(file.bill)
            let ledger = file.ledger(vector)
            for _ in 0..<5 {
                let shuffled = rng.shuffled(bills).map { bill in
                    var bill = bill
                    bill.participants = rng.shuffled(bill.participants)
                    bill.claims = rng.shuffled(bill.claims)
                    return bill
                }
                #expect(BalanceMath.ledger(bills: shuffled, settlements: rng.shuffled(vector.settlements.map(file.settlement))) == ledger,
                        "\(vector.name)")
            }
            // Distinct ids across vectors, so they can be put together.
            everything += bills.map { bill in
                var bill = bill
                bill.id = UUID()
                return bill
            }
            settlements += vector.settlements.map(file.settlement).map { settlement in
                var settlement = settlement
                settlement.id = UUID()
                return settlement
            }
        }
        let all = BalanceMath.ledger(bills: everything, settlements: settlements)
        for _ in 0..<5 {
            #expect(BalanceMath.ledger(bills: rng.shuffled(everything), settlements: rng.shuffled(settlements)) == all)
        }
    }

    @Test func ledgersSumToZeroPerCurrency() throws {
        // M7's 1,000 generated bills (BillMathTests), each one_paid by its first participant, everyone a
        // member whose user id is their participant id; currencies GBP, EUR, JPY by trial mod 3. People's
        // ids repeat across bills, so their debts net across them.
        let currencies = ["GBP", "EUR", "JPY"]
        var bills: [BillSnapshot] = []
        for trial in 0..<1000 {
            let input = generatedBill(trial).input
            let people = input.participants.enumerated().map { index, id in
                BillSnapshot.Participant(id: id, kind: .member(userID: id.uuidString.lowercased()), name: nil, position: index)
            }
            let bill = BillSnapshot(
                id: input.billID, mode: .onePaid, payerParticipantID: input.participants.first, currency: currencies[trial % 3],
                service: input.service, tip: input.tip, tax: input.tax, discount: input.discount,
                lines: input.lines.map {
                    BillSnapshot.Line(id: $0.id, name: "Line", quantity: $0.quantity, unitPriceMinor: nil, totalMinor: $0.totalMinor,
                                      position: $0.position)
                },
                participants: people, claims: input.claims)
            bills.append(bill)
            // One bill: the payer's net gain is Σ of the other participants' shares.
            let payer = try #require(input.participants.first)
            let result = try #require(BillMath.split(input))
            let one = BalanceMath.ledger(bills: [bill], settlements: [])
            #expect(one.nets[bill.currency]?[PartyKey.member(payer.uuidString)] ?? 0 == result.owed(to: payer), "trial \(trial)")
            #expect(one.unclaimed[bill.currency] ?? 0 == max(0, result.unclaimed.total), "trial \(trial)")
            for (_, nets) in one.nets { #expect(nets.values.reduce(0, +) == 0, "trial \(trial)") }
        }
        let ledger = BalanceMath.ledger(bills: bills, settlements: [])
        #expect(ledger.noPayer == 0 && ledger.tooLarge == 0 && ledger.former.isEmpty)
        #expect(Set(ledger.nets.keys) == Set(currencies))
        for (currency, nets) in ledger.nets {
            #expect(nets.values.reduce(0, +) == 0, "\(currency)")
            #expect(received(ledger.transfers[currency] ?? []) == nets, "\(currency)")
        }
        // And in any order.
        var rng = SplitMix64(state: 0xBA1A_5EED)
        #expect(BalanceMath.ledger(bills: rng.shuffled(bills), settlements: []) == ledger)
    }

    // MARK: Settle up (§2.6)

    @Test func largePaymentsChunkIntoRows() throws {
        for chunk in file.chunks {
            let rows = BalanceMath.chunks(chunk.amount)
            if let count = chunk.rowCount, let each = chunk.each {
                #expect(rows == [Int64](repeating: each, count: count), "\(chunk.amount)")
            } else {
                #expect(rows == chunk.rows, "\(chunk.amount)")
            }
        }
        #expect(BalanceMath.chunks(0) == nil)
        #expect(BalanceMath.chunks(-5) == nil)
        #expect(BalanceMath.chunks(1_000_000_001) == [1_000_000_000, 1])

        // S6: settling the first transfer, 1.5 × 10⁹, records two rows of one group, without paid fields.
        let s6 = try #require(file.simplify.first { $0.name.hasPrefix("S6 ") })
        let ledger = BalanceLedger(nets: [gbp: file.keyed(s6.nets)], transfers: [gbp: BalanceMath.simplify(file.keyed(s6.nets))])
        let rows = ledger.rows(myKey: file.key("m:e1"))
        #expect(rows.map(\.amount) == [1_500_000_000, 1_000_000_000])
        let group = file.id("99")
        let plan = try #require(SettleUp.plan(rows[0], amount: rows[0].amount, parties: [:], groupID: group))
        #expect(plan.rows == [1_000_000_000, 500_000_000].map {
            SettlementPlan.Row(from: member("e2"), to: member("e1"), amountMinor: $0, currency: gbp)
        })
        #expect(plan.groupID == group)
        #expect(plan.paid == nil)
        // The second is exactly 10⁹: one row, no group. A partial payment leaves the rest owed.
        let second = try #require(SettleUp.plan(rows[1], amount: rows[1].amount, parties: [:], groupID: group))
        #expect(second.rows.map(\.amountMinor) == [1_000_000_000] && second.groupID == nil)
        #expect(SettleUp.plan(rows[1], amount: 1, parties: [:])?.rows.map(\.amountMinor) == [1])
        // Never more than owed, never less than 1, never past 20 rows.
        #expect(SettleUp.plan(rows[1], amount: rows[1].amount + 1, parties: [:]) == nil)
        #expect(SettleUp.plan(rows[1], amount: 0, parties: [:]) == nil)
        let huge = BalanceRow(currency: gbp, from: file.key("m:e2"), to: file.key("m:e1"), amount: 30_000_000_000)
        #expect(SettleUp.plan(huge, amount: huge.amount, parties: [:]) == nil)
        #expect(SettleUp.plan(huge, amount: 20_000_000_000, parties: [:])?.rows.count == 20)
        // Guests are settled by their spelling; former members and unknown guests can't be.
        let parties = file.ledger(file.vector("B7")).parties
        let guestRow = BalanceRow(currency: gbp, from: file.key("g:Sam"), to: file.key("m:e1"), amount: 800)
        #expect(SettleUp.plan(guestRow, amount: 800, parties: parties)?.rows.first?.from == .guest(name: "Sam"))
        #expect(SettleUp.plan(guestRow, amount: 800, parties: [:]) == nil)
        #expect(SettleUp.plan(BalanceRow(currency: gbp, from: "f", to: file.key("m:e1"), amount: 1), amount: 1, parties: parties) == nil)
        #expect(SettleUp.party("me", parties: [:]) == .me)
    }

    @Test func convertedPlansSettleEveryCurrency() throws {
        let table = file.table
        #expect(file.converted.map { String($0.name.prefix { $0 != " " }) } == ["X1", "X2", "X3"])
        for vector in file.converted {
            let transfers = vector.transfers.map(file.row)
            let me = file.key(vector.me), other = file.key(vector.other)
            let plan = SettleUp.converted(me: me, other: other, transfers: transfers, home: vector.home, table: table)
            guard let parts = vector.parts else {
                #expect(plan == nil, "\(vector.name)")
                continue
            }
            let converted = try #require(plan, "\(vector.name)")
            #expect(converted.parts == parts, "\(vector.name)")
            #expect(converted.payer == vector.payer.map(file.key), "\(vector.name)")
            #expect(converted.paid == vector.paid, "\(vector.name)")
            #expect(converted.paidCurrency == vector.paidCurrency, "\(vector.name)")
            #expect(converted.fxDate == file.fx.date)
            #expect(converted.rows == transfers, "\(vector.name)")
            // Recorded, every row in full, in one group with the same paid fields...
            let group = file.id("77")
            let recorded = try #require(SettleUp.plan(converted, parties: [:], groupID: group))
            #expect(recorded.groupID == group)
            #expect(recorded.paid == SettlementPlan.Paid(minor: converted.paid, currency: vector.home, fxDate: file.fx.date))
            #expect(recorded.rows.count == transfers.count)
            // ...so each currency's balance between them clears exactly.
            var owed = BalanceLedger()
            for row in transfers {
                owed.nets[row.currency, default: [:]][row.to, default: 0] += row.amount
                owed.nets[row.currency, default: [:]][row.from, default: 0] -= row.amount
            }
            let paid = BalanceMath.ledger(bills: [], settlements: recorded.rows.enumerated().map { index, row in
                BillSettlementSnapshot(id: file.id("f\(index)"), listID: nil, billID: nil, from: row.from, to: row.to,
                                       amountMinor: row.amountMinor, currency: row.currency, groupID: recorded.groupID,
                                       paidMinor: recorded.paid?.minor, paidCurrency: recorded.paid?.currency, fxDate: recorded.paid?.fxDate)
            })
            for (currency, nets) in owed.nets {
                for (key, amount) in nets { #expect(amount + (paid.nets[currency]?[key] ?? 0) == 0, "\(vector.name) \(currency)") }
            }
        }

        // Offered only across two or more currencies, with every rate and the home currency's, each
        // transfer and the net at most 10⁹; other people's transfers take no part.
        let (me, other, third) = (file.key("m:e1"), file.key("m:e2"), file.key("m:e3"))
        func row(_ from: String, _ to: String, _ amount: Int64, _ currency: String) -> BalanceRow {
            BalanceRow(currency: currency, from: from, to: to, amount: amount)
        }
        let one = [row(me, other, 2340, gbp), row(other, third, 1000, "EUR")]
        #expect(SettleUp.converted(me: me, other: other, transfers: one, home: gbp, table: table) == nil)
        #expect(SettleUp.converted(me: me, other: me, transfers: one, home: gbp, table: table) == nil)
        let two = [row(me, other, 2340, gbp), row(me, other, 1000, "EUR")]
        #expect(SettleUp.converted(me: me, other: other, transfers: two, home: "AED", table: table) == nil)
        #expect(SettleUp.converted(me: me, other: other, transfers: two, home: "USD", table: table)?.paidCurrency == "USD")
        let cap = [row(me, other, 1_000_000_000, "JPY"), row(other, me, 1, gbp)]
        #expect(SettleUp.converted(me: me, other: other, transfers: cap, home: "JPY", table: table)?.paid == 999_999_998)
        let overRow = [row(me, other, 1_000_000_001, "JPY"), row(other, me, 1, gbp)]
        #expect(SettleUp.converted(me: me, other: other, transfers: overRow, home: "JPY", table: table) == nil)
        let overNet = [row(me, other, 1_000_000_000, gbp), row(me, other, 1_000_000_000, "EUR")]
        #expect(SettleUp.converted(me: me, other: other, transfers: overNet, home: gbp, table: table) == nil)
        // Currencies that cancel out: nothing to pay, both still cleared.
        let even = try #require(SettleUp.converted(me: me, other: other, transfers: [row(me, other, 836, gbp), row(other, me, 1000, "EUR")],
                                                   home: gbp, table: table))
        #expect(even.paid == 0 && even.payer == other && even.rows.count == 2)
        #expect(even.amounts == [gbp: 836, "EUR": -1000])
    }

    @Test func rowsOrderMeFirstThenByCurrencyAndAmount() {
        let (me, sam, alex, kim) = (file.key("m:e1"), file.key("m:e2"), file.key("m:e3"), file.key("m:e4"))
        let ledger = BalanceLedger(transfers: [
            "USD": [Transfer(from: me, to: sam, amount: 900), Transfer(from: alex, to: kim, amount: 200), Transfer(from: sam, to: kim, amount: 200)],
            gbp: [Transfer(from: alex, to: me, amount: 300), Transfer(from: sam, to: me, amount: 700), Transfer(from: me, to: alex, amount: 50)],
            "EUR": [Transfer(from: sam, to: alex, amount: 500), Transfer(from: me, to: sam, amount: 100)],
        ])
        let expected = [
            BalanceRow(currency: "EUR", from: me, to: sam, amount: 100), BalanceRow(currency: gbp, from: me, to: alex, amount: 50),
            BalanceRow(currency: "USD", from: me, to: sam, amount: 900),
            BalanceRow(currency: gbp, from: sam, to: me, amount: 700), BalanceRow(currency: gbp, from: alex, to: me, amount: 300),
            BalanceRow(currency: "EUR", from: sam, to: alex, amount: 500),
            BalanceRow(currency: "USD", from: sam, to: kim, amount: 200), BalanceRow(currency: "USD", from: alex, to: kim, amount: 200),
        ]
        // sam (…e2) sorts before alex (…e3) by key.
        #expect(PartyKey.precedes(sam, alex))
        #expect(ledger.rows(myKey: me) == expected)
        #expect(ledger.rows(myKey: me).map { $0.group(myKey: me) } == [0, 0, 0, 1, 1, 2, 2, 2])
        // The same rows from someone else's phone put theirs first.
        #expect(ledger.rows(myKey: kim).prefix(2).map(\.to) == [kim, kim])

        // History: settled date descending (nil as created), then created descending, then id ascending.
        func paid(_ short: String, settled: TimeInterval?, created: TimeInterval?) -> BillSettlementSnapshot {
            var row = settlement(short, from: member("e2"), to: member("e1"), 100)
            row.settledAt = settled.map(Date.init(timeIntervalSince1970:))
            row.createdAt = created.map(Date.init(timeIntervalSince1970:))
            return row
        }
        let history = [paid("f1", settled: 100, created: 50), paid("f2", settled: nil, created: 300), paid("f3", settled: 200, created: 10),
                       paid("f4", settled: 200, created: 20), paid("f6", settled: 200, created: 20), paid("f5", settled: 200, created: 20)]
        #expect(BalanceMath.history(history).map(\.id) == ["f2", "f4", "f5", "f6", "f3", "f1"].map(file.id))
    }

    // MARK: Pending settlements (the owner's settlement status)

    @Test func pendingPaymentsLeaveTheDebtAndAreReported() {
        // B11: Sam says he's sent Me £13.34; until Me confirms, the debt and its transfer stay.
        let b11 = file.ledger(file.vector("B11"))
        let b1 = file.ledger(file.vector("B1"))
        #expect(b11.nets == b1.nets && b11.transfers == b1.transfers)
        let (me, sam, alex) = (file.key("m:e1"), file.key("m:e2"), file.key("m:e3"))
        #expect(b11.pending == [PendingPayment(currency: gbp, from: sam, to: me, amount: 1334, settlementIDs: [file.id("f3")])])
        #expect(b11.pendingAmount(from: sam, to: me, currency: gbp) == 1334)
        #expect(b11.pendingAmount(from: alex, to: me, currency: gbp) == 0)
        #expect(b11.pendingAmount(from: sam, to: me, currency: "EUR") == 0)
        #expect(!b11.isEmpty)
        // B13: pending rows add up per pair and currency, with their ids; one to a guest (who has no account
        // to confirm with) is confirmed and nets.
        let b13 = file.ledger(file.vector("B13"))
        #expect(b13.pending.map(\.settlementIDs) == [[file.id("f6")], [file.id("f4"), file.id("f5")]])
        #expect(b13.pendingAmount(from: sam, to: me, currency: gbp) == 1000)
        #expect(b13.nets["EUR"]?[file.key("g:Émile")] == -500)
        // Their parties are still known, for the names.
        let onlyPending = BalanceMath.ledger(bills: [], settlements: file.vector("B11").settlements.map(file.settlement))
        #expect(onlyPending.parties.count == 2 && onlyPending.nets.isEmpty && !onlyPending.isEmpty)
        // A pending payment to a former member, or to "me" on a personal scope, can't wait for anyone either.
        let personal = BalanceMath.ledger(bills: [], settlements: [
            { var row = settlement("f1", from: .guest(name: "Sam"), to: .me, 500); row.status = .pending; return row }(),
            { var row = settlement("f2", from: member("e1"), to: .former, 200); row.status = .pending; return row }(),
        ])
        #expect(personal.pending.isEmpty)
        #expect(personal.nets == [gbp: ["me": -500, file.key("g:Sam"): 500]] && personal.former == [gbp: [file.key("m:e1"): 200]])
        // Stored statuses: none (an M7 row) is confirmed, an unknown one never nets.
        #expect(BillSettlementStatus(stored: nil) == .confirmed)
        #expect(BillSettlementStatus(stored: "confirmed") == .confirmed)
        #expect(BillSettlementStatus(stored: "pending") == .pending)
        #expect(BillSettlementStatus(stored: "disputed") == .pending)
        #expect(BillSettlementStatus.allCases.map(\.rawValue) == ["pending", "confirmed"])
        #expect(settlement("f1", from: .me, to: .guest(name: "Sam"), 1).status == .confirmed)
    }

    @Test func confirmedPaymentsSettleTheDebt() {
        // B12: the same payment, confirmed, settles (as B6, whose M7-shaped row has no status).
        let b12 = file.ledger(file.vector("B12"))
        #expect(b12.pending.isEmpty)
        let b6 = file.ledger(file.vector("B6"))
        #expect(b12.nets == b6.nets && b12.transfers == b6.transfers)
        // Confirming a pending row moves it from the summary into the nets.
        var rows = file.vector("B11").settlements.map(file.settlement)
        let bills = file.vector("B11").bills.map(file.bill)
        rows[0].status = .confirmed
        let confirmed = BalanceMath.ledger(bills: bills, settlements: rows)
        #expect(confirmed.nets == b12.nets && confirmed.transfers == b12.transfers && confirmed.pending.isEmpty)
    }

    @Test func declinedPendingPaymentsDisappear() {
        // Declined or cancelled, the pending row is deleted: a tombstone, out of the snapshots. Nothing of it stays.
        let bills = file.vector("B11").bills.map(file.bill)
        #expect(BalanceMath.ledger(bills: bills, settlements: []) == file.ledger(file.vector("B1")))
        let b13 = file.vector("B13")
        let kept = b13.settlements.map(file.settlement).filter { $0.id != file.id("f4") }
        let declined = BalanceMath.ledger(bills: b13.bills.map(file.bill), settlements: kept)
        #expect(declined.pendingAmount(from: file.key("m:e2"), to: file.key("m:e1"), currency: gbp) == 600)
        #expect(declined.pending.first { $0.currency == gbp }?.settlementIDs == [file.id("f5")])
        #expect(declined.nets == file.ledger(b13).nets)
    }

    @Test func paymentsWaitForAMemberRecipientToConfirm() throws {
        let (me, sam) = (file.key("m:e1"), file.key("m:e2"))
        let parties = file.ledger(file.vector("B7")).parties
        // I pay Sam: pending until Sam confirms. Sam pays me and I record it: confirmed. The owner records
        // Sam paying me: pending, for me to confirm. On a personal scope (no recorder) or to a guest: confirmed.
        let toSam = BalanceRow(currency: gbp, from: me, to: sam, amount: 2340)
        #expect(SettleUp.plan(toSam, amount: 2340, parties: [:], recorder: me)?.status == .pending)
        let toMe = BalanceRow(currency: gbp, from: sam, to: me, amount: 2340)
        #expect(SettleUp.plan(toMe, amount: 2340, parties: [:], recorder: me)?.status == .confirmed)
        #expect(SettleUp.plan(toMe, amount: 2340, parties: [:], recorder: file.key("m:e9"))?.status == .pending)
        #expect(SettleUp.plan(toSam, amount: 2340, parties: [:])?.status == .confirmed)
        let toGuest = BalanceRow(currency: gbp, from: me, to: file.key("g:Sam"), amount: 800)
        #expect(SettleUp.plan(toGuest, amount: 800, parties: parties, recorder: me)?.status == .confirmed)
        #expect(SettleUp.plan(BalanceRow(currency: gbp, from: "me", to: file.key("g:Sam"), amount: 800), amount: 800,
                              parties: parties)?.status == .confirmed)
        // Chunked rows share the status.
        let large = BalanceRow(currency: gbp, from: me, to: sam, amount: 2_500_000_000)
        let chunked = try #require(SettleUp.plan(large, amount: large.amount, parties: [:], recorder: me))
        #expect(chunked.rows.count == 3 && chunked.status == .pending)
        // A converted group is pending whenever the other person is a member, whichever way the net goes (X1 has
        // me paying, X2 Sam), and confirmed only for a guest or a former member counterpart.
        for vector in file.converted.prefix(2) {
            let plan = try #require(SettleUp.converted(me: file.key(vector.me), other: file.key(vector.other),
                                                       transfers: vector.transfers.map(file.row), home: vector.home, table: file.table))
            #expect(SettleUp.plan(plan, parties: [:], recorder: me)?.status == .pending, "\(vector.name)")
            #expect(SettleUp.plan(plan, parties: [:], recorder: file.key(vector.other))?.status == .confirmed, "\(vector.name)")
            #expect(SettleUp.plan(plan, parties: [:])?.status == .confirmed, "\(vector.name)")
            for counterpart in [PartyKey.guest("Sam"), PartyKey.former] {
                var toOther = plan
                toOther.other = counterpart
                #expect(SettleUp.plan(toOther, parties: [:], recorder: me)?.status == .confirmed, "\(vector.name) \(counterpart)")
            }
        }
        // Recorded as planned, a pending payment leaves the debt; confirmed, it clears it.
        let bills = file.vector("B1").bills.map(file.bill)
        let plan = try #require(SettleUp.plan(BalanceRow(currency: gbp, from: sam, to: me, amount: 1334), amount: 1334, parties: [:],
                                              recorder: file.key("m:e3")))
        var row = BillSettlementSnapshot(id: file.id("f9"), listID: nil, billID: nil, from: plan.rows[0].from, to: plan.rows[0].to,
                                         amountMinor: plan.rows[0].amountMinor, currency: gbp, status: plan.status)
        #expect(BalanceMath.ledger(bills: bills, settlements: [row]).nets == file.ledger(file.vector("B1")).nets)
        row.status = .confirmed
        #expect(BalanceMath.ledger(bills: bills, settlements: [row]).nets == file.ledger(file.vector("B6")).nets)
    }

    @Test func billsPastTheGrossCapAreTooLarge() throws {
        let limit = BillMath.maxMinor
        let me = participant("a1", .member(userID: file.userID("e1")), position: 0)
        let sam = participant("a2", .member(userID: file.userID("e2")), position: 1)
        var atCap = bill("b1", payer: "a1", people: [me, sam], total: 600_000_000, claims: [("a2", BillMath.partsPerUnit)])
        atCap.service = BillMath.Extra(amountMinor: 200_000_000, split: .proRata)
        atCap.tip = BillMath.Extra(amountMinor: 100_000_000, split: .proRata)
        atCap.tax = BillMath.Extra(amountMinor: 100_000_000, split: .proRata)
        // The discount isn't part of the gross total.
        atCap.discount = BillMath.Extra(amountMinor: 600_000_000, split: .proRata)
        #expect(atCap.problems == [])
        #expect(atCap.result?.shares[sam.id]?.total == limit - 600_000_000)
        // Every one-bill debt at the cap fits one settlement row.
        var noDiscount = atCap
        noDiscount.discount = .zero
        let debt = try #require(noDiscount.result?.shares[sam.id]?.total)
        #expect(debt == limit && BalanceMath.chunks(debt) == [debt])
        for field in [\BillSnapshot.service, \.tip, \.tax] {
            var over = atCap
            over[keyPath: field].amountMinor += 1
            #expect(over.problems == [.tooLarge])
            #expect(over.result == nil)
            // Not counted, and reported; but rules 1 and 2 come first.
            let ledger = BalanceMath.ledger(bills: [over], settlements: [])
            #expect(ledger.tooLarge == 1 && ledger.nets.isEmpty && ledger.unclaimed.isEmpty && ledger.noPayer == 0)
            var atTable = over
            atTable.mode = .payAtTable
            #expect(BalanceMath.ledger(bills: [atTable], settlements: []).tooLarge == 0)
            var payerless = over
            payerless.payerParticipantID = nil
            let noPayer = BalanceMath.ledger(bills: [payerless], settlements: [])
            #expect(noPayer.noPayer == 1 && noPayer.tooLarge == 0)
        }
        var lines = atCap
        lines.lines[0].totalMinor += 1
        #expect(lines.problems == [.tooLarge])
    }

    // MARK: Stored values and sentences

    @Test func expenseAndRecurringBillSourcesReadBack() {
        #expect(BillSource(stored: "expense") == .expense)
        #expect(BillSource(stored: "recurring") == .recurring)
        #expect(BillSource(stored: "scan") == .scan)
        #expect(BillSource(stored: "email") == .manual)
        #expect(BillSource.allCases.map(\.rawValue) == ["scan", "manual", "expense", "recurring"])
        // A settlement's group fields default to none.
        let row = settlement("f1", from: .me, to: .guest(name: "Sam"), 100)
        #expect(row.groupID == nil && row.paidMinor == nil && row.paidCurrency == nil && row.fxDate == nil)
    }

    @Test func balanceSentencesNameEveryone() throws {
        let gb = Locale(identifier: "en_GB")
        let ledger = file.ledger(file.vector("B5"))
        let names = BalanceNames(myKey: file.key("m:e1"), members: [file.userID("e2").uppercased(): "Sam"], onList: [file.userID("e1"), file.userID("e2")])
        #expect(BalanceText.summary(ledger, names: names, locale: gb) == ["You owe €10.00", "You're owed £10.00"])
        let rows = ledger.rows(myKey: names.myKey)
        #expect(rows.map { BalanceText.row($0, names: names, ledger: ledger, locale: gb) }
            == ["You owe Sam €10.00", "Sam owes you £10.00", "Member owes Sam €10.00"])
        #expect(names.hasLeft(file.key("m:e3")) && !names.hasLeft(file.key("m:e2")) && !names.hasLeft(names.myKey))
        #expect(BalanceText.identifier("balances-transfer", rows[1], names: names, ledger: ledger) == "balances-transfer-Sam-You-GBP")
        #expect(BalanceText.rowLabel(rows[2], names: names, ledger: ledger, convertedMinor: 836, home: gbp, locale: gb)
            == "Member owes Sam €10.00, about £8.36, Left the list")
        // The converted total of my position: £10.00 owed, €10.00 owing (≈ £8.36).
        #expect(BalanceText.total(ledger, names: names, home: gbp, table: file.table, locale: gb) == "In total you're owed ≈ £1.64")
        #expect(BalanceText.total(ledger, names: names, home: "AED", table: file.table, locale: gb) == nil)
        #expect(BalanceText.total(ledger, names: names, home: gbp, table: nil, locale: gb) == nil)
        // No total while one of my currencies has no rate (it would leave that one out), nor for one currency.
        let (me, sam) = (names.myKey, file.key("m:e2"))
        let withDirhams = BalanceLedger(nets: [gbp: [me: 1000, sam: -1000], "AED": [me: -500, sam: 500]])
        #expect(BalanceText.total(withDirhams, names: names, home: gbp, table: file.table, locale: gb) == nil)
        let poundsOnly = BalanceLedger(nets: [gbp: [me: 1000, sam: -1000]])
        #expect(BalanceText.total(poundsOnly, names: names, home: gbp, table: file.table, locale: gb) == nil)
        let even = BalanceLedger(nets: [gbp: [me: 836, sam: -836], "EUR": [me: -1000, sam: 1000]])
        #expect(BalanceText.total(even, names: names, home: gbp, table: file.table, locale: gb) == "In total you're even")
        let owing = BalanceLedger(nets: [gbp: [me: 100, sam: -100], "EUR": [me: -1000, sam: 1000]])
        #expect(BalanceText.total(owing, names: names, home: gbp, table: file.table, locale: gb) == "In total you owe ≈ £7.36")
        #expect(BalanceText.summary(BalanceLedger(), names: names, locale: gb) == ["You're all settled up"])
        // Former members, notes, payments.
        let b8 = file.ledger(file.vector("B8"))
        #expect(b8.formerRows.map { BalanceText.former($0.key, amount: $0.amount, currency: $0.currency, names: names, ledger: b8, locale: gb) }
            == ["Former members owe you £7.00"])
        #expect(BalanceText.former(file.key("m:e2"), amount: -300, currency: gbp, names: names, ledger: b8, locale: gb)
            == "Sam owes former members £3.00")
        let b4 = file.ledger(file.vector("B4"))
        #expect(BalanceText.notes(b4, locale: gb) == ["£5.00 still unclaimed isn't counted."])
        #expect(BalanceText.noPayer(1) == "One bill has no payer, so it isn't counted.")
        #expect(BalanceText.noPayer(3) == "3 bills have no payer, so they aren't counted.")
        #expect(BalanceText.noPayer(0) == nil)
        var together = settlement("f1", from: member("e1"), to: member("e2"), 2340)
        #expect(BalanceText.payment(together, names: names, ledger: ledger, locale: gb) == "You paid Sam £23.40")
        #expect(BalanceText.settledTogether(together, locale: gb) == nil)
        together.groupID = file.id("77")
        together.paidMinor = 2799
        together.paidCurrency = gbp
        together.fxDate = "2026-11-12"
        #expect(BalanceText.settledTogether(together, locale: gb) == "Settled together as £27.99")
        let toMe = settlement("f2", from: member("e2"), to: member("e1"), 500)
        #expect(BalanceText.payment(toMe, names: names, ledger: ledger, locale: gb) == "Sam paid you £5.00")
        #expect(BalanceText.rates(file.table, locale: gb) == "Rates from the European Central Bank, 12 Nov 2026")
        #expect(BalanceText.noRate(["KWD", "AED"]) == "No exchange rate for AED, KWD.")
        // The Settle Up sheet.
        #expect(BalanceText.settleTitle(from: names.myKey, to: file.key("m:e2"), names: names, ledger: ledger) == "You owe Sam")
        #expect(BalanceText.settleTitle(from: file.key("m:e3"), to: file.key("m:e2"), names: names, ledger: ledger) == "Member owes Sam")
        let x1 = file.converted[0]
        let plan = try #require(SettleUp.converted(me: file.key(x1.me), other: file.key(x1.other), transfers: x1.transfers.map(file.row),
                                                   home: x1.home, table: file.table))
        #expect(BalanceText.part(plan, currency: "EUR", locale: gb) == "€10.00 ≈ £8.36")
        #expect(BalanceText.part(plan, currency: "USD", locale: gb) == "−US$5.00 ≈ −£3.77")
        #expect(BalanceText.planTotal(plan, locale: gb) == "Total £27.99")
        // The toggle's spoken value keeps its state (a custom value replaces the switch's own on/off; T12 review).
        #expect(BalanceText.convertValue(plan, isOn: true, locale: gb) == "On, Total £27.99")
        #expect(BalanceText.convertValue(plan, isOn: false, locale: gb) == "Off, Total £27.99")
        #expect(BalanceText.convertToggle(home: gbp) == "Settle Everything in GBP")
        #expect(BalanceText.amountLimit(2340, currency: gbp, locale: gb) == "Enter an amount up to £23.40.")
        // A payment waiting for its recipient (B13: Me sent Sam €10.00).
        let b13 = file.ledger(file.vector("B13"))
        #expect(b13.pending.map { BalanceText.pending($0, names: names, ledger: b13, locale: gb) }
            == ["€10.00 sent, waiting for Sam to confirm", nil])
    }
}
