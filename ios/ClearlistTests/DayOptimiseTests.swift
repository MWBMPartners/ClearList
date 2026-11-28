//
//  DayOptimiseTests.swift
//  ClearlistTests
//
//  Optimise my day (holiday plan M9 item 5, docs/plans/designs/M9a-now-next-map-optimise.md §4, §5.3): the shared
//  vectors in OptimiseVectors.json, which Android's DayOptimiseTest reads too, and the property tests over generated
//  days, 200 seeds of 2…8 movable plans and 50 of 9…16. The generator is the same LCG on both platforms, so both
//  build the same days; the file pins check values of them.
//

import Foundation
import Testing
@testable import Clearlist

// MARK: - The shared vectors

/// OptimiseVectors.json, as decoded (unknown keys, like "about", are ignored).
private struct OptimiseVectors: Decodable {
    struct Plan: Decodable { let id: String; let place: Bool; let start: Int?; let checked: Bool; let crossedOut: Bool }
    struct Estimate: Decodable {
        let name: String
        let from: [Double], to: [Double]
        let meters: Int, walk: Int, drive: Int, transit: Int
    }
    struct Needed: Decodable { let name: String; let plans: [Plan]; let pairs: [String] }
    struct Solve: Decodable {
        let name: String
        let plans: [Plan]
        let matrix: [String: Int]
        let order: [String]
        let assignment: [Int]
        let before: Int, after: Int, saved: Int
        let worthApplying: Bool
        let method: String
    }
    struct FetchPlan: Decodable {
        struct Plan: Decodable { let id: String; let point: [Double]?; let start: Int?; let checked: Bool; let crossedOut: Bool }
        struct Batch: Decodable { let origin: String; let to: [String] }
        let name: String
        let plans: [Plan]
        let cached: [String]
        let maxCalls: Int?, maxDestinations: Int?
        let send: [Batch], estimate: [Batch]
    }
    struct LCG: Decodable { let seed: UInt32; let values: [UInt32] }
    struct Generated: Decodable {
        let minK: Int, maxK: Int, seed: UInt32, k: Int
        let plans: [String]
        let before: Int, after: Int
        let order: [String]
        let method: String
    }
    struct SortOrders: Decodable { let name: String; let order: [String]; let current: [String: Int]; let expect: [String: Int] }

    let estimate: [Estimate]
    let halves: [[Double]]
    let needed: [Needed]
    let solve: [Solve]
    let fetchPlan: [FetchPlan]
    let lcg: LCG
    let generated: [Generated]
    let sortOrders: [SortOrders]

    static let shared: OptimiseVectors = {
        // A folder-synced test file, so it's in the test bundle; else read it beside this source.
        let url = Bundle(for: OptimiseVectorsBundleToken.self).url(forResource: "OptimiseVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("OptimiseVectors.json")
        do {
            return try JSONDecoder().decode(OptimiseVectors.self, from: Data(contentsOf: url))
        } catch {
            fatalError("OptimiseVectors.json: \(error)")
        }
    }()
}

private final class OptimiseVectorsBundleToken {}

/// Where every plan with `"place": true` stands; the vectors give the times explicitly.
private let home = TravelPoint(lat: 51.5, lng: -0.1)

private func plan(_ id: String, place: Bool = true, start: Int? = nil, checked: Bool = false, crossedOut: Bool = false) -> OptimisePlan {
    OptimisePlan(id: id, point: place ? home : nil, start: start, end: nil, checked: checked, crossedOut: crossedOut, mode: .walk)
}

private func plans(_ rows: [OptimiseVectors.Plan]) -> [OptimisePlan] {
    rows.map { plan($0.id, place: $0.place, start: $0.start, checked: $0.checked, crossedOut: $0.crossedOut) }
}

private func key(_ pair: OptimisePair) -> String { "\(pair.from)>\(pair.to)" }

private func pair(_ key: String) -> OptimisePair {
    let parts = key.split(separator: ">", omittingEmptySubsequences: false).map(String.init)
    return OptimisePair(from: parts[0], to: parts[1])
}

private func matrix(_ rows: [String: Int]) -> [OptimisePair: Int] {
    Dictionary(uniqueKeysWithValues: rows.map { (pair($0.key), $0.value) })
}

// MARK: - The generator (§4.7)

/// The property tests' generator, written identically in Android's DayOptimiseTest:
/// state = state × 1664525 + 1013904223 mod 2³².
private struct LCG {
    var state: UInt32

