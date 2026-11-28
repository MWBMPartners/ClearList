//
//  UtilitiesDayOptimise.swift
//  Clearlist
//
//  Optimise my day (holiday plan M9 item 5, docs/plans/designs/M9a-now-next-map-optimise.md §4): the order of a
//  day's untimed plans that takes the least travel, within the positions they already hold. Pure: a day's plans in
//  DayOrder and a matrix of travel times in; the new order and the time saved out. Also the straight-line estimate
//  that fills a matrix's gaps and the plan of which `eta` calls to make for the rest. Android's `DayOptimise.kt`
//  gives the same answers on the shared vectors (ClearlistTests/OptimiseVectors.json); both follow the design's
//  Appendix A reference implementation.
//
//  Foundation only: no models, no clock, no network. Times are whole seconds, and no floating point is involved
//  outside `TravelEstimate.meters`.
//

import Foundation

// MARK: - Plans and pairs (§4.1)

/// A plan of the day as the optimiser reads it. `end` is the plan's end (planEnd), the departure of the leg leaving
/// it; `mode` is that leg's mode, `TravelMode.effective(travelModeToNext, fallback: default)`, which moves with the plan.
nonisolated struct OptimisePlan: Equatable, Sendable {
    var id: String
    var point: TravelPoint?
    var start: Int?
    var end: Int?
    var checked: Bool
    var crossedOut: Bool
    var mode: TravelMode
}

/// A leg from one plan to another, by id; "from>to" in the vectors.
nonisolated struct OptimisePair: Hashable, Sendable {
    var from: String
    var to: String
}

// MARK: - The optimiser (§4.2)

