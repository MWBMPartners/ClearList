//
//  PlanVotesTests.swift
//  ClearlistTests
//
//  The Ideas board's pure rules (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A5, §A8.2): the order,
//  the tallies and the vote button's words, over the shared vectors in IdeaOrderVectors.json, which Android's
//  PlanVotesTest reads too.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private struct IdeaOrderVectors: Decodable {
    struct Idea: Decodable { let id: String; let sortOrder: Int; let crossedOut: Bool }
    struct Order: Decodable { let name: String; let ideas: [Idea]; let tallies: [String: Int]?; let expected: [String] }
    struct Row: Decodable { let item: String; let user: String; let voted: Bool }
    struct Tally: Decodable { let count: Int; let mine: Bool }
    struct TallyCase: Decodable { let name: String; let pending: [String: Bool]; let expected: [String: Tally] }
    struct Tallies: Decodable { let me: String; let rows: [Row]; let cases: [TallyCase] }
    struct Text: Decodable { let count: Int; let mine: Bool; let expected: String }

    let idPrefix: String
    let order: [Order]
    let tallies: Tallies
    let text: [Text]

    func id(_ short: String) -> String { idPrefix + String(repeating: "0", count: max(0, 12 - short.count)) + short }

    static let shared: IdeaOrderVectors = {
        // A folder-synced test file, so it's in the test bundle; else read it beside this source.
        let url = Bundle(for: IdeaOrderVectorsBundleToken.self).url(forResource: "IdeaOrderVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("IdeaOrderVectors.json")
        do {
            return try JSONDecoder().decode(IdeaOrderVectors.self, from: Data(contentsOf: url))
        } catch {
            fatalError("IdeaOrderVectors.json: \(error)")
        }
    }()
}

private final class IdeaOrderVectorsBundleToken {}

@MainActor
@Suite struct PlanVotesTests {
    @Test func ideasSortByVotesThenSortOrderThenID() {
        let v = IdeaOrderVectors.shared
        #expect(v.order.count == 5)
        for c in v.order {
            let slots = c.ideas.map { IdeaSlot(id: v.id($0.id), sortOrder: $0.sortOrder, crossedOut: $0.crossedOut) }
            let tallies = c.tallies.map { Dictionary(uniqueKeysWithValues: $0.map { (v.id($0.key), VoteTally(count: $0.value, mine: false)) }) }
            #expect(IdeaOrder.sorted(slots, tallies: tallies) == c.expected.map(v.id), "\(c.name)")
            // The input order never matters.
            #expect(IdeaOrder.sorted(slots.reversed(), tallies: tallies) == c.expected.map(v.id), "\(c.name), reversed")
        }
    }

    @Test func idsOrderBytewiseInLowercase() {
        let slots = ["B0000000-0000-4000-8000-000000000000", "a0000000-0000-4000-8000-000000000000", "10000000-0000-4000-8000-000000000000"]
            .map { IdeaSlot(id: $0, sortOrder: 0, crossedOut: false) }
        #expect(IdeaOrder.sorted(slots, tallies: nil) == ["10000000-0000-4000-8000-000000000000", "a0000000-0000-4000-8000-000000000000",
                                                           "B0000000-0000-4000-8000-000000000000"])
    }

    @Test func personalTripsKeepTheirIdeasOrder() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let stop = ClearList(name: "London", emoji: "🧭")
        stop.layout = TripLayout.itinerary
        context.insert(stop)
        for (index, sortOrder) in [3, 1, 1, 0, 2, 1].enumerated() {
            let item = ListItem(name: "Idea \(index)")
            item.sortOrder = sortOrder
            item.list = stop
            context.insert(item)
        }
        // M5's order: sort order, then the id as it was compared before (upper case).
        let m5 = TripPlanEdits.plans(of: stop).sorted { ($0.sortOrder, $0.id.uuidString) < ($1.sortOrder, $1.id.uuidString) }.map(\.id)
        #expect(m5.count == 6)
        #expect(TripPlanEdits.ideas(of: stop, days: []).map(\.id) == m5)
        // Crossing out changes nothing without tallies.
        stop.items.first { $0.sortOrder == 0 }?.crossedOutAt = Date()
        #expect(TripPlanEdits.ideas(of: stop, days: []).map(\.id) == m5)
        // With tallies the votes lead.
        let favourite = m5.last!
        let ordered = TripPlanEdits.ideas(of: stop, days: [], tallies: [favourite: VoteTally(count: 2, mine: false)])
        #expect(ordered.first?.id == favourite)
        #expect(ordered.dropFirst().map(\.id) == m5.dropLast())
    }

    @Test func tallyCountsServerRowsAndMyPendingVote() {
        let v = IdeaOrderVectors.shared.tallies
        let shared = IdeaOrderVectors.shared
        let rows = v.rows.map { (item: shared.id($0.item), user: shared.id($0.user), voted: $0.voted) }
        for c in v.cases {
            let made = VoteTallies.make(rows: rows, pending: Dictionary(uniqueKeysWithValues: c.pending.map { (shared.id($0.key), $0.value) }),
                                        me: shared.id(v.me))
            #expect(made == Dictionary(uniqueKeysWithValues: c.expected.map { (shared.id($0.key), VoteTally(count: $0.value.count, mine: $0.value.mine)) }), "\(c.name)")
        }
        // Ids compare in lowercase, and a person counts once.
        let doubled = VoteTallies.make(rows: [(item: "A", user: "U", voted: true), (item: "a", user: "u", voted: true)], pending: [:], me: "x")
        #expect(doubled == ["a": VoteTally(count: 1, mine: false)])
    }

    @Test func voteTextReadsCountAndMine() {
        for t in IdeaOrderVectors.shared.text {
            #expect(VoteText.value(VoteTally(count: t.count, mine: t.mine)) == t.expected)
        }
    }
}
