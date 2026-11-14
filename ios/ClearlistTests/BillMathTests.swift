//
//  BillMathTests.swift
//  ClearlistTests
//
//  The bill maths (holiday plan M7, docs/plans/designs/M7-bills.md §2): the
//  shared vectors in BillVectors.json, which Android's BillMathTest reads
//  too, and the property tests over 1,000 generated bills. The generator is
//  SplitMix64 on both platforms, so both generate the same bills; the file
//  pins checksums of them, and the fairness counts, to the bit.
//

import Foundation
import Testing
@testable import Clearlist

// MARK: - The shared vectors

/// BillVectors.json, as decoded (unknown keys, like "about", are ignored).
private struct BillVectors: Decodable {
    struct Line: Decodable { let id: String; let position: Int; let quantity: Int64; let total: Int64 }
    struct Claim: Decodable { let line: String?; let participant: String; let parts: Int64 }
    struct Extra: Decodable { let amount: Int64; let split: String }
    struct Share: Decodable {
        let items: Int64, service: Int64, tip: Int64, tax: Int64, discount: Int64, total: Int64
        let lines: [String: Int64]
    }
    struct Expected: Decodable {
        let total: Int64, claimed: Int64
        let shares: [String: Share]
        let unclaimed: Share
        let cash: [String: Int64]?
    }
    struct Vector: Decodable {
        let name: String, bill: String, currency: String
        let participants: [String]
        let lines: [Line]
        let claims: [Claim]
        let extras: [String: Extra]
        let splitTheRestEvenly: [Claim]?
        let expected: Expected
    }
    struct RankOrder: Decodable { let bill: String; let order: [String] }
    struct Tap: Decodable { let quantity: Int64, others: Int64, current: Int64, next: Int64 }
    struct Units: Decodable { let parts: Int64; let locale: String; let text: String }
    struct CashStep: Decodable { let code: String; let exponent: Int; let step: Int64 }
    struct Cash: Decodable { let code: String; let amount: Int64; let cash: Int64; let suggested: Bool }
    struct CashOver: Decodable { let vector: String; let code: String; let over: Int64 }
    struct Generator: Decodable {
        let seed: UInt64, trials: Int
        let firstOutputs: [String]
        let lines: Int, claims: Int
        let billTotalSum: Int64, unclaimedSum: Int64, weightedShareSum: Int64
    }
    struct ClaimPart: Decodable { let k: Int64; let available: Int64; let parts: Int64 }
    struct Action: Decodable {
        let name: String, action: String, bill: String
        let participants: [String]
        let lines: [Line]
        let claims: [Claim]
        let line: String?
        let group: [String]?
        let expected: [Claim]
    }
    /// Split the Rest Evenly with "I didn't have any" marks (M9d §2.3): the claims it gives, and the totals
    /// after them ("unclaimed" is the unclaimed bucket's).
    struct SplitRest: Decodable {
        struct Mark: Decodable { let line: String; let participant: String }
        struct Expected: Decodable { let claims: [Claim]; let totals: [String: Int64] }
        let name: String, bill: String
        let participants: [String]
        let lines: [Line]
        let claims: [Claim]
        let hadNone: [Mark]
        let extras: [String: Extra]
        let expected: Expected
    }

    let idPrefix: String
    let partsPerUnit: Int64
    let ranks: [String: String]
    let rankOrder: RankOrder
    let taps: [Tap]
    let units: [Units]
    let cashSteps: [CashStep]
    let cash: [Cash]
    let cashOver: CashOver
    let fairness: [String: Int]
    let generator: Generator
    let claimParts: [ClaimPart]
    let actions: [Action]
    let splitRest: [SplitRest]
    let vectors: [Vector]

    /// The id for a short id in the file: the prefix, then the short id left-padded with 0 to 12 hex digits.
    func id(_ short: String) -> UUID { billID(short, prefix: idPrefix) }

    func input(bill: String, participants: [String], lines: [Line], claims: [Claim],
               extras: [String: Extra] = [:]) -> BillMath.Input {
        func extra(_ name: String) -> BillMath.Extra {
            extras[name].map { BillMath.Extra(amountMinor: $0.amount, split: BillSplit(stored: $0.split)) } ?? .zero
        }
        return BillMath.Input(
            billID: id(bill),
            participants: participants.map(id),
            lines: lines.map { BillMath.Line(id: id($0.id), position: $0.position, quantity: $0.quantity, totalMinor: $0.total) },
            claims: claims.map { BillMath.Claim(lineID: id($0.line ?? ""), participantID: id($0.participant), parts: $0.parts) },
            service: extra("service"), tip: extra("tip"), tax: extra("tax"), discount: extra("discount"))
    }

    func input(_ vector: Vector) -> BillMath.Input {
        input(bill: vector.bill, participants: vector.participants, lines: vector.lines, claims: vector.claims,
              extras: vector.extras)
    }

    func share(_ share: Share) -> BillMath.Share {
        BillMath.Share(items: share.items, service: share.service, tip: share.tip, tax: share.tax,
                       discount: share.discount,
                       lines: Dictionary(uniqueKeysWithValues: share.lines.map { (id($0.key), $0.value) }))
    }

    func result(_ expected: Expected) -> BillMath.Result {
        BillMath.Result(shares: Dictionary(uniqueKeysWithValues: expected.shares.map { (id($0.key), share($0.value)) }),
                        unclaimed: share(expected.unclaimed), total: expected.total)
    }

    static let shared: BillVectors = {
        // A folder-synced test file, so it's in the test bundle; else read it beside this source.
        let url = Bundle(for: BillVectorsBundleToken.self).url(forResource: "BillVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("BillVectors.json")
        do {
            return try JSONDecoder().decode(BillVectors.self, from: Data(contentsOf: url))
        } catch {
            fatalError("BillVectors.json: \(error)")
        }
    }()
}

private final class BillVectorsBundleToken {}

private let vectorPrefix = "00000000-0000-4000-8000-"

/// `prefix` + `short` left-padded with 0 to 12 hex digits (lowercase, as every id is).
private func billID(_ short: String, prefix: String = vectorPrefix) -> UUID {
    UUID(uuidString: prefix + String(repeating: "0", count: max(0, 12 - short.count)) + short)!
}

private func hexID(_ value: Int) -> UUID { billID(String(value, radix: 16)) }

private func claim(_ line: UUID, _ participant: UUID, _ parts: Int64) -> BillMath.Claim {
    BillMath.Claim(lineID: line, participantID: participant, parts: parts)
}

private func mark(_ line: UUID, _ participant: UUID) -> BillMath.LinePerson {
    BillMath.LinePerson(lineID: line, participantID: participant)
}

// MARK: - The generator (§2.8)

/// SplitMix64, written identically in Android's BillMathTest. BalanceMathTests (M8) uses it too.
struct SplitMix64 {
    var state: UInt64

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }

    /// (next() >>> 1) mod n.
    mutating func r(_ n: Int64) -> Int64 { Int64((next() >> 1) % UInt64(n)) }

    /// Fisher–Yates from the end, j = r(i + 1).
    mutating func shuffled<T>(_ items: [T]) -> [T] {
        var items = items
        var index = items.count - 1
        while index > 0 {
            items.swapAt(index, Int(r(Int64(index + 1))))
            index -= 1
        }
        return items
    }
}

private let unit = BillMath.partsPerUnit

/// Trial `trial`'s bill and the generator after it. Seed 0x5EED + trial; the bill id is the trial in
/// 12 hex digits; people, then lines, take ids from 0x100000. Each choice reads r once, in the
/// order written, and a value r(n) inside a choice is read only when that choice is taken.
/// BalanceMathTests' `ledgersSumToZeroPerCurrency` (M8 §2.13) reads the same 1,000 bills.
func generatedBill(_ trial: Int) -> (input: BillMath.Input, rng: SplitMix64) {
    var rng = SplitMix64(state: 0x5EED + UInt64(trial))
    var counter = 0x100000
    func nextID() -> UUID {
        defer { counter += 1 }
        return hexID(counter)
    }
    let people = (0..<(1 + rng.r(8))).map { _ in nextID() }
    var lines: [BillMath.Line] = []
    for _ in 0..<(1 + rng.r(8)) {
        let id = nextID()
        let quantity: Int64 = [1, 1, 1, 2, 3, 4, 6][Int(rng.r(7))]
        let choice = rng.r(6)
        let total: Int64 = switch choice {
        case 0..<4: [0, 1, 2, 99][Int(choice)]
        case 4: 1 + rng.r(20000)
        default: 1 + rng.r(20_000_000)
        }
        lines.append(BillMath.Line(id: id, position: Int(rng.r(4)), quantity: quantity, totalMinor: total))
    }
    var claims: [BillMath.Claim] = []
    for line in lines {
        var left = line.quantity * unit
        for person in people where rng.r(2) == 0 {
            let choice = rng.r(6)
            let parts = min(choice < 5 ? [unit, unit / 2, unit / 3, unit / 7, unit / 16][Int(choice)] : 1 + rng.r(unit), left)
            if parts > 0 {
                claims.append(BillMath.Claim(lineID: line.id, participantID: person, parts: parts))
                left -= parts
            }
        }
    }
    func extra() -> BillMath.Extra {
        guard rng.r(2) == 0 else { return .zero }
        let amount = rng.r(5001)
        return BillMath.Extra(amountMinor: amount, split: [BillSplit.proRata, .equal][Int(rng.r(2))])
    }
    let service = extra(), tip = extra(), tax = extra()
    let sum = lines.reduce(Int64(0)) { $0 + $1.totalMinor }
    let discount = rng.r(2) == 0 && sum > 0 ? BillMath.Extra(amountMinor: rng.r(sum + 1), split: .proRata) : .zero
    let input = BillMath.Input(billID: hexID(trial), participants: people, lines: lines, claims: claims,
                               service: service, tip: tip, tax: tax, discount: discount)
    return (input, rng)
}

private let trials = 0..<1000

private func split(_ input: BillMath.Input) -> BillMath.Result {
    guard let result = BillMath.split(input) else { fatalError("too large: \(input)") }
    return result
}

/// Every bucket's share: the participants', then the unclaimed one.
private func buckets(_ result: BillMath.Result, _ input: BillMath.Input) -> [BillMath.Share] {
    input.participants.map { result.shares[$0] ?? BillMath.Share() } + [result.unclaimed]
}

@MainActor
@Suite struct BillMathTests {
    private let file = BillVectors.shared
    private var b1: UUID { file.id("b1") }

    // MARK: Shared vectors (§2.7)