nonisolated enum DayOptimise {
    /// Up to this many movable plans, every order is tried.
    static let bruteForceLimit = 8
    /// "Optimise Day" is offered for 2 to this many movable plans.
    static let maxMovable = 20
    /// A new order is worth applying when it saves at least this many seconds.
    static let minSaving = 60
    /// 2-opt stops after this many improvements.
    static let maxPasses = 1000

    /// Untimed plans that have a place and are still to do: the ones that move.
    static func isMovable(_ plan: OptimisePlan) -> Bool {
        plan.start == nil && plan.point != nil && !plan.checked && !plan.crossedOut
    }

    /// The plans the walk stops at. Placeless and crossed-out plans are transparent: the walk goes past them.
    static func isWaypoint(_ plan: OptimisePlan) -> Bool { plan.point != nil && !plan.crossedOut }

    /// 2 ≤ movable plans ≤ `maxMovable`.
    static func isEligible(_ plans: [OptimisePlan]) -> Bool {
        let movable = plans.filter(isMovable).count
        return movable >= 2 && movable <= maxMovable
    }

    /// §4.3: the pairs the cost can read, sorted by (from's index, to's index). For each two consecutive waypoints:
    /// slot → slot needs every ordered pair of distinct movable plans, fixed → slot (fixed, m) and slot → fixed
    /// (m, fixed) for every movable m, and fixed → fixed nothing.
    static func neededPairs(_ plans: [OptimisePlan]) -> [OptimisePair] {
        let walk = Walk(plans)
        var needed = Set<Int>()
        let count = plans.count
        for (u, v) in zip(walk.stops, walk.stops.dropFirst()) {
            switch (u, v) {
            case (.slot, .slot):
                for a in walk.movables { for b in walk.movables where a != b { needed.insert(a * count + b) } }
            case let (.fixed(fixed), .slot):
                for m in walk.movables { needed.insert(fixed * count + m) }
            case let (.slot, .fixed(fixed)):
                for m in walk.movables { needed.insert(m * count + fixed) }
            case (.fixed, .fixed):
                break
            }
        }
        return needed.sorted().map { OptimisePair(from: plans[$0 / count].id, to: plans[$0 % count].id) }
    }

    /// The travel of the day with the movable plans in `assignment` (index i: the i-th movable position; value: the
    /// movable plan's place in the current order). The sum of `matrix[a→b]` over consecutive waypoints where a or b
    /// is movable; the path is open. A pair the matrix lacks counts 0.
    static func cost(_ plans: [OptimisePlan], assignment: [Int], matrix: [OptimisePair: Int]) -> Int {
        let walk = Walk(plans)
        return walk.cost(assignment, walk.seconds(matrix))
    }

    /// The legs `cost` adds up for `assignment`, in day order: consecutive waypoints with a movable end. The matrix
    /// builder reads them for its flags (§4.3: an order "uses estimates" when one of its legs is an estimate).
    static func legs(_ plans: [OptimisePlan], assignment: [Int]) -> [OptimisePair] {
        let walk = Walk(plans)
        return zip(walk.legFrom, walk.legTo).map {
            OptimisePair(from: plans[walk.plan($0.0, assignment)].id, to: plans[walk.plan($0.1, assignment)].id)
        }
    }

    enum Method: String, Sendable { case bruteForce, heuristic }

    struct Result: Equatable, Sendable {
        /// The whole day's ids in the new order, fixed plans in place.
        var order: [String]
        var assignment: [Int]
        /// The travel of the current order and of the new one, and the difference (never negative), in seconds.
        var before: Int
        var after: Int
        var saved: Int
        var method: Method
    }

    /// The order with the least travel. Up to `bruteForceLimit` movable plans, every order (a tie keeps the
    /// lexicographically smallest assignment, so the current order); above, repeated nearest neighbour then
    /// best-improvement 2-opt. Precondition: the matrix covers `neededPairs` (the matrix builder fills every gap
    /// with an estimate); if it doesn't, the current order is kept.
    static func solve(_ plans: [OptimisePlan], matrix: [OptimisePair: Int]) -> Result {
        let walk = Walk(plans)
        let seconds = walk.seconds(matrix)
        let k = walk.movables.count
        let identity = Array(0..<k)
        let before = walk.cost(identity, seconds)
        var best = identity, bestCost = before
        let method: Method = k <= bruteForceLimit ? .bruteForce : .heuristic
        if neededPairs(plans).allSatisfy({ matrix[$0] != nil }) {
            switch method {
            case .bruteForce:
                (best, bestCost) = bruteForce(walk, seconds, best: best, bestCost: bestCost)
            case .heuristic:
                (best, bestCost) = nearestNeighbour(walk, seconds, best: best, bestCost: bestCost)
                (best, bestCost) = twoOpt(walk, seconds, best: best, bestCost: bestCost)
            }
        }
        return Result(order: walk.arrange(best).map { plans[$0].id }, assignment: best, before: before,
                      after: bestCost, saved: before - bestCost, method: method)
    }

    static func isWorthApplying(_ result: Result) -> Bool { result.saved >= minSaving }

    /// §4.4: `sortOrder` = the index in `order`, for each plan whose value changes (by id).
    static func sortOrders(order: [String], current: [String: Int]) -> [String: Int] {
        var changed: [String: Int] = [:]
        for (index, id) in order.enumerated() where current[id] != index { changed[id] = index }
        return changed
    }

    // MARK: Search

    /// Every permutation of 0..<k (Heap's algorithm); the lowest cost wins, and among equal costs the
    /// lexicographically smallest permutation, so the enumeration order doesn't matter and a tie keeps the identity.
    private static func bruteForce(_ walk: Walk, _ seconds: [Int], best: [Int], bestCost: Int) -> ([Int], Int) {
        var best = best, bestCost = bestCost
        let k = best.count
        var permutation = Array(0..<k)
        var counters = [Int](repeating: 0, count: k)
        func consider() {
            let cost = walk.cost(permutation, seconds)
            if cost < bestCost || (cost == bestCost && lexicographicallyLess(permutation, best)) {
                best = permutation
                bestCost = cost
            }
        }
        consider()
        var index = 1
        while index < k {
            if counters[index] < index {
                permutation.swapAt(index % 2 == 0 ? 0 : counters[index], index)
                consider()
                counters[index] += 1
                index = 1
            } else {
                counters[index] = 0
                index += 1
            }
        }
        return (best, bestCost)
    }

    private static func lexicographicallyLess(_ a: [Int], _ b: [Int]) -> Bool {
        for index in a.indices where a[index] != b[index] { return a[index] < b[index] }
        return false
    }

    /// Repeated nearest neighbour: from each start s, each next slot takes the unused movable plan nearest the
    /// waypoint just before it (ties to the smallest), and a strictly cheaper result replaces the best, so ties
    /// prefer the identity, then the smaller s.
    private static func nearestNeighbour(_ walk: Walk, _ seconds: [Int], best: [Int], bestCost: Int) -> ([Int], Int) {
        var best = best, bestCost = bestCost
        let k = walk.movables.count
        for start in 0..<k {
            var assignment = [start]
            var used = [Bool](repeating: false, count: k)
            used[start] = true
            for slot in 1..<k {
                // The waypoint just before the slot: the plan in the slot before when the two are adjacent among
                // waypoints, else the fixed plan between them (a slot ≥ 1 always has one or the other).
                let before: Int
                if case let .fixed(fixed)? = walk.slotPredecessor[slot] {
                    before = fixed
                } else {
                    before = walk.movables[assignment[slot - 1]]
                }
                var pick = -1, pickCost = Int.max
                for movable in 0..<k where !used[movable] {
                    let time = seconds[before * walk.count + walk.movables[movable]]
                    let cost = time == Walk.none ? 0 : time
                    if cost < pickCost {
                        pick = movable
                        pickCost = cost
                    }
                }
                assignment.append(pick)
                used[pick] = true
            }
            let cost = walk.cost(assignment, seconds)
            if cost < bestCost {
                best = assignment
                bestCost = cost
            }
        }
        return (best, bestCost)
    }

    /// Best-improvement 2-opt: each pass costs every reversal of slots i...j in full (so asymmetric times are right)
    /// and applies the first one with the largest gain > 0, so ties go to the smallest (i, j); it stops when nothing
    /// gains, or after `maxPasses`.
    private static func twoOpt(_ walk: Walk, _ seconds: [Int], best: [Int], bestCost: Int) -> ([Int], Int) {
        var best = best, bestCost = bestCost
        let k = best.count
        for _ in 0..<maxPasses {
            var move: [Int]?
            var gain = 0
            for i in 0..<max(k - 1, 0) {
                for j in (i + 1)..<k {
                    var candidate = best
                    candidate[i...j].reverse()
                    let candidateGain = bestCost - walk.cost(candidate, seconds)
                    if candidateGain > gain {
                        gain = candidateGain
                        move = candidate
                    }
                }
            }
            guard let move else { break }
            best = move
            bestCost -= gain
        }
        return (best, bestCost)
    }
}

