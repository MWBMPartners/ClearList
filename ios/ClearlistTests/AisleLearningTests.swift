import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// Learning a shop's aisle order over many trips, through the app's own aisle memory and SwiftData: every case and floor of
/// AisleLearningScenarios.json (made by supabase/eval/learning/aisles.mjs). Android's AisleLearningTest reads the same file
/// and prints the same table.
@MainActor
@Suite struct AisleLearningTests {
    private struct Scenarios: Decodable {
        struct Floors: Decodable { var agreement: [String: Int], confidentFrom: Int }
        struct Shop: Decodable { var key: String, set: String, name: String, route: [String], trips: [[String]] }
        struct Step: Decodable {
            var op: String, store: String, aisles: [String]?, route: [String]?, atLeast: Int?, learned: Bool?, confident: Bool?, trips: Int?
        }
        struct Case: Decodable { var name: String, steps: [Step] }
        var checkpoints: [Int], floors: Floors, shops: [Shop], cases: [Case]
    }

    private static func load() throws -> Scenarios {
        let url = Bundle(for: AisleLearningBundleToken.self).url(forResource: "AisleLearningScenarios", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("AisleLearningScenarios.json")
        return try JSONDecoder().decode(Scenarios.self, from: Data(contentsOf: url))
    }

    private func memory() throws -> ModelContext {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        return ModelContext(try ModelContainer(for: ShoppingPathRecord.self, LearnedStoreLayout.self, configurations: config))
    }

    /// The share, in a hundred, of `route`'s pairs of aisles that the learned order has the same way round.
    private func agreement(_ layout: LearnedStoreLayout?, _ route: [String]) -> Int {
        let order = layout?.learnedOrder ?? []
        var right = 0, pairs = 0
        for i in route.indices {
            for j in route.indices where j > i {
                pairs += 1
                if let a = order.firstIndex(of: route[i]), let b = order.firstIndex(of: route[j]), a < b { right += 1 }
            }
        }
        return pairs == 0 ? 0 : right * 100 / pairs
    }

    private func confident(_ layout: LearnedStoreLayout?) -> Bool { (layout?.confidence ?? 0) >= AisleMemoryService.confidenceThreshold && layout != nil }

    @Test func eachSingleBehaviourOfAisleLearningHolds() throws {
        var failures: [String] = []
        for item in try Self.load().cases {
            let context = try memory()
            for (n, step) in item.steps.enumerated() {
                switch step.op {
                case "trip":
                    AisleMemoryService.recordPath(storeName: step.store, categorySequence: step.aisles ?? [], itemCount: step.aisles?.count ?? 0, in: context)
                case "forget": AisleMemoryService.deleteLayout(storeName: step.store, in: context)
                default:
                    let layout = AisleMemoryService.learnedLayout(for: step.store, in: context)
                    func fail(_ what: String) { failures.append("\(item.name), step \(n): \(what)") }
                    if let learned = step.learned, (layout != nil) != learned { fail("learned: \(layout != nil)") }
                    if let sure = step.confident, confident(layout) != sure { fail("confidence \(layout?.confidence ?? -1)") }
                    if let trips = step.trips, layout?.tripCount != trips { fail("trips: \(layout?.tripCount ?? -1)") }
                    if let least = step.atLeast {
                        let got = agreement(layout, step.route ?? [])
                        if got < least { fail("the route is \(got)% right, under \(least)%: \(layout?.learnedOrder ?? [])") }
                    }
                }
            }
        }
        #expect(failures.isEmpty, "\(failures.joined(separator: "\n"))")
    }

    @Test func aShopsRouteIsLearnedBetterTheMoreItIsWalked() throws {
        let all = try Self.load(), context = try memory()
        var lines = ["aisle pairs in the shop's own order, %, after \(all.checkpoints.map(String.init).joined(separator: ", ")) trips (- none learned, * may sort by it)"]
        var failures: [String] = [], held: [Int: [Int]] = [:]
        for shop in all.shops {
            var cells = ""
            for count in 0...shop.trips.count {
                if all.checkpoints.contains(count) {
                    let layout = AisleMemoryService.learnedLayout(for: shop.name, in: context), got = agreement(layout, shop.route)
                    cells += layout == nil ? "   -" : String(format: "%3d", got) + (confident(layout) ? "*" : " ")
                    if shop.set == "assert" {
                        held[count, default: []].append(got)
                        if count < AisleMemoryService.minimumTripsRequired, layout != nil { failures.append("\(shop.name): a route after \(count) trips") }
                        if count >= all.floors.confidentFrom, !confident(layout) { failures.append("\(shop.name): not sure of its route after \(count) trips") }
                    }
                }
                if count < shop.trips.count {
                    AisleMemoryService.recordPath(storeName: shop.name, categorySequence: shop.trips[count], itemCount: shop.trips[count].count, in: context)
                }
            }
            lines.append(shop.key.padding(toLength: 9, withPad: " ", startingAt: 0) + "|" + cells)
        }
        let mean = Dictionary(uniqueKeysWithValues: all.checkpoints.map { ($0, (held[$0] ?? [0]).reduce(0, +) / max(1, held[$0]?.count ?? 1)) })
        lines.append("ASSERT   |" + all.checkpoints.map { String(format: "%3d ", mean[$0] ?? 0) }.joined())
        print(lines.joined(separator: "\n"))
        for (count, least) in all.floors.agreement where (mean[Int(count) ?? -1] ?? 0) < least {
            failures.append("after \(count) trips the route is \(mean[Int(count) ?? -1] ?? 0)% right, under the floor of \(least)%")
        }
        #expect(failures.isEmpty, "\(failures.joined(separator: "\n"))")
    }
}

private final class AisleLearningBundleToken {}
