//
//  UtilitiesPlanVotes.swift
//  Clearlist
//
//  The Ideas board's pure rules (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A5): the board
//  order, the tallies and the vote button's words. No SwiftData, no network. Android ports this line for line
//  (`PlanVotes.kt`); both read the same vectors, `IdeaOrderVectors.json`.
//

import Foundation

/// One idea's votes: how many people want it, and whether this account does.
nonisolated struct VoteTally: Equatable {
    var count: Int
    var mine: Bool
}

/// What the board needs to order an idea. `id` is a lowercase UUID string.
nonisolated struct IdeaSlot: Equatable {
    var id: String
    var sortOrder: Int
    var crossedOut: Bool
}

nonisolated enum IdeaOrder {
    /// Ideas in board order. `tallies == nil` (a personal trip, or votes unavailable): (sortOrder, id), exactly
    /// today's `TripPlanEdits.ideas` order. Otherwise: weight descending, then sortOrder, then id (bytewise,
    /// lowercase). The weight is 0 for a crossed-out idea, else its count; an idea without a tally weighs 0.
    static func sorted(_ ideas: [IdeaSlot], tallies: [String: VoteTally]?) -> [String] {
        func weight(_ idea: IdeaSlot) -> Int {
            guard let tallies, !idea.crossedOut else { return 0 }
            return tallies[idea.id.lowercased()]?.count ?? 0
        }
        func before(_ a: IdeaSlot, _ b: IdeaSlot) -> Bool {
            let (wa, wb) = (weight(a), weight(b))
            if wa != wb { return wa > wb }
            if a.sortOrder != b.sortOrder { return a.sortOrder < b.sortOrder }
            return Array(a.id.lowercased().utf8).lexicographicallyPrecedes(Array(b.id.lowercased().utf8))
        }
        return ideas.sorted(by: before).map(\.id)
    }
}

nonisolated enum VoteTallies {
    /// Server rows (item, user, voted) plus this account's pending values -> tallies per item id (lowercase).
    /// Only `voted` rows count, once per person; `pending[item]` replaces this account's own row at once.
    static func make(rows: [(item: String, user: String, voted: Bool)], pending: [String: Bool], me: String) -> [String: VoteTally] {
        let me = me.lowercased()
        var voters: [String: Set<String>] = [:]
        for row in rows {
            let item = row.item.lowercased()
            var set = voters[item] ?? []
            if row.voted { set.insert(row.user.lowercased()) }
            voters[item] = set
        }
        for (item, voted) in pending {
            let item = item.lowercased()
            var set = voters[item] ?? []
            if voted { set.insert(me) } else { set.remove(me) }
            voters[item] = set
        }
        return voters.mapValues { VoteTally(count: $0.count, mine: $0.contains(me)) }
    }
}

nonisolated enum VoteText {
    /// The vote button's accessibility value: "No votes", "Your vote", "1 vote", "3 votes, including yours".
    private static func votes(_ n: Int) -> String { String(AttributedString(localized: "^[\(n) vote](inflect: true)").characters) }

    static func value(_ tally: VoteTally) -> String {
        switch (tally.count, tally.mine) {
        case (...0, false): return "No votes"
        case (...1, true): return "Your vote"
        case (_, false): return votes(tally.count)
        case (_, true): return "\(votes(tally.count)), including yours"
        }
    }
}