/// The day as the cost reads it: the movable plans, the waypoints in day order (each a slot, where a movable plan
/// stands, or a fixed plan), and the legs with a movable end. Plans are named by their index in the day.
nonisolated private struct Walk {
    enum Stop { case slot(Int), fixed(Int) }

    let ids: [String]
    var count: Int { ids.count }
    /// The day indices of the movable plans, in day order.
    let movables: [Int]
    /// The waypoints in day order: `.slot(i)` is the i-th movable position, `.fixed(index)` a fixed plan.
    let stops: [Stop]
    /// Consecutive waypoints with at least one slot, as two ends: a fixed plan's day index, or −1 − slot for a slot.
    /// Legs between two fixed plans are the same in every order.
    let legFrom: [Int], legTo: [Int]
    /// Per slot, the waypoint just before it: nil for none, `.slot` for the slot before, else that fixed plan.
    let slotPredecessor: [Stop?]

    /// No time, in `seconds(_:)`.
    static let none = -1

    init(_ plans: [OptimisePlan]) {
        ids = plans.map(\.id)
        var movables: [Int] = [], stops: [Stop] = [], predecessors: [Stop?] = []
        for (index, plan) in plans.enumerated() where DayOptimise.isWaypoint(plan) {
            if DayOptimise.isMovable(plan) {
                predecessors.append(stops.last)
                stops.append(.slot(movables.count))
                movables.append(index)
            } else {
                stops.append(.fixed(index))
            }
        }
        self.movables = movables
        self.stops = stops
        slotPredecessor = predecessors
        let legs = zip(stops, stops.dropFirst()).filter { pair in
            switch pair {
            case (.fixed, .fixed): return false
            default: return true
            }
        }
        func end(_ stop: Stop) -> Int {
            switch stop {
            case let .slot(slot): return -1 - slot
            case let .fixed(index): return index
            }
        }
        legFrom = legs.map { end($0.0) }
        legTo = legs.map { end($0.1) }
    }

    /// The matrix by day index (`from * count + to`), for every pair of waypoints; `none` where it has no time.
    func seconds(_ matrix: [OptimisePair: Int]) -> [Int] {
        var seconds = [Int](repeating: Self.none, count: count * count)
        let waypoints = stops.map { stop -> Int in
            switch stop {
            case let .slot(slot): return movables[slot]
            case let .fixed(index): return index
            }
        }
        for a in waypoints {
            for b in waypoints where a != b {
                if let time = matrix[OptimisePair(from: ids[a], to: ids[b])] { seconds[a * count + b] = time }
            }
        }
        return seconds
    }

    /// The day indices in the order `assignment` makes: movable plans into the movable indices, the rest in place.
    func arrange(_ assignment: [Int]) -> [Int] {
        var order = Array(0..<count)
        for (slot, movable) in assignment.enumerated() { order[movables[slot]] = movables[movable] }
        return order
    }

    /// The legs' times with the movable plans in `assignment`; a leg without a time counts 0.
    func cost(_ assignment: [Int], _ seconds: [Int]) -> Int {
        var total = 0
        for leg in legFrom.indices {
            let time = seconds[plan(legFrom[leg], assignment) * count + plan(legTo[leg], assignment)]
            if time != Self.none { total += time }
        }
        return total
    }

    /// The day index at a leg's end: a fixed plan's own, else the plan `assignment` puts in the slot.
    func plan(_ end: Int, _ assignment: [Int]) -> Int { end >= 0 ? end : movables[assignment[-1 - end]] }
}