    @Test func sharedVectorsSplitExactly() throws {
        #expect(file.partsPerUnit == BillMath.partsPerUnit)
        #expect(file.vectors.map(\.name) == (1...17).map { "V\($0)" })
        for vector in file.vectors {
            var input = file.input(vector)
            if let after = vector.splitTheRestEvenly {
                let changes = BillMath.splitTheRestEvenly(input)
                #expect(changes == after.map {
                    BillMath.Claim(lineID: file.id($0.line ?? ""), participantID: file.id($0.participant), parts: $0.parts)
                }, "\(vector.name)")
                input = input.applying(changes)
            }
            if pastTheGrossCap.contains(vector.name) {
                try expectPastTheGrossCap(input, vector.name)
                continue
            }
            #expect(BillMath.problems(input) == [], "\(vector.name)")
            let result = try #require(BillMath.split(input), "\(vector.name)")
            #expect(result == file.result(vector.expected), "\(vector.name)")
            #expect(result.claimed == vector.expected.claimed, "\(vector.name)")
            #expect(BillMath.billTotal(input) == vector.expected.total, "\(vector.name)")
            for (person, share) in vector.expected.shares {
                #expect(result.shares[file.id(person)]?.total == share.total, "\(vector.name) \(person)")
            }
            for (person, cash) in vector.expected.cash ?? [:] {
                let step = BillMath.cashStep(code: vector.currency, exponent: MinorUnits.exponent(vector.currency))
                #expect(BillMath.cash(result.shares[file.id(person)]?.total ?? 0, step: step) == cash, "\(vector.name) \(person)")
            }
        }
    }

    /// M7's two "largest amounts" vectors: lines of 1,000,000,000 and every extra at 1,000,000,000, a gross
    /// total of 4 × 10⁹. M8 §2.9 caps a bill's gross total (Σ lines + service + tip + tax) at 10⁹, so they're
    /// now too large to split, and their expected splits can't be reached; the vectors stay in the shared
    /// file unchanged.
    private let pastTheGrossCap: Set<String> = ["V16", "V17"]

    /// The vector is refused as too large, and the same bill with its extras cut to fit the cap (the lines
    /// already reach it; the discount stays at 10⁹) still splits at the largest amounts, every bucket adding up.
    private func expectPastTheGrossCap(_ input: BillMath.Input, _ name: String) throws {
        let gross = input.lines.reduce(Int64(0)) { $0 + $1.totalMinor }
            + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor
        #expect(gross > BillMath.maxMinor, "\(name)")
        #expect(BillMath.problems(input) == [.tooLarge], "\(name)")
        #expect(BillMath.split(input) == nil, "\(name)")
        #expect(BillMath.billTotal(input) == nil, "\(name)")
        var capped = input
        capped.service = .zero
        capped.tip = .zero
        capped.tax = .zero
        let itemsSum = capped.lines.reduce(Int64(0)) { $0 + $1.totalMinor }
        #expect(itemsSum == BillMath.maxMinor, "\(name)")
        #expect(BillMath.problems(capped) == [], "\(name)")
        let result = try #require(BillMath.split(capped), "\(name)")
        let all = buckets(result, capped)
        #expect(all.reduce(0) { $0 + $1.total } == BillMath.billTotal(capped), "\(name)")
        for line in capped.lines {
            #expect(all.reduce(0) { $0 + ($1.lines[line.id] ?? 0) } == line.totalMinor, "\(name)")
        }
        #expect(all.reduce(0) { $0 + $1.discount } == min(capped.discount.amountMinor, itemsSum), "\(name)")
    }

    @Test func tieRanksMatchSHA256() {
        for person in ["a1", "a2", "a3", "a4"] {
            #expect(String(BillMath.rank(billID: b1, participantID: file.id(person))) == file.ranks[person])
        }
        // A = 17478095568315608512 > Int64.max: the rank is unsigned.
        #expect(BillMath.rank(billID: b1, participantID: file.id("a1")) > UInt64(Int64.max))
        #expect(BillMath.rankOrder(["a1", "a2", "a3", "a4"].map(file.id), billID: b1) == ["a4", "a2", "a3", "a1"].map(file.id))
        let seven = (1...7).map { file.id("d\($0)") }
        #expect(BillMath.rankOrder(seven.reversed(), billID: file.id(file.rankOrder.bill)) == file.rankOrder.order.map(file.id))
    }

    // MARK: Properties (§2.8)

    @Test func everyBucketSumsToTheBillTotal() {
        var rng = SplitMix64(state: file.generator.seed)
        #expect((0..<3).map { _ in String(rng.next()) } == file.generator.firstOutputs)
        var lines = 0, claims = 0
        var totals: Int64 = 0, unclaimed: Int64 = 0, weighted: Int64 = 0
        for trial in trials {
            let input = generatedBill(trial).input
            let result = split(input)
            let all = buckets(result, input)
            #expect(all.reduce(0) { $0 + $1.total } == BillMath.billTotal(input), "trial \(trial)")
            for line in input.lines {
                #expect(all.reduce(0) { $0 + ($1.lines[line.id] ?? 0) } == line.totalMinor, "trial \(trial)")
            }
            let itemsSum = input.lines.reduce(Int64(0)) { $0 + $1.totalMinor }
            #expect(all.reduce(0) { $0 + $1.items } == itemsSum)
            #expect(all.reduce(0) { $0 + $1.service } == input.service.amountMinor, "trial \(trial)")
            #expect(all.reduce(0) { $0 + $1.tip } == input.tip.amountMinor, "trial \(trial)")
            #expect(all.reduce(0) { $0 + $1.tax } == input.tax.amountMinor, "trial \(trial)")
            #expect(all.reduce(0) { $0 + $1.discount } == min(input.discount.amountMinor, itemsSum), "trial \(trial)")
            lines += input.lines.count
            claims += input.claims.count
            totals += result.total
            unclaimed += result.unclaimed.total
            for (index, person) in input.participants.enumerated() {
                weighted += (result.shares[person]?.total ?? 0) * Int64(index + 1)
            }
        }
        // The same 1,000 bills, and the same split of them, as Android and the reference.
        #expect(lines == file.generator.lines)
        #expect(claims == file.generator.claims)
        #expect(totals == file.generator.billTotalSum)
        #expect(unclaimed == file.generator.unclaimedSum)
        #expect(weighted == file.generator.weightedShareSum)
    }

    @Test func noNegativesWithoutAnEqualDiscount() {
        for trial in trials {
            let input = generatedBill(trial).input
            #expect(input.discount.split == .proRata)
            for share in buckets(split(input), input) {
                #expect(share.total >= 0, "trial \(trial)")
                #expect(share.discount <= share.items, "trial \(trial)")
            }
        }
    }

    @Test func inputOrderNeverChangesTheResult() {
        for trial in trials {
            var (input, rng) = generatedBill(trial)
            let result = split(input)
            input.participants = rng.shuffled(input.participants)
            input.lines = rng.shuffled(input.lines)
            input.claims = rng.shuffled(input.claims)
            #expect(split(input) == result, "trial \(trial)")
        }
    }

    @Test func eachStepIsWithinOneMinorUnitOfExact() {
        /// amount is floor(a·w/W) or that + 1, and 0 when the weight is.
        func isNearExact(_ amount: Int64, _ a: Int64, _ weight: Int64, _ whole: Int64) -> Bool {
            guard weight > 0, whole > 0 else { return amount == 0 }
            let floor = a * weight / whole
            return amount == floor || amount == floor + 1
        }
        for trial in trials {
            let input = generatedBill(trial).input
            let result = split(input)
            let people = input.participants
            for line in input.lines {
                let whole = line.quantity * unit
                var claimed: Int64 = 0
                for person in people {
                    let parts = BillMath.parts(of: person, line: line.id, in: input)
                    claimed += parts
                    #expect(isNearExact(result.shares[person]?.lines[line.id] ?? 0, line.totalMinor, parts, whole))
                }
                #expect(isNearExact(result.unclaimed.lines[line.id] ?? 0, line.totalMinor, whole - claimed, whole))
            }
            let itemsSum = input.lines.reduce(Int64(0)) { $0 + $1.totalMinor }
            let extras: [(BillMath.Extra, Int64, KeyPath<BillMath.Share, Int64>)] = [
                (input.service, input.service.amountMinor, \.service), (input.tip, input.tip.amountMinor, \.tip),
                (input.tax, input.tax.amountMinor, \.tax),
                (input.discount, min(input.discount.amountMinor, itemsSum), \.discount),
            ]
            for (extra, amount, field) in extras {
                let byItems = extra.split == .proRata && itemsSum > 0
                for person in people {
                    let share = result.shares[person] ?? BillMath.Share()
                    let ok = byItems
                        ? isNearExact(share[keyPath: field], amount, share.items, itemsSum)
                        : isNearExact(share[keyPath: field], amount, 1, Int64(people.count))
                    #expect(ok, "trial \(trial)")
                }
                #expect(byItems
                    ? isNearExact(result.unclaimed[keyPath: field], amount, result.unclaimed.items, itemsSum)
                    : result.unclaimed[keyPath: field] == 0, "trial \(trial)")
            }
        }
    }

    @Test func equalSplitsStayWithinOnePenny() {
        // 500 trials, seed 0x5EED + 1000 + t: n = 2 + r(8) people (unit divides by each), m = 1 + r(12)
        // lines of one total T = r(20001), each shared equally by everyone, then an equal tip r(5001).
        for trial in 0..<500 {
            var rng = SplitMix64(state: 0x5EED + 1000 + UInt64(trial))
            let count = 2 + rng.r(8)
            let lineCount = 1 + rng.r(12)
            let total = rng.r(20001)
            let tip = rng.r(5001)
            let people = (0..<Int(count)).map { hexID(0x100000 + $0) }
            let lines = (0..<Int(lineCount)).map {
                BillMath.Line(id: hexID(0x100000 + Int(count) + $0), position: $0, quantity: 1, totalMinor: total)
            }
            let claims = lines.flatMap { line in
                people.map { BillMath.Claim(lineID: line.id, participantID: $0, parts: unit / count) }
            }
            #expect(unit % count == 0)
            let input = BillMath.Input(billID: hexID(1000 + trial), participants: people, lines: lines, claims: claims,
                                       tip: BillMath.Extra(amountMinor: tip, split: .equal))
            let result = split(input)
            let totals = people.map { result.shares[$0]?.total ?? 0 }
            #expect(totals.max()! - totals.min()! <= 1, "trial \(trial)")
            #expect(result.unclaimed.total == 0)
        }
    }

    @Test func extraPenniesSpreadAcrossBills() {
        let people = ["a1", "a2", "a3"].map(file.id)
        let line = file.id("c1")
        var counts = [Int](repeating: 0, count: 3)
        for bill in 1...1000 {
            let decimal = String(bill)
            let input = BillMath.Input(
                billID: billID(String(repeating: "0", count: 12 - decimal.count) + decimal),
                participants: people,
                lines: [BillMath.Line(id: line, position: 0, quantity: 1, totalMinor: 1000)],
                claims: people.map { BillMath.Claim(lineID: line, participantID: $0, parts: unit / 3) })
            let result = split(input)
            let winners = people.indices.filter { result.shares[people[$0]]?.total == 334 }
            #expect(winners.count == 1)
            for index in winners { counts[index] += 1 }
        }
        #expect(counts == ["a1", "a2", "a3"].map { file.fairness[$0] ?? -1 })
        #expect(counts == [337, 333, 330])
        // Nobody is favoured across bills: every count is within 5σ (≈ 75) of 333.
        #expect(counts.allSatisfy { abs($0 - 333) <= 75 })
    }

    @Test func splitIsIdempotent() {
        for trial in trials {
            let input = generatedBill(trial).input
            #expect(split(input) == split(input), "trial \(trial)")
            let evened = input.applying(BillMath.splitTheRestEvenly(input))
            #expect(BillMath.splitTheRestEvenly(evened) == [], "trial \(trial)")
            #expect(evened.applying(BillMath.splitTheRestEvenly(evened)) == evened)
            #expect(BillMath.problems(evened) == [], "trial \(trial)")
            let result = split(evened)
            #expect(result.unclaimed.total == 0, "trial \(trial)")
            #expect(result.claimed == result.total)
        }
    }

    // MARK: Validation (§2.2)

    @Test func problemsAreReportedInOrder() throws {
        let (a, b, c1, c2) = (file.id("a1"), file.id("a2"), file.id("c1"), file.id("c2"))
        let one = BillMath.Input(billID: b1, participants: [a], lines: [BillMath.Line(id: c1, position: 0, quantity: 1, totalMinor: 1000)],
                                 claims: [BillMath.Claim(lineID: c1, participantID: a, parts: unit)])
        #expect(BillMath.problems(one) == [])

        // Over-claimed lines (in step order: c2 sits first), a discount above the lines, a mismatched total.
        let stale = BillMath.Input(
            billID: b1, participants: [a, b],
            lines: [BillMath.Line(id: c1, position: 1, quantity: 1, totalMinor: 1000),
                    BillMath.Line(id: c2, position: 0, quantity: 2, totalMinor: 500)],
            claims: [BillMath.Claim(lineID: c1, participantID: a, parts: unit), BillMath.Claim(lineID: c1, participantID: b, parts: 1),
                     BillMath.Claim(lineID: c2, participantID: a, parts: 2 * unit + 1)],
            discount: BillMath.Extra(amountMinor: 2000, split: .proRata), receiptTotalMinor: 9999)
        #expect(BillMath.problems(stale) == [.overclaimed(lineID: c2), .overclaimed(lineID: c1), .discountExceedsItems,
                                             .totalMismatch(printed: 9999, computed: 0)])
        let staleSplit = try #require(BillMath.split(stale))
        #expect(staleSplit.unclaimed.lines == [c1: 1000, c2: 500])
        #expect(staleSplit.unclaimed.discount == 1500)
        #expect(staleSplit.total == 0)

        // A printed total that matches, and a discount equal to the lines, are fine.
        var matching = one
        matching.discount = BillMath.Extra(amountMinor: 1000, split: .equal)
        matching.receiptTotalMinor = 0
        #expect(BillMath.problems(matching) == [])

        // Nobody on the bill: everything, an equal tip included, stays unclaimed.
        let nobody = BillMath.Input(billID: b1, participants: [], lines: one.lines, claims: one.claims,
                                    tip: BillMath.Extra(amountMinor: 300, split: .equal))
        #expect(BillMath.problems(nobody) == [.noParticipants])
        let nobodySplit = try #require(BillMath.split(nobody))
        #expect(nobodySplit.unclaimed.total == 1300)
        #expect(nobodySplit.shares.isEmpty)

        // Too large: split refuses.
        let limit = BillMath.maxMinor
        var tooLarge: [BillMath.Input] = []
        for total in [-1, limit + 1] {
            var input = one
            input.lines[0].totalMinor = total
            tooLarge.append(input)
        }
        for quantity: Int64 in [0, BillMath.maxQuantity + 1] {
            var input = one
            input.lines[0].quantity = quantity
            tooLarge.append(input)
        }
        var twoLines = one
        twoLines.lines = [BillMath.Line(id: c1, position: 0, quantity: 1, totalMinor: 600_000_000),
                          BillMath.Line(id: c2, position: 1, quantity: 1, totalMinor: 400_000_001)]
        tooLarge.append(twoLines)
        for amount in [-1, limit + 1] {
            for field in [\BillMath.Input.service, \.tip, \.tax, \.discount] {
                var input = one
                input[keyPath: field] = BillMath.Extra(amountMinor: amount, split: .proRata)
                tooLarge.append(input)
            }
            var input = one
            input.receiptTotalMinor = amount
            tooLarge.append(input)
        }
        for input in tooLarge {
            #expect(BillMath.problems(input).first == .tooLarge)
            #expect(BillMath.split(input) == nil)
            #expect(BillMath.billTotal(input) == nil)
        }
        var bigNobody = nobody
        bigNobody.lines[0].quantity = 1000
        #expect(BillMath.problems(bigNobody) == [.tooLarge, .noParticipants])

        // The bounds themselves are fine: the lines at 1,000,000,000 and 999, the discount and the printed
        // total at 1,000,000,000.
        var largest = one
        largest.lines = [BillMath.Line(id: c1, position: 0, quantity: BillMath.maxQuantity, totalMinor: limit)]
        largest.claims = [BillMath.Claim(lineID: c1, participantID: a, parts: BillMath.maxQuantity * unit)]
        largest.discount = BillMath.Extra(amountMinor: limit, split: .proRata)
        largest.receiptTotalMinor = limit
        #expect(BillMath.problems(largest) == [.totalMismatch(printed: limit, computed: 0)])
        #expect(BillMath.split(largest)?.shares[a]?.total == 0)
        // M8 §2.9: the gross total, Σ lines + service + tip + tax, may be exactly 1,000,000,000 (the
        // discount doesn't count), and one minor unit more of any extra is too large.
        var gross = largest
        gross.lines[0].totalMinor = 400_000_000
        for field in [\BillMath.Input.service, \.tip, \.tax] {
            gross[keyPath: field] = BillMath.Extra(amountMinor: 200_000_000, split: .proRata)
        }
        gross.discount = BillMath.Extra(amountMinor: 400_000_000, split: .proRata)
        gross.receiptTotalMinor = limit - 400_000_000
        #expect(BillMath.problems(gross) == [])
        #expect(BillMath.split(gross)?.shares[a]?.total == limit - 400_000_000)
        for field in [\BillMath.Input.service, \.tip, \.tax] {
            var over = gross
            over[keyPath: field].amountMinor += 1
            #expect(BillMath.problems(over) == [.tooLarge])
            #expect(BillMath.split(over) == nil)
        }
    }

    @Test func storedValuesDecodeSafely() {
        #expect(BillMode(stored: "pay_at_table") == .payAtTable)
        #expect(BillMode(stored: "everyone") == .onePaid)
        #expect(BillMode(stored: nil) == .onePaid)
        #expect(BillSplit(stored: "equal") == .equal)
        #expect(BillSplit(stored: "by_weight") == .proRata)
        #expect(BillStatus(stored: "open") == .open)
        #expect(BillStatus(stored: "settled") == .closed)
        #expect(BillSource(stored: "scan") == .scan)
        #expect(BillSource(stored: "email") == .manual)
        #expect(BillMode.allCases.map(\.rawValue) == ["one_paid", "pay_at_table"])
        #expect(BillSplit.allCases.map(\.rawValue) == ["pro_rata", "equal"])
    }

    // MARK: Claim actions (§2.5)

    @Test func tapCyclesThroughUnits() {
        let (a, b, c1) = (file.id("a1"), file.id("a2"), file.id("c1"))
        for tap in file.taps {
            var claims = [BillMath.Claim(lineID: c1, participantID: a, parts: tap.current)]
            if tap.others > 0 { claims.append(BillMath.Claim(lineID: c1, participantID: b, parts: tap.others)) }
            let input = BillMath.Input(billID: b1, participants: [a, b],
                                       lines: [BillMath.Line(id: c1, position: 0, quantity: tap.quantity, totalMinor: 100)],
                                       claims: claims)
            let available = BillMath.available(for: a, line: c1, in: input)
            #expect(available == tap.quantity * unit - tap.others)
            #expect(BillMath.parts(of: a, line: c1, in: input) == tap.current)
            #expect(BillMath.nextTapParts(current: tap.current, available: available) == tap.next, "\(tap)")
        }
        // VoiceOver's adjustable action steps by whole units and never cycles.
        #expect(BillMath.nextWholeUnitParts(current: 0, available: 3 * unit) == unit)
        #expect(BillMath.nextWholeUnitParts(current: unit / 2, available: 3 * unit) == unit)
        #expect(BillMath.nextWholeUnitParts(current: 3 * unit, available: 3 * unit) == 3 * unit)
        #expect(BillMath.nextWholeUnitParts(current: unit / 2, available: unit / 2) == unit / 2)
        #expect(BillMath.previousWholeUnitParts(current: 2 * unit) == unit)
        #expect(BillMath.previousWholeUnitParts(current: unit + unit / 2) == unit)
        #expect(BillMath.previousWholeUnitParts(current: unit / 2) == 0)
        #expect(BillMath.previousWholeUnitParts(current: 0) == 0)
    }

    @Test func claimPartShareAmongAndSplitTheRest() {
        for part in file.claimParts {
            #expect(BillMath.claimPartParts(part.k, available: part.available) == part.parts, "\(part)")
        }
        #expect(BillMath.claimAllParts(available: 2 * unit) == 2 * unit)
        #expect(BillMath.claimAllParts(available: -1) == 0)
        for action in file.actions {
            let input = file.input(bill: action.bill, participants: action.participants, lines: action.lines,
                                   claims: action.claims)
            let expected = action.expected.map {
                BillMath.Claim(lineID: file.id($0.line ?? action.line ?? ""), participantID: file.id($0.participant), parts: $0.parts)
            }
            switch action.action {
            case "shareAmong":
                let group = (action.group ?? []).map(file.id)
                #expect(BillMath.shareAmong(group, line: file.id(action.line ?? ""), in: input) == expected, "\(action.name)")
                // People outside the group keep their claims, and the group's add up to the pool.
                let after = input.applying(expected)
                for claim in input.claims where !group.contains(claim.participantID) {
                    #expect(BillMath.parts(of: claim.participantID, line: claim.lineID, in: after) == claim.parts)
                }
            default:
                #expect(BillMath.splitTheRestEvenly(input) == expected, "\(action.name)")
            }
        }
        // Someone who isn't on the bill, or an empty group, gets nothing.
        let input = file.input(bill: "b1", participants: ["a1"], lines: file.actions[0].lines, claims: [])
        #expect(BillMath.shareAmong([file.id("a9")], line: file.id("c1"), in: input) == [])
        #expect(BillMath.shareAmong([], line: file.id("c1"), in: input) == [])
        #expect(BillMath.splitTheRestEvenly(BillMath.Input(billID: b1, participants: [], lines: input.lines, claims: [])) == [])
    }

    // MARK: "I didn't have any" (M9d §2.3)

    @Test func splitTheRestSkipsPeopleWhoHadNone() throws {
        let (a, b, c, d) = (file.id("a1"), file.id("a2"), file.id("a3"), file.id("a4"))
        let (first, second) = (file.id("c1"), file.id("c2"))

        // V16: C had none of c1, so B and A share it (rank order D, B, C, A); everyone shares c2.
        let v16 = BillMath.Input(
            billID: b1, participants: [a, b, c],
            lines: [BillMath.Line(id: first, position: 0, quantity: 1, totalMinor: 900),
                    BillMath.Line(id: second, position: 1, quantity: 2, totalMinor: 1000)],
            claims: [], hadNone: [mark(first, c)])
        let changes = BillMath.splitTheRestEvenly(v16)
        #expect(changes == [claim(first, b, 360_360), claim(first, a, 360_360),
                            claim(second, b, 480_480), claim(second, c, 480_480), claim(second, a, 480_480)])
        let result = try #require(BillMath.split(v16.applying(changes)))
        #expect([a, b, c].map { result.shares[$0]?.total } == [783, 784, 333])
        #expect(result.unclaimed.total == 0)
        #expect(result.shares[c]?.lines[first] == nil, "C pays nothing of the line C didn't have")
        // Without the mark, C shares c1 as in M7.
        var unmarked = v16
        unmarked.hadNone = []
        #expect(BillMath.splitTheRestEvenly(unmarked).filter { $0.lineID == first }.map(\.participantID) == [b, c, a])

        // V19: D had none of the wine; the pro-rata service follows what each person had.
        let v19 = BillMath.Input(
            billID: b1, participants: [a, b, c, d],
            lines: [BillMath.Line(id: first, position: 0, quantity: 1, totalMinor: 3000),
                    BillMath.Line(id: second, position: 1, quantity: 1, totalMinor: 1200)],
            claims: [claim(second, d, unit)], service: BillMath.Extra(amountMinor: 525, split: .proRata),
            hadNone: [mark(first, d)])
        let wine = BillMath.splitTheRestEvenly(v19)
        #expect(wine == [claim(first, b, 240_240), claim(first, c, 240_240), claim(first, a, 240_240)])
        let after = try #require(BillMath.split(v19.applying(wine)))
        #expect([a, b, c, d].map { after.shares[$0]?.total } == [1125, 1125, 1125, 1350])
        #expect([a, b, c, d].map { after.shares[$0]?.service } == [125, 125, 125, 150])
        #expect(after.unclaimed.total == 0)
        // Marks never move money by themselves: the split is the same with or without them.
        var plain = v19
        plain.hadNone = []
        #expect(BillMath.split(v19) == BillMath.split(plain))

        // The leftover parts go one each to the takers in rank order (D, C, A once B is left out).
        let leftover = BillMath.Input(
            billID: b1, participants: [a, b, c, d],
            lines: [BillMath.Line(id: first, position: 0, quantity: 1, totalMinor: 1000)],
            claims: [claim(first, d, 1)], hadNone: [mark(first, b)])
        let shared = BillMath.splitTheRestEvenly(leftover)
        #expect(shared == [claim(first, d, 240_241), claim(first, c, 240_240), claim(first, a, 240_239)])
        let evened = try #require(BillMath.split(leftover.applying(shared)))
        #expect([a, b, c, d].map { evened.shares[$0]?.total ?? 0 } == [333, 0, 333, 334])
    }

    @Test func splitTheRestLeavesLinesNobodyHad() throws {
        let (a, b) = (file.id("a1"), file.id("a2"))
        let (first, second) = (file.id("c1"), file.id("c2"))
        // V17: A and B both had none of c1, so it stays unclaimed; c2 is shared.
        let v17 = BillMath.Input(
            billID: b1, participants: [a, b],
            lines: [BillMath.Line(id: first, position: 0, quantity: 1, totalMinor: 600),
                    BillMath.Line(id: second, position: 1, quantity: 1, totalMinor: 300)],
            claims: [], hadNone: [mark(first, a), mark(first, b)])
        let changes = BillMath.splitTheRestEvenly(v17)
        #expect(changes == [claim(second, b, 360_360), claim(second, a, 360_360)])
        let after = v17.applying(changes)
        let result = try #require(BillMath.split(after))
        #expect([a, b].map { result.shares[$0]?.total } == [150, 150])
        #expect(result.unclaimed.total == 600)
        #expect(result.unclaimed.lines == [first: 600])
        // Twice: nothing changes, and the marks still count.
        #expect(BillMath.splitTheRestEvenly(after) == [])
        #expect(after.applying(BillMath.splitTheRestEvenly(after)) == after)
        #expect(BillMath.countedHadNone(after) == [first: [a, b]])
        // One person who didn't mark it is enough to take the whole line.
        var one = v17
        one.hadNone = [mark(first, a)]
        #expect(BillMath.splitTheRestEvenly(one).filter { $0.lineID == first } == [claim(first, b, unit)])
    }

    @Test func aClaimVoidsAStaleHadNoneMark() throws {
        let (a, b, c) = (file.id("a1"), file.id("a2"), file.id("a3"))
        let line = file.id("c1")
        // V18: A holds a unit of c1 and a mark on it (an older app's claim); the claim wins, so A still shares the rest.
        let v18 = BillMath.Input(
            billID: b1, participants: [a, b, c],
            lines: [BillMath.Line(id: line, position: 0, quantity: 2, totalMinor: 1000)],
            claims: [claim(line, a, unit)], hadNone: [mark(line, a)])
        #expect(BillMath.countedHadNone(v18) == [:])
        let changes = BillMath.splitTheRestEvenly(v18)
        #expect(changes == [claim(line, b, 240_240), claim(line, c, 240_240), claim(line, a, 960_960)])
        let result = try #require(BillMath.split(v18.applying(changes)))
        #expect([a, b, c].map { result.shares[$0]?.total } == [666, 167, 167])

        // A claim clears the pair's mark, as the server's trigger does; an unclaim, or someone else's claim, doesn't.
        let marked = BillMath.Input(billID: b1, participants: [a, b, c], lines: v18.lines, claims: [],
                                    hadNone: [mark(line, b)])
        #expect(BillMath.countedHadNone(marked) == [line: [b]])
        #expect(marked.applying([claim(line, b, unit)]).hadNone == [])
        #expect(marked.applying([claim(line, b, unit), claim(line, b, 0)]).hadNone == [], "Unclaiming later doesn't bring it back")
        #expect(marked.applying([claim(line, b, 0)]).hadNone == [mark(line, b)])
        #expect(marked.applying([claim(line, c, unit)]).hadNone == [mark(line, b)])

        // A snapshot's marks reach the maths; a new snapshot has none, and no receipt.
        var bill = BillSnapshot(id: b1)
        #expect(bill.hadNone.isEmpty && bill.receiptID == nil && bill.input.hadNone.isEmpty)
        bill.lines = [BillSnapshot.Line(id: line, name: "Wine", quantity: 2, unitPriceMinor: nil, totalMinor: 1000, position: 0)]
        bill.participants = [a, b, c].enumerated().map {
            BillSnapshot.Participant(id: $1, kind: .guest, name: "P\($0)", position: $0)
        }
        bill.hadNone = [mark(line, b)]
        #expect(bill.input.hadNone == [mark(line, b)])
        #expect(BillMath.splitTheRestEvenly(bill.input) == BillMath.splitTheRestEvenly(marked))
    }

    @Test func marksCountOnlyForPeopleAndLinesOnTheBill() {
        let (a, b, stranger) = (file.id("a1"), file.id("a2"), file.id("a9"))
        let (line, gone) = (file.id("c1"), file.id("c9"))
        let input = BillMath.Input(
            billID: b1, participants: [a, b],
            lines: [BillMath.Line(id: line, position: 0, quantity: 1, totalMinor: 1000)],
            claims: [], hadNone: [mark(line, stranger), mark(gone, a)])
        #expect(BillMath.countedHadNone(input) == [:])
        var plain = input
        plain.hadNone = []
        #expect(BillMath.splitTheRestEvenly(input) == BillMath.splitTheRestEvenly(plain))
        #expect(BillMath.countedHadNone(plain) == [:])
        // A fully claimed (or over-claimed) line gives nothing, marks or not.
        var full = input
        full.claims = [claim(line, a, unit)]
        full.hadNone = [mark(line, b)]
        #expect(BillMath.splitTheRestEvenly(full) == [])
        full.claims = [claim(line, a, unit), claim(line, b, 1)]
        #expect(BillMath.splitTheRestEvenly(full) == [])
    }

    @Test func sharedVectorsSplitTheRest() throws {
        #expect(file.splitRest.map(\.name) == ["V16", "V17", "V18", "V19"])
        for vector in file.splitRest {
            var input = file.input(bill: vector.bill, participants: vector.participants, lines: vector.lines,
                                   claims: vector.claims, extras: vector.extras)
            input.hadNone = Set(vector.hadNone.map { mark(file.id($0.line), file.id($0.participant)) })
            let changes = BillMath.splitTheRestEvenly(input)
            #expect(changes == vector.expected.claims.map {
                claim(file.id($0.line ?? ""), file.id($0.participant), $0.parts)
            }, "\(vector.name)")
            let after = input.applying(changes)
            #expect(BillMath.splitTheRestEvenly(after) == [], "\(vector.name)")
            #expect(BillMath.problems(after) == [], "\(vector.name)")
            let result = try #require(BillMath.split(after), "\(vector.name)")
            #expect(Set(vector.expected.totals.keys) == Set(vector.participants + ["unclaimed"]), "\(vector.name)")
            for (bucket, total) in vector.expected.totals {
                let actual = bucket == "unclaimed" ? result.unclaimed.total : result.shares[file.id(bucket)]?.total
                #expect(actual == total, "\(vector.name) \(bucket)")
            }
            #expect(buckets(result, after).reduce(0) { $0 + $1.total } == BillMath.billTotal(after), "\(vector.name)")
        }
    }

    @Test func splitTheRestSkipsOnlyCountedMarksOnGeneratedBills() {
        for trial in trials {
            var (input, rng) = generatedBill(trial)
            // About a third of the pairs marked, claimed or not, and one mark by someone who isn't on the bill.
            var marks: Set<BillMath.LinePerson> = [mark(input.lines[0].id, hexID(0xFFFFFF))]
            for line in input.lines {
                for person in input.participants where rng.r(3) == 0 { marks.insert(mark(line.id, person)) }
            }
            input.hadNone = marks
            let counted = BillMath.countedHadNone(input)
            func isCounted(_ line: UUID, _ person: UUID) -> Bool { counted[line]?.contains(person) ?? false }
            for marked in marks {
                let onBill = input.participants.contains(marked.participantID)
                let unclaimed = BillMath.parts(of: marked.participantID, line: marked.lineID, in: input) == 0
                #expect(isCounted(marked.lineID, marked.participantID) == (onBill && unclaimed), "trial \(trial)")
            }
            #expect(counted.values.reduce(0) { $0 + $1.count } <= marks.count)

            let changes = BillMath.splitTheRestEvenly(input)
            for change in changes {
                #expect(!isCounted(change.lineID, change.participantID), "trial \(trial)")
                #expect(change.parts > BillMath.parts(of: change.participantID, line: change.lineID, in: input), "trial \(trial)")
            }
            let after = input.applying(changes)
            for line in input.lines {
                let takers = input.participants.filter { !isCounted(line.id, $0) }
                let held = input.participants.map { BillMath.parts(of: $0, line: line.id, in: after) }
                if takers.isEmpty {
                    #expect(held == input.participants.map { BillMath.parts(of: $0, line: line.id, in: input) }, "trial \(trial)")
                } else {
                    #expect(held.reduce(0, +) == line.quantity * unit, "trial \(trial)")
                }
            }
            // Running it twice changes nothing, and the result is a valid, exact split.
            #expect(BillMath.splitTheRestEvenly(after) == [], "trial \(trial)")
            #expect(after.applying(BillMath.splitTheRestEvenly(after)) == after, "trial \(trial)")
            #expect(BillMath.problems(after) == [], "trial \(trial)")
            let result = split(after)
            #expect(buckets(result, after).reduce(0) { $0 + $1.total } == BillMath.billTotal(after), "trial \(trial)")
            for lineID in result.unclaimed.lines.keys {
                #expect(input.participants.allSatisfy { isCounted(lineID, $0) }, "trial \(trial)")
            }
            // Marks never move money; with none counted, it's M7's Split the Rest Evenly.
            var plain = input
            plain.hadNone = []
            #expect(split(input) == split(plain), "trial \(trial)")
            if counted.isEmpty { #expect(changes == BillMath.splitTheRestEvenly(plain), "trial \(trial)") }
        }
    }

    // MARK: Grocery splits (M9d §1.5)

    @Test func prefilledClaimsGoLineByLineInRankOrder() {
        let (a, b, c, stranger) = (file.id("a1"), file.id("a2"), file.id("a3"), file.id("a9"))
        let (first, second, third, gone) = (file.id("c1"), file.id("c2"), file.id("c3"), file.id("c9"))
        let input = BillMath.Input(
            billID: b1, participants: [a, b, c],
            lines: [BillMath.Line(id: third, position: 2, quantity: 1, totalMinor: 100),
                    BillMath.Line(id: second, position: 1, quantity: 3, totalMinor: 300),
                    BillMath.Line(id: first, position: 0, quantity: 2, totalMinor: 250)],
            claims: [])
        let claims = BillMath.prefilledClaims(
            [third: [a, b, c], first: [b], second: [a, c, a, stranger], gone: [a]], in: input)
        // Lines in step order (c1, c2, c3); each group shares all of its line evenly, in rank order (B, C, A).
        #expect(claims == [claim(first, b, 2 * unit),
                           claim(second, c, 3 * unit / 2), claim(second, a, 3 * unit / 2),
                           claim(third, b, 240_240), claim(third, c, 240_240), claim(third, a, 240_240)])
        #expect(BillMath.prefilledClaims([:], in: input) == [])
        #expect(BillMath.prefilledClaims([first: []], in: input) == [])
        #expect(BillMath.problems(input.applying(claims)) == [])
    }

    @Test func draftsKeepTheirReceiptAndClaimantsWhenBounded() {
        let receipt = UUID()
        var draft = BillDraft(currency: "gbp", source: .scan)
        #expect(draft.receiptID == nil && BillDraft.Line().claimants.isEmpty)
        draft.receiptID = receipt
        draft.lines = [
            BillDraft.Line(name: " Milk ", totalMinor: 250, claimants: [.member(userID: "u2"), .me]),
            BillDraft.Line(name: "   ", totalMinor: 99, claimants: [.guest(name: "Tom")]),
            BillDraft.Line(name: "Bread", totalMinor: 145),
        ]
        let bounded = draft.bounded()
        #expect(bounded.receiptID == receipt)
        #expect(bounded.currency == "GBP")
        #expect(bounded.lines.map(\.id) == [draft.lines[0].id, draft.lines[2].id], "A line without a name goes")
        #expect(bounded.lines.map(\.claimants) == [[.member(userID: "u2"), .me], []])
        #expect(bounded.bounded() == bounded)
        // Past 300 lines, the extra lines go with their claimants.
        draft.lines = (0...ServerBounds.billMaxLines).map {
            BillDraft.Line(name: "Line \($0)", totalMinor: 1, claimants: [.guest(name: "G\($0)")])
        }
        let capped = draft.bounded()
        #expect(capped.lines.count == ServerBounds.billMaxLines)
        #expect(capped.lines.last?.claimants == [.guest(name: "G\(ServerBounds.billMaxLines - 1)")])
    }

    // MARK: Derived values (§2.4, §2.6)

    @Test func cashSuggestionsRoundUpPerCurrency() throws {
        for step in file.cashSteps {
            #expect(MinorUnits.exponent(step.code) == step.exponent, "\(step.code)")
            #expect(BillMath.cashStep(code: step.code, exponent: step.exponent) == step.step, "\(step.code)")
        }
        for cash in file.cash {
            let step = BillMath.cashStep(code: cash.code, exponent: MinorUnits.exponent(cash.code))
            #expect(BillMath.cash(cash.amount, step: step) == cash.cash, "\(cash)")
            #expect(BillMath.cashSuggestion(cash.amount, step: step) == (cash.suggested ? cash.cash : nil), "\(cash)")
        }
        let vector = try #require(file.vectors.first { $0.name == file.cashOver.vector })
        let result = try #require(BillMath.split(file.input(vector)))
        let step = BillMath.cashStep(code: file.cashOver.code, exponent: MinorUnits.exponent(file.cashOver.code))
        #expect(BillMath.cashOver(result, step: step) == file.cashOver.over)
        #expect(MinorUnits.text(file.cashOver.over, code: "GBP", locale: Locale(identifier: "en_GB")) == "£0.87")
        // Progress, and what the others owe a payer.
        #expect(result.claimedFraction == 1)
        #expect(result.owed(to: file.id("a1")) == 1238 + 1069)
        let unclaimed = try #require(file.vectors.first { $0.name == "V6" })
        let partial = try #require(BillMath.split(file.input(unclaimed)))
        #expect(partial.claimed == 619)
        #expect(abs(partial.claimedFraction - 619.0 / 2363.0) < 1e-12)
        #expect(BillMath.Result(shares: [:], unclaimed: BillMath.Share(), total: 0).claimedFraction == 1)
    }

    @Test func unitsShowAsFractions() {
        for vector in file.units {
            #expect(BillText.units(vector.parts, locale: Locale(identifier: vector.locale)) == vector.text, "\(vector)")
        }
        #expect(BillText.units(-5, locale: Locale(identifier: "en_GB")) == "0")
    }

    @Test func minorUnitsParseLocaleInput() {
        let gb = Locale(identifier: "en_GB"), de = Locale(identifier: "de_DE"), fr = Locale(identifier: "fr_FR")
        #expect(MinorUnits.parse("12.50", code: "GBP", locale: gb) == 1250)
        #expect(MinorUnits.parse("12,50", code: "EUR", locale: de) == 1250)
        #expect(MinorUnits.parse("1,500", code: "JPY", locale: gb) == 1500)
        #expect(MinorUnits.parse("abc", code: "GBP", locale: gb) == nil)
        // Whole amounts, short or long decimals (half up), grouping in threes, a space-grouping locale.
        #expect(MinorUnits.parse(" 12 ", code: "GBP", locale: gb) == 1200)
        #expect(MinorUnits.parse("12.5", code: "GBP", locale: gb) == 1250)
        #expect(MinorUnits.parse(".5", code: "GBP", locale: gb) == 50)
        #expect(MinorUnits.parse("12.555", code: "GBP", locale: gb) == 1256)
        #expect(MinorUnits.parse("12.554", code: "GBP", locale: gb) == 1255)
        #expect(MinorUnits.parse("1.5", code: "JPY", locale: gb) == 2)
        #expect(MinorUnits.parse("1.2345", code: "KWD", locale: gb) == 1235)
        #expect(MinorUnits.parse("1,234.56", code: "GBP", locale: gb) == 123_456)
        #expect(MinorUnits.parse("1.234,56", code: "EUR", locale: de) == 123_456)
        #expect(MinorUnits.parse("12.50", code: "EUR", locale: fr) == 1250)
        #expect(MinorUnits.parse("1 500,25", code: "EUR", locale: fr) == 150_025)
        #expect(MinorUnits.parse("0", code: "GBP", locale: gb) == 0)
        // Clamped to 1,000,000,000, as the editor clamps.
        #expect(MinorUnits.parse("2000000000", code: "JPY", locale: gb) == BillMath.maxMinor)
        #expect(MinorUnits.parse("99999999999999999999999.99", code: "GBP", locale: gb) == BillMath.maxMinor)
        // Ambiguous or not an amount.
        for (text, locale) in [("", gb), (".", gb), ("-5", gb), ("+5", gb), ("1.2.3", gb), ("12,5", gb), ("1,50", gb),
                               ("12.50", de), ("£12", gb), ("1e3", gb), ("12,50,", de), ("١٢", gb)] {
            #expect(MinorUnits.parse(text, code: "GBP", locale: locale) == nil, "\(text)")
        }
    }
}
