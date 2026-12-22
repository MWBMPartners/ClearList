//
//  ModelsProject.swift
//  Clearlist
//
//  A project is a list whose `layout` is "project"; its items are its tasks (ClearList V2,
//  docs/clearlist-v2/ARCHITECTURE.md A5; wire: android/docs/API_CONTRACT.md §14). Here: its type and budget, the links a
//  personal project keeps on the device, the edits a person makes, and what `ProjectSummary` is worked out from.
//
//  Words are OWNER REVIEW.
//

import Foundation
import SwiftData

nonisolated enum ProjectLayout {
    static let project = "project"
    /// Links one project holds (the server's `too_many`).
    static let maxLinks = 50
}

/// `project_type`. Nil, or a value this build doesn't know, reads as general; an unknown one is kept.
nonisolated enum ProjectType: String, CaseIterable, Identifiable, Sendable {
    case general, trip
    case dinnerParty = "dinner_party"
    case mealPlan = "meal_plan"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .general: "General"
        case .trip: "Trip"
        case .dinnerParty: "Dinner party"
        case .mealPlan: "Meal plan"
        }
    }

    var emoji: String {
        switch self {
        case .general: "📋"
        case .trip: "🧳"
        case .dinnerParty: "🍽️"
        case .mealPlan: "🥘"
        }
    }

    /// Tasks offered one at a time; none is added until the person accepts it.
    var suggestedTasks: [String] {
        switch self {
        case .general, .trip: []
        case .dinnerParty: ["Invite guests", "Ask about diets and allergies", "Plan the menu", "Shop for food and drink",
                            "Tidy up and set the table", "Cook"]
        case .mealPlan: ["Choose meals for the week", "Check what's in the cupboard", "Write the shopping list", "Shop",
                         "Prepare ahead"]
        }
    }
}

/// `project_links.role`. An unknown one reads as other.
nonisolated enum ProjectRole: String, CaseIterable, Identifiable, Sendable, Codable {
    case menu, shopping, preparation, responsibilities, expenses, itinerary, other

    var id: String { rawValue }
    var title: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }
    init(wire: String?) { self = wire.flatMap(ProjectRole.init(rawValue:)) ?? .other }
}

/// A link a personal project keeps on the device until it is shared: ids only, never a name.
nonisolated struct LocalProjectLink: Codable, Equatable, Identifiable, Sendable {
    enum Kind: String, Codable, Sendable { case list, recipe }
    var id = UUID()
    var role: ProjectRole
    var kind: Kind
    var target: UUID
}

extension ClearList {
    var isProject: Bool { layout == ProjectLayout.project && parentListID == nil }
    /// It has a project type and another layout: an older app turned it into something else.
    var wasProject: Bool { layout != ProjectLayout.project && projectType != nil }
    var projectKind: ProjectType { projectType.flatMap(ProjectType.init(rawValue:)) ?? .general }

    /// The project's own budget (`budget` is a list's, which has no currency). Both columns or neither.
    var projectBudget: ProjectBudget? {
        get {
            guard let minor = projectBudgetMinor, let currency = projectBudgetCurrency else { return nil }
            return ProjectBudget(minor: Int64(minor), currency: currency)
        }
        set {
            if projectBudgetMinor != newValue.map({ Int($0.minor) }) { projectBudgetMinor = newValue.map { Int($0.minor) } }
            if projectBudgetCurrency != newValue?.currency { projectBudgetCurrency = newValue?.currency }
        }
    }

    var localProjectLinks: [LocalProjectLink] {
        get { projectLinksData.flatMap { try? JSONDecoder().decode([LocalProjectLink].self, from: $0) } ?? [] }
        set {
            let data = newValue.isEmpty ? nil : try? JSONEncoder().encode(newValue)
            if projectLinksData != data { projectLinksData = data }
        }
    }

    /// What a project can point to: a list or a trip, not a group, a project or a template.
    var canBeProjectTarget: Bool { !isProject && !isGroup && !isTemplate && !isArchived && parentListID == nil }
}

