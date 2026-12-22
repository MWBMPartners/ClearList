//
//  UtilitiesProjectSummary.swift
//  Clearlist
//
//  What a project says about itself (ClearList V2, docs/clearlist-v2/ARCHITECTURE.md A5): its next step, its progress, who
//  has what, and its budget. One pure function, `ProjectSummary.make`, the same on iOS and Android, over what the device
//  already holds. The caller reads the clock and passes the instants; the shared cases are ClearlistTests/ProjectVectors.json
//  (scripts/check-projects.sh). Only Foundation: no SwiftUI, no SwiftData, no network.
//
//  Rules
//  - Order in, order out: nothing depends on the order of the input. Ids are lowercase text, compared as text.
//  - A task is done when it is ticked. Crossed out and not ticked, it counts nowhere (`ClearList.countedCount`). A tick
//    waiting for approval is not done; it is counted in `waiting`, and isn't anyone's next step.
//  - Next step: the open tasks that are mine or nobody's, dated ones first by date, then mine before nobody's, then list
//    order, then id. Someone else's task only when there is none of those.
//  - Overdue is due before `now`, as the item row shows it. Today is up to `startOfTomorrow`.
//  - People are matched by id. A name with no id is its own person, never matched to someone with an id: that would be a
//    guess. Names compare trimmed and in NFC, case kept.
//  - Money is whole minor units, added per currency and never converted. An amount that is missing, negative or above
//    `maxMinor`, or whose currency isn't three capital letters, is counted in `unknownCosts` and added nowhere.
//  - Spent and planned are never added together. What is left compares spent with a budget in the same currency only.
//

import Foundation

/// One task: a list item of the project.
nonisolated struct ProjectTask: Equatable, Sendable {
    var id: String
    var isDone = false
    var isCrossedOut = false
    /// A tick waits for an admin's approval (`tick_pending_by`).
    var isWaiting = false
    var assigneeID: String?
    var assigneeName: String?
    /// `due_at` in whole seconds since 1970.
    var due: Int64?
    var sortOrder = 0
}

/// One known cost of the project: a bill, an expense or a task's price.
nonisolated struct ProjectCost: Equatable, Sendable {
    enum Kind: String, Sendable { case spent, planned }
    /// The record's id. A record that comes twice (its list is linked in two roles) counts once.
    var id: String
    var kind: Kind
    /// Nil when the record has no amount, or one without a currency (a list item's plain `price`).
    var minor: Int64?
    var currency: String?
}

nonisolated struct ProjectBudget: Equatable, Sendable {
    var minor: Int64
    var currency: String
}

