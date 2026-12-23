//
//  ServicesDinnerPlanWriter.swift
//  Clearlist
//
//  Reads a dinner party into the review sheet and saves it (ClearList V2 G5). Dishes and preparation are the project's
//  own items (🍽️ marks a dish), shopping is a linked list, the budget and date are the project's.
//
//  Saved together or not at all: the one step that needs the server (linking a new shopping list to a shared project)
//  goes first, while there is nothing to take back but an empty list; everything else is one `save()`, rolled back if
//  it fails. Nothing is removed here. Words are OWNER REVIEW.
//

import Foundation
import SwiftData

struct DinnerSaveError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

@MainActor
struct DinnerPlanWriter {
    let context: ModelContext
    var engine: SharedListSyncEngine = .shared
    /// Tests stand in a save that fails.
    var commit: @MainActor (ModelContext) throws -> Void = { try $0.save() }

    static let dishEmoji = "🍽️"
    static let jobEmoji = "⏲️"

    struct Saved {
        let project: ClearList
        /// What the person should know: what others see, or what couldn't be taken back.
        var notice: String?
    }

    private var store: ProjectLinkStore { engine.projectLinks }

    private func items(_ list: ClearList) -> [ListItem] {
        ListViewSafety.uniqueByID(list.orderedItems).filter { ListViewSafety.isAvailable($0, in: context) && !$0.isCrossedOut }
    }