@MainActor
enum ProjectEdits {
    /// A new personal project. The caller saves, and moves it into a group with the engine's `moveList`.
    @discardableResult
    static func create(name: String, type: ProjectType, date: Date?, budget: ProjectBudget?, in context: ModelContext) -> ClearList {
        let project = ClearList(name: name.trimmingCharacters(in: .whitespacesAndNewlines), emoji: type.emoji, listType: .general,
                                accentColorHex: "#5856D6")
        project.layout = ProjectLayout.project
        project.projectType = type.rawValue
        project.eventDate = date
        project.projectBudget = budget
        AccountDataMigration.bindNewPersonalList(project)
        context.insert(project)
        return project
    }

    /// Whether this person can turn `list` back into the project it was: theirs, on its own, with nothing filed in it.
    static func canRestore(_ list: ClearList, among lists: [ClearList]) -> Bool {
        list.wasProject && list.parentListID == nil && !list.isGroup && !list.isArchived && !list.isTemplate
            && (!list.isSharedRemotely || list.shareRole == "owner") && !lists.contains { $0.parentListID == list.id }
    }

    static func restore(_ list: ClearList) {
        list.layout = ProjectLayout.project
        list.markAsUpdated()
    }

    /// The budget as typed, in whole minor units of `currency`; nil when it isn't a positive amount within the bound.
    static func budgetMinor(_ text: String, currency: String, locale: Locale = .current) -> Int64? {
        guard CurrencyFormat.parseInput(text, locale: locale) != nil else { return nil }
        let plain = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: locale.decimalSeparator ?? ".", with: ".")
        guard var amount = Decimal(string: plain, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        amount *= pow(Decimal(10), MinorUnits.exponent(currency))
        var rounded = Decimal()
        NSDecimalRound(&rounded, &amount, 0, .plain)
        guard rounded >= 1, rounded <= Decimal(ProjectSummary.maxMinor) else { return nil }
        return NSDecimalNumber(decimal: rounded).int64Value
    }

    /// The amount as the budget field shows it for editing.
    static func budgetText(_ budget: ProjectBudget, locale: Locale = .current) -> String {
        let value = Decimal(budget.minor) / pow(Decimal(10), MinorUnits.exponent(budget.currency))
        return NSDecimalNumber(decimal: value).description(withLocale: locale)
    }
}

// MARK: - What the summary is worked out from

@MainActor
enum ProjectFacts {
    /// The project's tasks. A household person marked as "me" counts as `me`: their name alone would read as someone else.
    static func tasks(of project: ClearList, people: [AssignablePerson], me: String?) -> [ProjectTask] {
        let mine = Set(people.filter(\.isMe).map(\.id))
        return ListViewSafety.uniqueByID(project.items).map { item in
            let isMine = item.assigneeKey.map(mine.contains) ?? false
            return ProjectTask(
                id: item.id.uuidString.lowercased(), isDone: item.isChecked, isCrossedOut: item.isCrossedOut,
                isWaiting: item.isTickPending, assigneeID: isMine ? (me ?? "me") : item.assignedToUserID?.lowercased(),
                assigneeName: item.assignedTo, due: item.dueDate.map { Int64($0.timeIntervalSince1970) }, sortOrder: item.sortOrder)
        }
    }

    /// Bills are spent; a task's or a plan's price is planned. `lists`: the project and every linked list and trip stop.
    static func costs(lists: [ClearList], bills: (ClearList) -> [BillSnapshot]) -> [ProjectCost] {
        var counted: Set<UUID> = []   // an item shown in two of these lists is one cost (V2 A12)
        return lists.flatMap { list in
            let spent = bills(list).map { bill in
                ProjectCost(id: bill.id.uuidString.lowercased(), kind: .spent, minor: bill.result?.total, currency: bill.currency)
            }
            let planned: [ProjectCost] = list.items.compactMap { row in
                let item = row.priced
                guard !row.isCrossedOut, item.costMinor != nil || item.estimatedPrice != nil,
                      counted.insert(item.id).inserted else { return nil }
                return ProjectCost(id: item.id.uuidString.lowercased(), kind: .planned,
                                   minor: item.costMinor.map(Int64.init), currency: item.costMinor == nil ? nil : item.currency)
            }
            return spent + planned
        }
    }
}