nonisolated struct ProjectSummary: Encodable, Equatable, Sendable {
    struct NextStep: Encodable, Equatable, Sendable {
        enum Whose: String, Encodable, Sendable { case mine, unassigned, someoneElse }
        enum When: String, Encodable, Sendable { case overdue, today, later, undated }
        var taskID: String
        var whose: Whose
        var when: When
    }

    struct Progress: Encodable, Equatable, Sendable {
        var done: Int
        var total: Int
        /// Ticks waiting for approval, among the tasks that aren't done.
        var waiting: Int
    }

    struct Person: Encodable, Equatable, Sendable {
        /// Nil for someone known only by name.
        var id: String?
        var name: String?
        var isMe: Bool
        var done: Int
        /// Not done, waiting ones included.
        var open: Int
        var overdue: Int
    }

    struct Money: Encodable, Equatable, Sendable {
        var currency: String
        var spent: Int64
        var planned: Int64
    }

    /// The budget against what was spent in its currency. `left` below zero is over budget.
    struct Budget: Encodable, Equatable, Sendable {
        var minor: Int64
        var currency: String
        var spent: Int64
        var left: Int64
    }

    var nextStep: NextStep?
    var progress: Progress
    /// Me first, then by name, then by id. Only people with a task that counts.
    var people: [Person]
    /// Tasks not done that nobody has.
    var unassigned: Int
    /// By currency code.
    var money: [Money]
    var budget: Budget?
    var unknownCosts: Int
    /// Links whose target this person can't open. Their costs can't be in `money`.
    var privateLinks: Int
    /// Some costs are unknown or private, or were spent in another currency than the budget: say so beside any figure.
    var isMoneyPartial: Bool

    /// The most one amount can be: bills' limit and the server's CHECKs.
    static let maxMinor: Int64 = 1_000_000_000

    /// `linkStates` are the `state` values of `clearlist_project_links`; an unknown one reads as private.
    static func make(me: String?, now: Int64, startOfTomorrow: Int64, tasks: [ProjectTask], costs: [ProjectCost],
                     budget: ProjectBudget?, linkStates: [String]) -> ProjectSummary {
        let counted = tasks.filter { $0.isDone || !$0.isCrossedOut }.sorted { ($0.sortOrder, $0.id) < ($1.sortOrder, $1.id) }
        let notDone = counted.filter { !$0.isDone }
        let privateLinks = linkStates.filter { $0 != "open" && $0 != "gone" }.count
        let (money, unknownCosts) = totals(of: costs)
        let budget = budget.flatMap { isKnown($0.minor, $0.currency) && $0.minor > 0 ? $0 : nil }.map { budget in
            let spent = money.first { $0.currency == budget.currency }?.spent ?? 0
            return Budget(minor: budget.minor, currency: budget.currency, spent: spent, left: budget.minor - spent)
        }
        return ProjectSummary(
            nextStep: nextStep(me: me, now: now, startOfTomorrow: startOfTomorrow, open: notDone.filter { !$0.isWaiting }),
            progress: Progress(done: counted.count - notDone.count, total: counted.count, waiting: notDone.filter(\.isWaiting).count),
            people: people(me: me, now: now, tasks: counted),
            unassigned: notDone.filter { owner(of: $0) == nil }.count,
            money: money, budget: budget, unknownCosts: unknownCosts, privateLinks: privateLinks,
            isMoneyPartial: unknownCosts > 0 || privateLinks > 0 || (budget != nil && money.contains { $0.currency != budget?.currency && $0.spent > 0 }))
    }

    // MARK: - Tasks

    private enum Owner: Hashable { case id(String), name(String) }

    private static func owner(of task: ProjectTask) -> Owner? {
        if let id = task.assigneeID, !id.isEmpty { return .id(id) }
        return trimmed(task.assigneeName).map(Owner.name)
    }

    private static func trimmed(_ name: String?) -> String? {
        guard let name = name?.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping, !name.isEmpty else { return nil }
        return name
    }

    /// `open` is in list order.
    private static func nextStep(me: String?, now: Int64, startOfTomorrow: Int64, open: [ProjectTask]) -> NextStep? {
        func whose(_ task: ProjectTask) -> NextStep.Whose {
            guard let owner = owner(of: task) else { return .unassigned }
            return me.map(Owner.id) == owner ? .mine : .someoneElse
        }
        let ranked = open.enumerated().map { (index: $0.offset, task: $0.element, whose: whose($0.element)) }
        let first = ranked.min { l, r in
            let lElse = l.whose == .someoneElse, rElse = r.whose == .someoneElse
            if lElse != rElse { return rElse }
            let lDue = l.task.due ?? .max, rDue = r.task.due ?? .max
            if lDue != rDue { return lDue < rDue }
            if l.whose != r.whose { return l.whose == .mine }
            return l.index < r.index
        }
        return first.map { first in
            let when: NextStep.When = first.task.due.map { $0 < now ? .overdue : $0 < startOfTomorrow ? .today : .later } ?? .undated
            return NextStep(taskID: first.task.id, whose: first.whose, when: when)
        }
    }

    /// `tasks` is in list order. A person's name is the first one their tasks carry.
    private static func people(me: String?, now: Int64, tasks: [ProjectTask]) -> [Person] {
        var found: [Owner: Person] = [:]
        for task in tasks {
            guard let owner = owner(of: task) else { continue }
            var id: String?
            if case .id(let value) = owner { id = value }
            var person = found[owner] ?? Person(id: id, name: nil, isMe: id != nil && id == me, done: 0, open: 0, overdue: 0)
            person.name = person.name ?? trimmed(task.assigneeName)
            if task.isDone { person.done += 1 } else {
                person.open += 1
                if let due = task.due, due < now, !task.isWaiting { person.overdue += 1 }
            }
            found[owner] = person
        }
        // Unicode scalar order, the same in Kotlin (code points): not a locale's, which differs between phones.
        func key(_ text: String?) -> [UInt32] { (text ?? "\u{10FFFF}").unicodeScalars.map(\.value) }
        return found.values.sorted { l, r in
            if l.isMe != r.isMe { return l.isMe }
            let lName = key(l.name), rName = key(r.name)
            if lName != rName { return lName.lexicographicallyPrecedes(rName) }
            return key(l.id).lexicographicallyPrecedes(key(r.id))
        }
    }

    // MARK: - Money

    private static func isKnown(_ minor: Int64?, _ currency: String?) -> Bool {
        guard let minor, let currency else { return false }
        return (0...maxMinor).contains(minor) && currency.utf8.count == 3 && currency.utf8.allSatisfy { (65...90).contains($0) }
    }

    private static func totals(of costs: [ProjectCost]) -> (money: [Money], unknown: Int) {
        var seen = Set<String>(), unknown = 0, byCurrency: [String: Money] = [:]
        for cost in costs where seen.insert("\(cost.kind.rawValue) \(cost.id)").inserted {
            guard isKnown(cost.minor, cost.currency), let minor = cost.minor, let currency = cost.currency else { unknown += 1; continue }
            var money = byCurrency[currency] ?? Money(currency: currency, spent: 0, planned: 0)
            switch cost.kind {
            case .spent: money.spent += minor
            case .planned: money.planned += minor
            }
            byCurrency[currency] = money
        }
        return (byCurrency.values.sorted { $0.currency < $1.currency }, unknown)
    }
}