    mutating func next() -> UInt32 {
        state = state &* 1_664_525 &+ 1_013_904_223
        return state
    }
}

private struct Instance: Sendable {
    var k: Int
    var plans: [OptimisePlan]
    var matrix: [OptimisePair: Int]
}

/// k = minK + rnd() % (maxK − minK + 1); F0 (timed) on an odd draw; m0…m(k−1); F1 (timed) on an odd draw; x (no
/// place) on an odd draw, at rnd() % (count + 1); then each needed pair, in order, 60 + rnd() % 3541 seconds.
private func instance(minK: Int, maxK: Int, seed: UInt32) -> Instance {
    var rnd = LCG(state: seed)
    let k = minK + Int(rnd.next() % UInt32(maxK - minK + 1))
    var day: [OptimisePlan] = []
    if rnd.next() % 2 == 1 { day.append(plan("F0", start: 1000)) }
    for index in 0..<k { day.append(plan("m\(index)")) }
    if rnd.next() % 2 == 1 { day.append(plan("F1", start: 2000)) }
    if rnd.next() % 2 == 1 { day.insert(plan("x", place: false), at: Int(rnd.next() % UInt32(day.count + 1))) }
    var times: [OptimisePair: Int] = [:]
    for pair in DayOptimise.neededPairs(day) { times[pair] = 60 + Int(rnd.next() % 3541) }
    return Instance(k: k, plans: day, matrix: times)
}

private struct Solved: Sendable {
    var seed: UInt32
    var instance: Instance
    var result: DayOptimise.Result
}

private enum Generated {
    static let small: [Solved] = (1...200).map { solved(minK: 2, maxK: 8, seed: $0) }
    static let large: [Solved] = (1...50).map { solved(minK: 9, maxK: 16, seed: $0) }
    static var all: [Solved] { small + large }

    static func solved(minK: Int, maxK: Int, seed: UInt32) -> Solved {
        let day = instance(minK: minK, maxK: maxK, seed: seed)
        return Solved(seed: seed, instance: day, result: DayOptimise.solve(day.plans, matrix: day.matrix))
    }
}

/// The cost and the brute-force search written again from the definition (§4.1, §4.2), not from the optimiser: the
/// day arranged, its waypoints kept, each leg with a movable end added; every permutation in lexicographic order.
private struct Independent {
    let plans: [OptimisePlan]
    let movable: [Int]
    let isMovable: [Bool]
    let isWaypoint: [Bool]
    let seconds: [[Int]]

    init(_ plans: [OptimisePlan], _ matrix: [OptimisePair: Int]) {
        self.plans = plans
        let isMovable = plans.map { $0.start == nil && $0.point != nil && !$0.checked && !$0.crossedOut }
        self.isMovable = isMovable
        isWaypoint = plans.map { $0.point != nil && !$0.crossedOut }
        movable = plans.indices.filter { isMovable[$0] }
        var seconds: [[Int]] = []
        for a in plans {
            var row: [Int] = []
            for b in plans { row.append(matrix[OptimisePair(from: a.id, to: b.id)] ?? -1_000_000) }
            seconds.append(row)
        }
        self.seconds = seconds
    }

    func cost(_ assignment: [Int]) -> Int {
        var day = Array(plans.indices)
        for (slot, index) in movable.enumerated() { day[index] = movable[assignment[slot]] }
        var total = 0, previous = -1
        for plan in day where isWaypoint[plan] {
            if previous >= 0 && (isMovable[previous] || isMovable[plan]) { total += seconds[previous][plan] }
            previous = plan
        }
        return total
    }

    /// The cheapest assignment, the lexicographically smallest among equals: the first found, as each position takes
    /// the smallest unused value first.
    func search() -> (cost: Int, assignment: [Int]) {
        let k = movable.count
        var prefix = [Int](repeating: 0, count: k), used = [Bool](repeating: false, count: k)
        var best = (cost: Int.max, assignment: [Int]())
        func walk(_ depth: Int) {
            if depth == k {
                let total = cost(prefix)
                if total < best.cost { best = (total, prefix) }
                return
            }
            for next in 0..<k where !used[next] {
                used[next] = true
                prefix[depth] = next
                walk(depth + 1)
                used[next] = false
            }
        }
        walk(0)
        return best
    }
}

// MARK: - Vectors

@Suite struct DayOptimiseTests {
    private let file = OptimiseVectors.shared