    /// The project's shopping list: the first linked one this person can open and change.
    func shoppingList(of project: ClearList) -> ClearList? {
        var ids = project.localProjectLinks.filter { $0.role == .shopping && $0.kind == .list }.map(\.target)
        ids += (store.links[project.id]?.links ?? []).filter { $0.role == .shopping && $0.state == .open }.compactMap(\.targetID)
        for id in ids {
            if let list = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })))?.first,
               ListViewSafety.isAvailable(list, in: context), list.isVisibleToCurrentAccount, !list.isArchived, !list.isSharedViewer {
                return list
            }
        }
        return nil
    }

    // MARK: - Reading

    func draft(of project: ClearList?) -> DinnerDraft {
        guard let project else { return DinnerDraft(currency: CurrencyFormat.currencyCode) }
        var draft = DinnerDraft(currency: project.projectBudget?.currency ?? CurrencyFormat.currencyCode)
        draft.title = project.name
        draft.budgetMinor = project.projectBudget?.minor
        if let date = project.eventDate {
            draft.day = TripTime.localDate(date, zone: .current)
            draft.time = Self.clock(date)
        }
        let dinner = draft.day.flatMap(AskDays.date(day:))
        for item in items(project) {
            let id = item.id.uuidString.lowercased()
            if item.emoji == Self.dishEmoji {
                draft.dishes.append(.init(id: id, saved: true, name: item.name, who: item.assigneeKey))
                continue
            }
            var job = DinnerDraft.Job(id: id, saved: true, name: item.name, who: item.assigneeKey)
            if let due = item.dueDate, let dinner, let day = AskDays.date(day: TripTime.localDate(due, zone: .current)),
               let before = AskDays.calendar.dateComponents([.day], from: day, to: dinner).day, (0...DinnerPlan.maxDaysBefore).contains(before) {
                job.daysBefore = before
                job.time = Self.clock(due)
            }
            draft.jobs.append(job)
        }
        if let list = shoppingList(of: project) {
            draft.shopping = items(list).filter { !$0.isChecked }.map { item in
                DinnerDraft.Buy(id: item.id.uuidString.lowercased(), saved: true, name: item.name,
                                priceMinor: item.currency == draft.currency ? item.costMinor.map(Int64.init) : nil)
            }
        }
        return draft
    }

    private static func clock(_ date: Date) -> String {
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    private static func instant(day: String, time: String, daysBefore: Int = 0) -> Date? {
        guard let noon = AskDays.date(day: day), let moved = AskDays.calendar.date(byAdding: .day, value: -daysBefore, to: noon) else { return nil }
        let parts = time.split(separator: ":").compactMap { Int($0) }
        guard parts.count == 2 else { return nil }
        return TripTime.instant(day: AskDays.wireDay(moved), minute: parts[0] * 60 + parts[1], zone: .current)
    }

    // MARK: - Saving

    static let nothingSaved = "Nothing was saved."

    /// `original` is what `draft(of:)` read when the sheet opened; `project` nil makes a new dinner party.
    func save(_ draft: DinnerDraft, from original: DinnerDraft, project: ClearList?, people: [AssignablePerson]) async throws -> Saved {
        guard DinnerPlan.problems(draft).isEmpty else { throw DinnerSaveError(message: Self.nothingSaved) }
        let changes = DinnerPlan.changes(from: original, to: draft)
        let needsShopping = !changes.shopping.isEmpty
        var existing = project.flatMap { shoppingList(of: $0) }
        try check(changes, project: project, list: existing)
        // What was already waiting to be saved is saved on its own, so a rollback takes back only this.
        try context.save()

        var made: ClearList?
        var linked: UUID?
        if let project, store.isShared(project), needsShopping, existing == nil {
            let list = newShoppingList(draft)
            try context.save()
            do {
                let link = try await store.add(list: list, role: .shopping, to: project)
                linked = link ?? store.links[project.id]?.links.first { $0.targetID == list.id }?.id
            } catch {
                await discard(list)
                throw DinnerSaveError(message: "\(Self.nothingSaved) \(error.localizedDescription)")
            }
            existing = list
            made = list
        }

        do {
            // It may have changed while the server was asked.
            try check(changes, project: project, list: existing)
            let saved = try apply(draft, changes, project: project, list: existing, people: people)
            var notes: [String] = []
            if store.isShared(saved) {
                notes.append("Others on this project see these changes as they sync, and they can't be taken back from here.")
                if made != nil { notes.append("The new shopping list is only yours until you share it.") }
            }
            return Saved(project: saved, notice: notes.isEmpty ? nil : notes.joined(separator: " "))
        } catch {
            var message = Self.nothingSaved
            if let made, let project {
                var unlinked = false
                if let linked { unlinked = (try? await store.remove(link: linked, from: project)) != nil }
                if !unlinked { message = "The dinner party wasn't saved. An empty shopping list, \(made.name), stays linked to the project." }
                if unlinked { await discard(made) }
            }
            throw DinnerSaveError(message: message)
        }
    }

    private func discard(_ list: ClearList) async {
        let id = list.id.uuidString
        // Its backup row, if the upload got that far.
        if SupabaseManager.shared.isAuthenticated { try? await SupabaseManager.shared.softDeleteList(id: id) }
        guard !list.isDeleted else { return }
        context.delete(list)
        try? context.save()
    }

    private func check(_ changes: DinnerPlan.Changes, project: ClearList?, list: ClearList?) throws {
        func refuse(_ why: String) -> DinnerSaveError { DinnerSaveError(message: "\(Self.nothingSaved) \(why)") }
        if let project {
            guard ListViewSafety.isAvailable(project, in: context) else { throw refuse("This project isn't there any more.") }
            guard !project.isSharedViewer else { throw refuse("You can only view this project.") }
            guard changes.dishes.isEmpty && changes.jobs.isEmpty || engine.canAdd(to: project) else {
                throw refuse("This project's rules don't let you add to it.")
            }
            let links = changes.dishes.filter { $0.recipeID != nil }.count + (list == nil && !changes.shopping.isEmpty ? 1 : 0)
            guard project.localProjectLinks.count + links <= ProjectLayout.maxLinks else {
                throw refuse(ProjectWire.message(for: .tooMany))
            }
        }
        if let list, !changes.shopping.isEmpty {
            guard ListViewSafety.isAvailable(list, in: context), !list.isSharedViewer, engine.canAdd(to: list) else {
                throw refuse("You can't add to \(list.name).")
            }
        }
    }

    private func newShoppingList(_ draft: DinnerDraft) -> ClearList {
        let name = "Shopping for \(draft.title.trimmingCharacters(in: .whitespacesAndNewlines))"
        let list = ClearList(name: ServerBounds.text(name, limit: ServerBounds.nameLength), listType: .grocery)
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        return list
    }

    /// Every change in one `save()`. Nothing is awaited between the first change and the save.
    private func apply(_ draft: DinnerDraft, _ changes: DinnerPlan.Changes, project: ClearList?, list existing: ClearList?,
                       people: [AssignablePerson]) throws -> ClearList {
        func name(_ text: String) -> String {
            ServerBounds.text(text.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
        }
        let date = draft.day.flatMap { Self.instant(day: $0, time: draft.time ?? "12:00") }
        let budget = draft.budgetMinor.map { ProjectBudget(minor: $0, currency: draft.currency) }
        var added: [(ListItem, ClearList)] = []
        var assigned: [(ListItem, ClearList)] = []
        var changed: [(ListItem, ClearList)] = []

        // Before anything of theirs changes: see `undoUnsaved`.
        _ = (project?.items.count, existing?.items.count)
        let target = project ?? ProjectEdits.create(name: name(draft.title), type: .dinnerParty, date: date, budget: budget, in: context)
        if project != nil {
            if changes.title { target.name = name(draft.title) }
            if changes.date { target.eventDate = date }
            if changes.budget { target.projectBudget = budget }
            if changes.title || changes.date || changes.budget { target.markAsUpdated() }
        }

        func add(_ text: String, emoji: String, to list: ClearList, order: inout Int, quantity: Double = 1, unit: String = "each",
                 category: AisleCategory = .other) -> ListItem {
            let item = ListItem(name: name(text), emoji: emoji, quantity: quantity, unit: unit, category: category, sortOrder: order)
            order += 1
            context.insert(item)
            list.addItem(item)
            added.append((item, list))
            return item
        }
        func give(_ who: String?, _ item: ListItem, _ list: ClearList) {
            guard let person = people.first(where: { $0.id == who }) else { return }
            item.assign(to: person)
            assigned.append((item, list))
        }

        var order = target.nextSortOrder
        var links = target.localProjectLinks
        for dish in changes.dishes {
            give(dish.who, add(dish.name, emoji: Self.dishEmoji, to: target, order: &order), target)
            // A link to the person's own recipe stays on this device until the project page sends it: it shares nothing.
            if let recipe = dish.recipeID.flatMap(UUID.init(uuidString:)), !links.contains(where: { $0.target == recipe }) {
                links.append(LocalProjectLink(role: .menu, kind: .recipe, target: recipe))
            }
        }
        for job in changes.jobs {
            let item = add(job.name, emoji: Self.jobEmoji, to: target, order: &order)
            if let day = draft.day, let time = job.time { item.dueDate = Self.instant(day: day, time: time, daysBefore: job.daysBefore) }
            give(job.who, item, target)
        }

        var list = existing
        if list == nil && !changes.shopping.isEmpty {
            let new = newShoppingList(draft)
            list = new
            links.append(LocalProjectLink(role: .shopping, kind: .list, target: new.id))
        }
        if target.localProjectLinks != links { target.localProjectLinks = links }
        if let list {
            var order = list.nextSortOrder
            for line in changes.shopping {
                let typed = TypedAmount.parse(line.name.trimmingCharacters(in: .whitespacesAndNewlines))
                let style = CustomEmojiService.listItemStyle(typed?.name ?? line.name, in: context)
                let item = add(typed?.name ?? line.name, emoji: style.emoji, to: list, order: &order,
                               quantity: typed.map { ServerBounds.quantity($0.quantity) } ?? 1, unit: typed?.unit ?? "each",
                               category: style.category)
                if let price = line.priceMinor { item.costMinor = Int(price); item.currency = draft.currency }
            }
        }

        let dishes = Set(draft.dishes.map(\.id))
        for edit in changes.edits {
            let owner = draft.shopping.contains { $0.id == edit.id } ? list : target
            guard let owner, let item = items(owner).first(where: { $0.id.uuidString.lowercased() == edit.id }) else {
                context.undoUnsaved()
                throw DinnerSaveError(message: Self.nothingSaved)
            }
            if let new = edit.name { item.name = name(new) }
            if edit.setsDue {
                item.dueDate = edit.due.flatMap { due in draft.day.flatMap { Self.instant(day: $0, time: due.time, daysBefore: due.daysBefore) } }
            }
            if edit.setsPrice {
                item.costMinor = edit.priceMinor.map(Int.init)
                item.currency = edit.priceMinor == nil ? nil : draft.currency
            }
            // A renamed dish keeps its mark.
            if dishes.contains(edit.id), item.emoji != Self.dishEmoji { item.emoji = Self.dishEmoji }
            if edit.setsWho {
                item.assign(to: people.first { $0.id == edit.who })
                assigned.append((item, owner))
            } else {
                changed.append((item, owner))
            }
            owner.markAsUpdated()
        }

        do { try commit(context) } catch {
            context.undoUnsaved()
            throw error
        }
        // Saved: now the others are told.
        for (item, list) in added { engine.itemAdded(item, in: list) }
        for (item, list) in assigned { engine.itemAssigned(item, in: list) }
        for (item, list) in changed where list.isSharedRemotely { engine.pushItem(item, listID: list.id) }
        return target
    }
}
