//
//  UtilitiesStepOrder.swift
//  Clearlist
//
//  The order of a recipe's steps as the editor sets it (ClearList V2, BRIEF §2.7): moving a step, what a step starts
//  after, and which steps can be done at the same time. A step only ever waits for steps above it, so nothing can wait
//  in a circle, and nothing a person set is changed to make a move fit: the move is refused instead. Android:
//  `core/features-logic` `StepOrder`; the shared vectors are ClearlistTests/StepOrderVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum StepOrder {
    nonisolated struct Row<ID: Hashable & Sendable>: Hashable, Sendable {
        var id: ID
        /// Steps above that this one starts after. nil: nobody has said, so it follows the one above.
        var after: [ID]?
    }

    /// What the step at `index` starts after.
    static func waits<ID>(_ rows: [Row<ID>], _ index: Int) -> [ID] {
        rows[index].after ?? (index == 0 ? [] : [rows[index - 1].id])
    }

    /// Every step that is finished before the one at `index` starts, directly or through another.
    static func before<ID>(_ rows: [Row<ID>], _ index: Int) -> Set<ID> {
        var done: [ID: Set<ID>] = [:]
        for i in 0...index {
            var all: Set<ID> = []
            for id in waits(rows, i) {
                all.insert(id)
                all.formUnion(done[id] ?? [])
            }
            done[rows[i].id] = all
        }
        return done[rows[index].id] ?? []
    }

    // MARK: - Moving and removing

    /// Why the step at `from` can't go to `to`: the positions, as they are now, of a step (`later`) that starts after
    /// another (`earlier`) which the move would put below it. nil: it can.
    static func blocked<ID>(_ rows: [Row<ID>], from: Int, to: Int) -> (later: Int, earlier: Int)? {
        guard rows.indices.contains(from), rows.indices.contains(to), from != to else { return nil }
        var order = Array(rows.indices)
        order.insert(order.remove(at: from), at: to)
        var placed: Set<ID> = []
        for i in order {
            if let missing = (rows[i].after ?? []).first(where: { !placed.contains($0) }),
               let earlier = rows.firstIndex(where: { $0.id == missing }) {
                return (i, earlier)
            }
            placed.insert(rows[i].id)
        }
        return nil
    }

    /// The rows with the step moved. nil when it can't be.
    static func moved<ID>(_ rows: [Row<ID>], from: Int, to: Int) -> [Row<ID>]? {
        guard rows.indices.contains(from), rows.indices.contains(to), blocked(rows, from: from, to: to) == nil else { return nil }
        var rows = rows
        rows.insert(rows.remove(at: from), at: to)
        return rows
    }

    /// Without the step at `index`: what started after it starts after what it started after (`RecipeDocument`'s rule).
    static func removing<ID>(_ rows: [Row<ID>], _ index: Int) -> [Row<ID>] {
        guard rows.indices.contains(index) else { return rows }
        let gone = rows[index].id, inherited = waits(rows, index)
        var rows = rows
        rows.remove(at: index)
        for i in rows.indices {
            guard let after = rows[i].after, after.contains(gone) else { continue }
            var replaced: [ID] = []
            for id in after.flatMap({ $0 == gone ? inherited : [$0] }) where !replaced.contains(id) { replaced.append(id) }
            rows[i].after = replaced
        }
        return rows
    }

    // MARK: - Choosing

    /// `ids` in the order of the steps above `index`; anything else is dropped.
    private static func above<ID>(_ rows: [Row<ID>], _ index: Int, _ ids: [ID]) -> [ID] {
        rows.prefix(index).map(\.id).filter(ids.contains)
    }

    /// Ticks or unticks step `id` in what the step at `index` starts after. Only a step above can be chosen.
    static func toggled<ID>(_ rows: [Row<ID>], _ index: Int, _ id: ID) -> [Row<ID>] {
        guard rows.indices.contains(index), rows.prefix(index).contains(where: { $0.id == id }) else { return rows }
        var chosen = waits(rows, index)
        if let at = chosen.firstIndex(of: id) { chosen.remove(at: at) } else { chosen.append(id) }
        var rows = rows
        rows[index].after = above(rows, index, chosen)
        return rows
    }

    /// Whether the step can be done at the same time as the one above it.
    static func isSideBySide<ID>(_ rows: [Row<ID>], _ index: Int) -> Bool {
        index > 0 && index < rows.count && !before(rows, index).contains(rows[index - 1].id)
    }

    /// On: it starts after what the step above starts after. Off: the usual order again.
    static func settingSideBySide<ID>(_ rows: [Row<ID>], _ index: Int, _ on: Bool) -> [Row<ID>] {
        guard index > 0, index < rows.count else { return rows }
        var rows = rows
        rows[index].after = on ? waits(rows, index - 1) : nil
        return rows
    }

    /// Steps the one at `index` might also need to wait for: it is in the usual order, the step above it was given its
    /// own, and so these could still be going. Only ever offered. Empty when there is nothing to say.
    static func suggestion<ID>(_ rows: [Row<ID>], _ index: Int) -> [ID] {
        guard index >= 2, index < rows.count, rows[index].after == nil, rows[index - 1].after != nil else { return [] }
        let done = before(rows, index)
        let missing = rows.prefix(index).indices.filter { !done.contains(rows[$0].id) }
        var covered: Set<ID> = []
        for i in missing { covered.formUnion(before(rows, i)) }
        return missing.map { rows[$0].id }.filter { !covered.contains($0) }
    }

    /// Takes the suggestion up.
    static func accepting<ID>(_ rows: [Row<ID>], _ index: Int) -> [Row<ID>] {
        let extra = suggestion(rows, index)
        guard !extra.isEmpty else { return rows }
        var rows = rows
        rows[index].after = above(rows, index, waits(rows, index) + extra)
        return rows
    }
}

// MARK: - Words

/// Words are OWNER REVIEW. Step numbers count from 1.
nonisolated enum StepOrderText {
    static func list(_ numbers: [Int]) -> String {
        let words = numbers.map(String.init)
        guard words.count > 1 else { return words.first ?? "" }
        return words.dropLast().joined(separator: ", ") + " and " + words[words.count - 1]
    }

    static func starts(after numbers: [Int]) -> String {
        numbers.isEmpty ? "Can start right away" : "Starts after step\(numbers.count > 1 ? "s" : "") \(list(numbers))"
    }

    static func sideBySide(with number: Int) -> String { "Can be done at the same time as step \(number)" }
    static func usual(after number: Int) -> String { "Usual order: after step \(number)" }
    static func suggest(_ numbers: [Int]) -> String { "Also wait for step\(numbers.count > 1 ? "s" : "") \(list(numbers))" }

    static func blocked(later: Int, earlier: Int) -> String {
        "Step \(later) starts after step \(earlier), so it has to stay below it. Change “Can start after…” to move it."
    }
}