    @Test func estimatesFollowTheVectors() {
        #expect(file.estimate.count == 5)
        for row in file.estimate {
            let from = TravelPoint(lat: row.from[0], lng: row.from[1]), to = TravelPoint(lat: row.to[0], lng: row.to[1])
            let meters = TravelEstimate.meters(from: from, to: to)
            #expect(meters == row.meters, "\(row.name)")
            #expect(TravelEstimate.seconds(meters: meters, mode: .walk) == row.walk, "\(row.name)")
            #expect(TravelEstimate.seconds(meters: meters, mode: .drive) == row.drive, "\(row.name)")
            #expect(TravelEstimate.seconds(meters: meters, mode: .transit) == row.transit, "\(row.name)")
            #expect(TravelEstimate.seconds(from: from, to: to, mode: .drive) == row.drive, "\(row.name)")
        }
        #expect(!file.halves.isEmpty)
        for row in file.halves { #expect(TravelEstimate.wholeMeters(row[0]) == Int(row[1]), "\(row[0])") }
    }

    @Test func neededPairsFollowTheVectors() {
        #expect(file.needed.count == 6)
        for row in file.needed {
            #expect(DayOptimise.neededPairs(plans(row.plans)).map(key) == row.pairs, "\(row.name)")
        }
    }

    @Test func solveFollowsTheVectors() {
        #expect(file.solve.count == 14)
        for row in file.solve {
            let day = plans(row.plans)
            #expect(DayOptimise.neededPairs(day).map(key).sorted() == row.matrix.keys.sorted(), "\(row.name): the matrix is the needed pairs")
            let result = DayOptimise.solve(day, matrix: matrix(row.matrix))
            #expect(result.order == row.order, "\(row.name)")
            #expect(result.assignment == row.assignment, "\(row.name)")
            #expect(result.before == row.before, "\(row.name)")
            #expect(result.after == row.after, "\(row.name)")
            #expect(result.saved == row.saved, "\(row.name)")
            #expect(result.method.rawValue == row.method, "\(row.name)")
            #expect(DayOptimise.isWorthApplying(result) == row.worthApplying, "\(row.name)")
            #expect(DayOptimise.cost(day, assignment: result.assignment, matrix: matrix(row.matrix)) == row.after, "\(row.name)")
        }
    }

    @Test func fetchPlanFollowsTheVectors() {
        #expect(file.fetchPlan.count == 3)
        for row in file.fetchPlan {
            let day = row.plans.map {
                OptimisePlan(id: $0.id, point: $0.point.map { TravelPoint(lat: $0[0], lng: $0[1]) }, start: $0.start, end: nil,
                             checked: $0.checked, crossedOut: $0.crossedOut, mode: .walk)
            }
            let cached = Set(row.cached)
            let missing = DayOptimise.neededPairs(day).filter { !cached.contains(key($0)) }
            // Rows without limits use the defaults, so the constants are checked too.
            let batches = if let maxCalls = row.maxCalls, let maxDestinations = row.maxDestinations {
                MatrixPlan.batches(day, missing: missing, maxCalls: maxCalls, maxDestinations: maxDestinations)
            } else {
                MatrixPlan.batches(day, missing: missing)
            }
            #expect(batches.send == row.send.map { MatrixPlan.Batch(origin: $0.origin, to: $0.to) }, "\(row.name)")
            #expect(batches.estimate == row.estimate.map { MatrixPlan.Batch(origin: $0.origin, to: $0.to) }, "\(row.name)")
            // The order of the missing pairs doesn't matter, nor does a pair given twice.
            let shuffled = MatrixPlan.batches(day, missing: Array((missing + missing).reversed()),
                                              maxCalls: row.maxCalls ?? MatrixPlan.maxCalls,
                                              maxDestinations: row.maxDestinations ?? MatrixPlan.maxDestinations)
            #expect(shuffled.send == batches.send && shuffled.estimate == batches.estimate, "\(row.name)")
        }
    }

    @Test func lcgFollowsTheVectors() {
        var rnd = LCG(state: file.lcg.seed)
        #expect(file.lcg.values.map { _ in rnd.next() } == file.lcg.values)
    }

    @Test func generatedInstancesMatchTheCheckValues() {
        #expect(file.generated.count == 8)
        for row in file.generated {
            let day = instance(minK: row.minK, maxK: row.maxK, seed: row.seed)
            #expect(day.k == row.k, "seed \(row.seed)")
            #expect(day.plans.map(\.id) == row.plans, "seed \(row.seed)")
            let result = DayOptimise.solve(day.plans, matrix: day.matrix)
            #expect(result.before == row.before, "seed \(row.seed)")
            #expect(result.after == row.after, "seed \(row.seed)")
            #expect(result.order == row.order, "seed \(row.seed)")
            #expect(result.method.rawValue == row.method, "seed \(row.seed)")
        }
    }

    @Test func sortOrdersFollowTheVectors() {
        #expect(file.sortOrders.count == 4)
        for row in file.sortOrders {
            #expect(DayOptimise.sortOrders(order: row.order, current: row.current) == row.expect, "\(row.name)")
        }
    }

    // MARK: Rules

    @Test func eligibleNeedsTwoToTwentyMovablePlans() {
        let fixed = [plan("timed", start: 1000), plan("done", checked: true), plan("crossed", crossedOut: true), plan("placeless", place: false)]
        func day(_ movable: Int) -> [OptimisePlan] { fixed + (0..<movable).map { plan("m\($0)") } }
        #expect(!DayOptimise.isEligible(day(1)))
        #expect(DayOptimise.isEligible(day(2)))
        #expect(DayOptimise.isEligible(day(20)))
        #expect(!DayOptimise.isEligible(day(21)))
        #expect(fixed.allSatisfy { !DayOptimise.isMovable($0) })
        #expect(DayOptimise.isWaypoint(plan("done", checked: true)) && DayOptimise.isWaypoint(plan("timed", start: 1000)))
        #expect(!DayOptimise.isWaypoint(plan("crossed", crossedOut: true)) && !DayOptimise.isWaypoint(plan("placeless", place: false)))
    }

    @Test func costCountsOnlyLegsWithAMovableEnd() {
        // A → B is the same in every order, so it isn't counted, even when the matrix has it.
        let day = [plan("A", start: 1000), plan("B", start: 2000), plan("u1"), plan("u2")]
        let times = matrix(["A>B": 5000, "B>u1": 100, "B>u2": 200, "u1>u2": 30, "u2>u1": 40])
        #expect(DayOptimise.cost(day, assignment: [0, 1], matrix: times) == 130)
        #expect(DayOptimise.cost(day, assignment: [1, 0], matrix: times) == 240)
        let result = DayOptimise.solve(day, matrix: times)
        #expect(result.before == 130 && result.after == 130 && result.order == ["A", "B", "u1", "u2"])
    }

    @Test func legsAreWhatTheCostAddsUp() {
        for row in file.solve {
            let day = plans(row.plans), times = matrix(row.matrix), needed = Set(DayOptimise.neededPairs(day))
            let k = day.filter(DayOptimise.isMovable).count
            #expect(row.assignment.count == k, "\(row.name)")
            guard row.assignment.count == k else { continue }
            for (assignment, total) in [(Array(0..<k), row.before), (row.assignment, row.after)] {
                let legs = DayOptimise.legs(day, assignment: assignment)
                #expect(legs.allSatisfy { needed.contains($0) }, "\(row.name)")
                var sum = 0
                for leg in legs { sum += times[leg] ?? 0 }
                #expect(sum == total, "\(row.name)")
            }
        }
        // A → B is left out; a placeless plan is walked past.
        let day = [plan("A", start: 1000), plan("B", start: 2000), plan("u1"), plan("x", place: false), plan("u2")]
        #expect(DayOptimise.legs(day, assignment: [1, 0]).map(key) == ["B>u2", "u2>u1"])
    }

    @Test func aMatrixMissingAPairKeepsTheCurrentOrder() {
        // Without A > u2 the swap would look free; the optimiser keeps the order instead.
        let day = [plan("A", start: 1000), plan("u1"), plan("u2"), plan("B", start: 2000)]
        let times = matrix(["A>u1": 900, "u1>u2": 600, "u2>u1": 600, "u1>B": 300, "u2>B": 900])
        let result = DayOptimise.solve(day, matrix: times)
        #expect(result.order == ["A", "u1", "u2", "B"] && result.assignment == [0, 1] && result.saved == 0)
    }

    // MARK: Properties (§5.3)

    @Test func resultIsAPermutationOfTheMovablePlans() {
        for solved in Generated.all {
            let day = solved.instance.plans, result = solved.result
            let movable = day.indices.filter { DayOptimise.isMovable(day[$0]) }
            #expect(movable.count == solved.instance.k)
            #expect(result.assignment.sorted() == Array(0..<solved.instance.k), "seed \(solved.seed)")
            #expect(result.order.sorted() == day.map(\.id).sorted(), "seed \(solved.seed)")
            for (slot, index) in movable.enumerated() {
                #expect(result.order[index] == day[movable[result.assignment[slot]]].id, "seed \(solved.seed)")
            }
        }
    }

    @Test func fixedPlansNeverMove() {
        for solved in Generated.all {
            for (index, plan) in solved.instance.plans.enumerated() where plan.start != nil || plan.point == nil {
                #expect(solved.result.order[index] == plan.id, "seed \(solved.seed): \(plan.id)")
            }
        }
    }

    @Test func neverWorseThanTheCurrentOrder() {
        for solved in Generated.all {
            let check = Independent(solved.instance.plans, solved.instance.matrix), result = solved.result
            #expect(result.after <= result.before, "seed \(solved.seed)")
            #expect(check.cost(Array(0..<solved.instance.k)) == result.before, "seed \(solved.seed)")
            #expect(check.cost(result.assignment) == result.after, "seed \(solved.seed)")
            #expect(DayOptimise.cost(solved.instance.plans, assignment: result.assignment, matrix: solved.instance.matrix) == result.after)
        }
    }

    @Test func savedIsBeforeMinusAfter() {
        for solved in Generated.all {
            let result = solved.result
            #expect(result.saved == result.before - result.after && result.saved >= 0, "seed \(solved.seed)")
            #expect(DayOptimise.isWorthApplying(result) == (result.saved >= 60), "seed \(solved.seed)")
            #expect(result.method == (solved.instance.k <= 8 ? .bruteForce : .heuristic), "seed \(solved.seed)")
        }
    }

    @Test func bruteForceMatchesAnIndependentSearch() {
        for solved in Generated.small {
            let search = Independent(solved.instance.plans, solved.instance.matrix).search()
            #expect(solved.result.after == search.cost, "seed \(solved.seed)")
            #expect(solved.result.assignment == search.assignment, "seed \(solved.seed)")
            // Times of 60, 120 or 180 s make many orders tie: the smallest assignment of the cheapest wins.
            let coarse = solved.instance.matrix.mapValues { 60 + 60 * ($0 % 3) }
            let tied = Independent(solved.instance.plans, coarse).search()
            let result = DayOptimise.solve(solved.instance.plans, matrix: coarse)
            #expect(result.after == tied.cost && result.assignment == tied.assignment, "seed \(solved.seed), coarse")
        }
    }

    @Test func heuristicIsTwoOptLocallyOptimal() {
        for solved in Generated.large {
            let check = Independent(solved.instance.plans, solved.instance.matrix), best = solved.result.assignment
            #expect(solved.result.method == .heuristic)
            for i in 0..<(best.count - 1) {
                for j in (i + 1)..<best.count {
                    var candidate = best
                    candidate[i...j].reverse()
                    #expect(check.cost(candidate) >= solved.result.after, "seed \(solved.seed): reversing \(i)…\(j)")
                }
            }
        }
    }

    @Test func aTieKeepsTheCurrentOrder() {
        for k in 2...12 {
            for (first, last) in [(false, false), (true, false), (true, true)] {
                var day = (0..<k).map { plan("m\($0)") }
                if first { day.insert(plan("F0", start: 1000), at: 0) }
                if last { day.append(plan("F1", start: 2000)) }
                let times = Dictionary(uniqueKeysWithValues: DayOptimise.neededPairs(day).map { ($0, 600) })
                let result = DayOptimise.solve(day, matrix: times)
                #expect(result.assignment == Array(0..<k), "k \(k)")
                #expect(result.order == day.map(\.id) && result.saved == 0, "k \(k)")
            }
        }
    }

    @Test func sameInputSameOutput() {
        for solved in Generated.all {
            let day = solved.instance.plans
            #expect(DayOptimise.solve(day, matrix: solved.instance.matrix) == solved.result, "seed \(solved.seed)")
            var reversed: [OptimisePair: Int] = [:]
            for pair in DayOptimise.neededPairs(day).reversed() { reversed[pair] = solved.instance.matrix[pair] }
            #expect(DayOptimise.solve(day, matrix: reversed) == solved.result, "seed \(solved.seed), reversed")
        }
    }

    @Test func renamingPlansKeepsPositions() {
        for solved in Generated.all {
            // New ids sort the other way round, so nothing may break a tie by id.
            var names: [String: String] = [:], day: [OptimisePlan] = []
            for (index, plan) in solved.instance.plans.enumerated() {
                var renamed = plan
                renamed.id = "plan-\(99 - index)"
                names[plan.id] = renamed.id
                day.append(renamed)
            }
            var times: [OptimisePair: Int] = [:]
            for (pair, value) in solved.instance.matrix {
                times[OptimisePair(from: names[pair.from] ?? "", to: names[pair.to] ?? "")] = value
            }
            let result = DayOptimise.solve(day, matrix: times)
            #expect(result.assignment == solved.result.assignment, "seed \(solved.seed)")
            #expect(result.order == solved.result.order.map { names[$0] ?? "" }, "seed \(solved.seed)")
            #expect(result.before == solved.result.before && result.after == solved.result.after, "seed \(solved.seed)")
        }
    }
}