// MARK: - Straight-line estimates (§4.3)

/// The travel time when nothing better is known: the great-circle distance with a detour factor and a speed per mode.
/// Integers after the distance.
nonisolated enum TravelEstimate {
    static let earthRadius = 6_371_000.0

    /// The haversine distance in whole metres, floor(R·c + 0.5).
    static func meters(from a: TravelPoint, to b: TravelPoint) -> Int {
        let dLat = radians(b.lat - a.lat), dLng = radians(b.lng - a.lng)
        let sinLat = sin(dLat / 2), sinLng = sin(dLng / 2)
        let h = sinLat * sinLat + cos(radians(a.lat)) * cos(radians(b.lat)) * sinLng * sinLng
        return wholeMeters(earthRadius * 2 * asin(min(1, h.squareRoot())))
    }

    /// floor(x + 0.5): a half goes up. Not `rounded()`, so both platforms round the same doubles the same way.
    static func wholeMeters(_ distance: Double) -> Int { Int(floor(distance + 0.5)) }

    /// Walk: ×1.3 detour at 1.25 m/s. Drive: ×1.4 at 30 km/h, plus 2 min. Transit: ×1.3 at 15 km/h, plus 5 min.
    static func seconds(meters: Int, mode: TravelMode) -> Int {
        switch mode {
        case .walk: return (meters * 104 + 99) / 100
        case .drive: return (meters * 168 + 999) / 1000 + 120
        case .transit: return (meters * 312 + 999) / 1000 + 300
        }
    }

    static func seconds(from a: TravelPoint, to b: TravelPoint, mode: TravelMode) -> Int {
        seconds(meters: meters(from: a, to: b), mode: mode)
    }

    private static func radians(_ degrees: Double) -> Double { degrees * .pi / 180 }
}

// MARK: - Which `eta` calls to make (§4.3)

nonisolated enum MatrixPlan {
    /// At most this many `eta` calls in one run.
    static let maxCalls = 12
    /// The Edge function's limit on destinations per call (`TravelBatcher.maxDestinations`).
    static let maxDestinations = 10

    /// One `eta` call: from one plan to up to `maxDestinations` others, by id. Each origin has one mode and one
    /// departure, so a batch is one request shape.
    struct Batch: Equatable, Sendable {
        var origin: String
        var to: [String]
    }

    /// The `missing` pairs as calls: grouped by origin, each origin's destinations nearest first (ties to the day
    /// order) in chunks of `maxDestinations`, every origin's first chunk (in day order) before any second chunk, and
    /// so on. The first `maxCalls` chunks are sent; the rest are estimated. Pairs of plans that aren't in `plans` or
    /// have no place are left out.
    static func batches(_ plans: [OptimisePlan], missing: [OptimisePair], maxCalls: Int = maxCalls,
                        maxDestinations: Int = maxDestinations) -> (send: [Batch], estimate: [Batch]) {
        var index: [String: Int] = [:]
        for (position, plan) in plans.enumerated() { index[plan.id] = position }
        var destinations: [Int: [Int]] = [:]
        var seen = Set<OptimisePair>()
        for pair in missing where seen.insert(pair).inserted {
            guard let from = index[pair.from], let to = index[pair.to], plans[from].point != nil, plans[to].point != nil
            else { continue }
            destinations[from, default: []].append(to)
        }
        let size = max(1, maxDestinations)
        var chunks: [(chunk: Int, origin: Int, to: [Int])] = []
        for (origin, all) in destinations {
            guard let from = plans[origin].point else { continue }
            var near: [(meters: Int, index: Int)] = []
            for to in all {
                guard let point = plans[to].point else { continue }
                near.append((meters: TravelEstimate.meters(from: from, to: point), index: to))
            }
            near.sort { $0.meters != $1.meters ? $0.meters < $1.meters : $0.index < $1.index }
            let sorted: [Int] = near.map(\.index)
            var start = 0, chunk = 0
            while start < sorted.count {
                let end = min(start + size, sorted.count)
                chunks.append((chunk: chunk, origin: origin, to: Array(sorted[start..<end])))
                start = end
                chunk += 1
            }
        }
        chunks.sort { $0.chunk != $1.chunk ? $0.chunk < $1.chunk : $0.origin < $1.origin }
        let batches: [Batch] = chunks.map { chunk in Batch(origin: plans[chunk.origin].id, to: chunk.to.map { plans[$0].id }) }
        let cut = min(max(0, maxCalls), batches.count)
        return (Array(batches[..<cut]), Array(batches[cut...]))
    }
}
