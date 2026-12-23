//
//  ServicesAskActions.swift
//  Clearlist
//
//  Ask ClearList's hands on this device (ClearList V2 P5-1): what `NativeCommand` and `AskContext` are told, and the
//  changes a person accepts, each through the app's ordinary commands with their permission checks, each with an
//  undo that leaves newer edits alone. Nothing here deletes anything the person didn't just add, shares, invites,
//  pays or sends a message, and nothing here talks to a model.
//
//  Android: `core/data` (to be written).
//

import Foundation
import SwiftData

/// What was changed, and how to take it back.
struct AskChange {
    var message: String
    /// The list it is on, to open.
    var listID: UUID?
    /// Says what it did. Nil when there is no undo.
    var undo: (@MainActor () -> String)?
    /// A reminder was set: ask for notifications.
    var needsNotifications = false
}

enum AskApplied {
    case done(AskChange)
    /// Nothing was changed, and why.
    case closed(String)
}

@MainActor
struct AskActions {
    let context: ModelContext
    var smartSuggestions = true
    var now: @MainActor () -> Date = { Date() }
    var syncEngine: SharedListSyncEngine = .shared
    /// The account's private lists (A13).
    var listAbout: ListAboutReader = .shared

    // MARK: - Records

    /// Every list, trip, stop, group and project this account can see that isn't archived or a template.
    var lists: [ClearList] {
        let all = ((try? context.fetch(FetchDescriptor<ClearList>())) ?? []).filter {
            ListViewSafety.isAvailable($0, in: context) && $0.isVisibleToCurrentAccount && !$0.isTemplate
        }
        let live = Set(all.filter { $0.isEverydayList }.map(\.id))
        return ClearList.inHomeOrder(Array(TripTree.index(all.filter { $0.isEverydayList || ($0.parentListID != nil && live.contains($0.treeRootID)) }).values))
    }

    private var recipes: [Recipe] {
        ((try? context.fetch(FetchDescriptor<Recipe>(sortBy: [SortDescriptor(\.name)]))) ?? [])
            .filter { ListViewSafety.isAvailable($0, in: context) && ($0.list.map { $0.isVisibleToCurrentAccount } ?? true) }
    }

    func items(of list: ClearList) -> [ListItem] {
        ListViewSafety.uniqueByID(list.items).filter { ListViewSafety.isAvailable($0, in: context) }
            .sorted { $0.sortOrder != $1.sortOrder ? $0.sortOrder < $1.sortOrder : $0.id.sortsBefore($1.id) }
    }

    static func id(_ uuid: UUID) -> String { uuid.uuidString.lowercased() }

    func list(_ id: String?) -> ClearList? {
        guard let id = id.flatMap(UUID.init(uuidString:)) else { return nil }
        return lists.first { $0.id == id }
    }

    func item(_ id: String?) -> (item: ListItem, list: ClearList)? {
        guard let id = id.flatMap(UUID.init(uuidString:)) else { return nil }
        for list in lists {
            if let item = items(of: list).first(where: { $0.id == id }) { return (item, list) }
        }
        return nil
    }

    static func kind(of list: ClearList) -> NativeCommand.Kind {
        if list.isGroup { return .group }
        if list.isTripNode { return .trip }
        if list.isProject { return .project }
        return .list
    }

    func canEdit(_ list: ClearList) -> Bool { !list.isSharedViewer }

    private func days(of list: ClearList, in all: [ClearList]) -> (first: String?, last: String?) {
        let days = list.isStop || !list.isTripNode ? TripTree.days(of: list, in: all) : TripTree.tripDays(rootID: list.id, in: all)
        return (days.first, days.last)
    }

    // MARK: - What the engines are told

    func commandInput(_ text: String, defaultListID: UUID?, locale: Locale = .current, timeZone: TimeZone = .current) -> NativeCommand.Input {
        let all = lists
        var input = NativeCommand.Input(text: text, now: now(), timeZone: timeZone, locale: locale)
        input.firstWeekday = Calendar.current.firstWeekday
        input.defaultListID = defaultListID.map(Self.id)
        for list in all where !list.isStop {
            let kind = Self.kind(of: list)
            let span = kind == .trip || kind == .project ? days(of: list, in: all) : (nil, nil)
            input.targets.append(.init(id: Self.id(list.id), name: list.name, kind: kind, listType: list.listType,
                                       canEdit: kind == .list ? CompanionInboxApplier.mayFile(into: list) : canEdit(list),
                                       start: span.0, end: span.1))
        }
        input.targets += recipes.map {
            .init(id: Self.id($0.id), name: $0.name, kind: .recipe, servings: $0.servings.flatMap(Self.leadingNumber))
        }
        input.items = all.flatMap { list in
            items(of: list).map { .init(id: Self.id($0.id), name: $0.name, listID: Self.id(list.id), done: $0.isChecked) }
        }
        return input
    }

    private static func leadingNumber(_ text: String) -> Int? {
        Int(text.drop { !$0.isNumber }.prefix { $0.isNumber })
    }

    func contextInput(_ question: String, pickedIDs: [String] = []) -> AskContext.Input {
        let all = lists
        var input = AskContext.Input(question: question, pickedIDs: pickedIDs)
        let unread = !listAbout.locksKnown
        for list in all {
            let kind: AskContext.Kind = switch Self.kind(of: list) {
            case .group: .group
            case .trip: .trip
            case .project: .project
            default: .list
            }
            let span = kind == .trip || kind == .project ? days(of: list, in: all) : (nil, nil)
            let zone = list.isTripNode ? TripTree.zone(of: list, in: all) : TimeZone.current
            var place = AskContext.Place(id: Self.id(list.id), kind: kind, name: list.name, revision: revision(of: list),
                                         shared: list.isSharedRemotely, parentID: list.parentListID.map(Self.id),
                                         start: span.0, end: span.1, destination: list.eventPlace)
            place.items = items(of: list).map { item in
                AskContext.Item(id: Self.id(item.id), name: item.name, revision: revision(of: item), done: item.isChecked,
                                due: item.dueDate.map { TripTime.localDate($0, zone: .current) }, day: item.dayDate,
                                time: item.startAt.map { Self.clock($0, zone: zone) }, assignee: item.assignedTo,
                                note: item.notes, price: Self.price(item), bookingRef: item.bookingRef, address: item.placeAddress)
            }
            if list.isSharedRemotely {
                place.people = people(for: list).compactMap { person in person.userID.map { AskContext.Person(id: $0.lowercased(), name: person.name) } }
            }
            (place.isPrivate, place.unread) = (listAbout.isPrivate(list), unread)
            input.places.append(place)
        }
        input.places += recipes.map { recipe in
            let lines = (try? JSONDecoder().decode([String].self, from: Data(recipe.ingredientsJSON.utf8))) ?? []
            return AskContext.Place(id: Self.id(recipe.id), kind: .recipe, name: recipe.name, revision: revision(of: recipe),
                                    shared: recipe.list?.isSharedRemotely == true,
                                    isPrivate: recipe.list.map(listAbout.isPrivate) ?? false, unread: unread && recipe.list != nil,
                                    items: lines.enumerated().map { AskContext.Item(id: "\(Self.id(recipe.id)):\($0.offset)", name: $0.element) })
        }
        return input
    }

    func people(for list: ClearList) -> [AssignablePerson] {
        let household = (try? context.fetch(FetchDescriptor<HouseholdMember>())) ?? []
        return ListAssignments.people(for: list, members: syncEngine.members(of: list.id), household: household,
                                      myUserID: syncEngine.myUserIDForRules, myName: syncEngine.myName)
    }

    private static func clock(_ date: Date, zone: TimeZone) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    /// Decimal text with its currency, as the server writes it (records.ts `amount`). Whole minor units stay whole.
    private static func price(_ item: ListItem) -> String? {
        if let minor = item.costMinor, let currency = item.currency, minor >= 0 {
            let formatter = NumberFormatter()
            formatter.numberStyle = .currency
            formatter.locale = Locale(identifier: "en")
            formatter.currencyCode = currency
            let digits = formatter.maximumFractionDigits
            let text = String(minor)
            let padded = String(repeating: "0", count: max(0, digits + 1 - text.count)) + text
            return "\(digits == 0 ? padded : "\(padded.dropLast(digits)).\(padded.suffix(digits))") \(currency)"
        }
        return item.estimatedPrice.map { String(format: "%.2f", $0) }
    }

    // MARK: - Revisions of what lives on this device

    private static func stamp(_ date: Date?) -> String { date.map { String(Int($0.timeIntervalSince1970)) } ?? "" }

    private func revision(of list: ClearList) -> String {
        AskRevision.make([list.name, list.listType.rawValue, list.layout ?? "", Self.stamp(list.eventDate), Self.stamp(list.eventEndDate),
                          list.eventPlace ?? "", "\(list.reminderEnabled)", Self.stamp(list.reminderDate)])
    }

    private func revision(of item: ListItem) -> String {
        AskRevision.make([item.name, "\(item.isChecked)", "\(item.quantity)", item.unit, item.assignedTo ?? "", item.assignedToUserID ?? "",
                          Self.stamp(item.dueDate), item.dayDate ?? "", Self.stamp(item.startAt), item.notes ?? ""])
    }

    private func revision(of recipe: Recipe) -> String {
        AskRevision.make([recipe.name, recipe.ingredientsJSON, Self.stamp(recipe.updatedAt)])
    }

    /// The revision `bound`'s record has now, or nil when it is gone.
    func revision(of bound: AskBound) -> String? {
        switch bound.type {
        case "item": item(bound.id).map { revision(of: $0.item) }
        case "recipe": recipes.first { Self.id($0.id) == bound.id }.map { revision(of: $0) }
        case "person": "member"
        default: list(bound.id).map { revision(of: $0) }
        }
    }

    // MARK: - What a proposal names

    private static func day(_ date: Date) -> String { date.formatted(date: .abbreviated, time: .shortened) }

    func subject(_ bound: AskBound) -> AskProposalText.Subject? {
        switch bound.type {
        case "item":
            guard let (item, list) = item(bound.id) else { return nil }
            var current = ["state": item.isChecked ? "done" : "not done", "assignee": item.assignedTo ?? "nobody"]
            current["reminder"] = item.dueDate.map { "due \(Self.day($0))" }
            return .init(name: item.name, list: list.name, current: current)
        case "recipe":
            return recipes.first { Self.id($0.id) == bound.id }.map { .init(name: $0.name) }
        case "person":
            for list in lists where list.isSharedRemotely {
                if let person = people(for: list).first(where: { $0.userID?.lowercased() == bound.id }) { return .init(name: person.name) }
            }
            return nil
        default:
            let all = lists
            guard let list = list(bound.id) else { return nil }
            let span = days(of: list, in: all)
            var current = ["title": list.name]
            current["destination"] = list.eventPlace
            current["start_day"] = span.first
            current["end_day"] = span.last
            if list.reminderEnabled, let date = list.reminderDate { current["reminder"] = Self.day(date) }
            return .init(name: list.name, current: current)
        }
    }

    // MARK: - Changes

    private func save() { try? context.save() }

    /// Items onto a list the person may add to. `typed`: their own words, so "Your Items" learns them.
    func add(_ names: [NativeCommand.NewItem], to list: ClearList, typed: Bool) -> AskApplied {
        guard CompanionInboxApplier.mayFile(into: list), ListViewSafety.isAvailable(list, in: context) else {
            return .closed(AskStep.from(state: "read_only").closedMessage)
        }
        let added = names.compactMap { insert($0, into: list, typed: typed) }
        guard !added.isEmpty else { return .closed("Nothing was added.") }
        return .done(self.added(added, to: list))
    }

    private func insert(_ new: NativeCommand.NewItem, into list: ClearList, typed: Bool) -> ListItem? {
        ListDetailView.insertItem(named: new.name, into: list,
                                  quantity: new.quantity == 1 && new.unit == "each" ? nil : (ServerBounds.quantity(new.quantity), new.unit),
                                  smartSuggestions: smartSuggestions, learnsCustomItem: typed, in: context)
    }

    // OWNER REVIEW.
    private static let changedSince = "It has changed since, so it was left as it is."
    private static let viewOnlyNow = "You can only view this now, so it was left as it is."

    /// What adding `items` changed: the words and the undo, which takes back only what nobody has touched since.
    func added(_ items: [ListItem], to list: ClearList) -> AskChange {
        save()
        let kept = items.map { (id: $0.id, revision: revision(of: $0)) }
        let listID = list.id
        let label = items.count == 1 ? items[0].name : "\(items.count) items"
        // OWNER REVIEW: every message below.
        return AskChange(message: "Added \(label) to \(list.name)", listID: listID) {
            guard let list = self.list(Self.id(listID)) else { return "That list isn't there any more." }
            var left = 0
            for entry in kept {
                guard let item = self.items(of: list).first(where: { $0.id == entry.id }) else { continue }
                guard self.revision(of: item) == entry.revision, self.canEdit(list), self.syncEngine.canRemove(item, from: list) else { left += 1; continue }
                self.syncEngine.itemWillBeDeleted(item, from: list)
                list.removeItem(item)
                self.context.delete(item)
            }
            self.save()
            return left == 0 ? "Undone." : "Partly undone. \(left) changed since, or the rules keep it, so it stays."
        }
    }

    /// Lines as a model wrote them: an amount at the front is read as quick add reads it.
    private func newItems(_ lines: [String], for type: ListType) -> [NativeCommand.NewItem] {
        lines.map { line in
            guard TypedAmount.applies(to: type), let typed = TypedAmount.parse(line) else { return .init(name: line) }
            return .init(name: typed.name, quantity: typed.quantity, unit: typed.unit)
        }
    }

    func mark(itemID: String, done: Bool) -> AskApplied {
        guard let (item, list) = item(itemID) else { return .closed(AskStep.from(state: "not_found").closedMessage) }
        guard item.isChecked != done else { return .closed(AskStep.from(state: "already").closedMessage) }
        guard canEdit(list) else { return .closed(AskStep.from(state: "read_only").closedMessage) }
        let waiting = item.isTickPending
        // A waiting tick is only an admin's to act on.
        if waiting, !syncEngine.itemActor(for: list).isAdmin { return .closed(AskStep.from(state: "read_only").closedMessage) }
        let was = ItemPlaces.states(of: item, in: context)
        guard tick(item, list) else { return .closed(AskStep.from(state: "refused").closedMessage) }
        if !waiting, item.isTickPending {
            save()
            return .done(AskChange(message: "Waiting for an admin to approve \(item.name).", listID: list.id))
        }
        save()
        let name = item.name
        return .done(AskChange(message: "\(done ? "Ticked off" : "Unticked") \(name)", listID: list.id) {
            guard let (item, list) = self.item(itemID), item.isChecked == done else { return Self.changedSince }
            guard self.canEdit(list) else { return Self.viewOnlyNow }
            guard ItemPlaces.undoTick(of: item, was: was, done: done, in: self.context, toggle: { self.tick(item, list, follow: false) })
            else { return AskStep.undone(state: "refused", kept: 0) }
            self.save()
            return "Undone."
        })
    }

    private func tick(_ item: ListItem, _ list: ClearList, follow: Bool = true) -> Bool {
        ListDetailView.toggleTick(item, in: list, actor: syncEngine.itemActor(for: list), engine: syncEngine, context: context,
                                  follow: follow)
    }

    /// A reminder is the item's due date, which this app reminds at; 6 pm when no time was said.
    func remind(itemID: String, day: String, time: String?) -> AskApplied {
        guard let (item, list) = item(itemID) else { return .closed(AskStep.from(state: "not_found").closedMessage) }
        guard canEdit(list) else { return .closed(AskStep.from(state: "read_only").closedMessage) }
        guard let date = Self.date(day: day, time: time), date > now() else { return .closed("That time has passed.") }
        let old = item.dueDate
        setDue(date, item, list)
        return .done(AskChange(message: "Reminder set for \(item.name), \(Self.day(date))", listID: list.id, undo: {
            guard let (item, list) = self.item(itemID), item.dueDate == date else { return Self.changedSince }
            guard self.canEdit(list) else { return Self.viewOnlyNow }
            self.setDue(old, item, list)
            return "Undone."
        }, needsNotifications: true))
    }

    private func setDue(_ date: Date?, _ item: ListItem, _ list: ClearList) {
        item.dueDate = date
        list.markAsUpdated()
        if list.isSharedRemotely { syncEngine.pushItem(item, listID: list.id) }
        save()
    }

    static func date(day: String, time: String?) -> Date? {
        let parts = (time ?? "18:00").split(separator: ":").compactMap { Int($0) }
        guard parts.count == 2 else { return nil }
        return TripTime.instant(day: day, minute: parts[0] * 60 + parts[1], zone: .current)
    }

    /// A list's one-off reminder. A repeating list keeps its schedule.
    private func remind(list: ClearList, day: String, time: String?) -> AskApplied {
        guard canEdit(list) else { return .closed(AskStep.from(state: "read_only").closedMessage) }
        guard Self.kind(of: list) == .list, !list.isRecurring, list.uncheckedCount > 0 else {
            return .closed("Set this reminder on the list itself: it repeats, or has nothing left to tick.")
        }
        guard let date = Self.date(day: day, time: time), date > now() else { return .closed("That time has passed.") }
        let old = (list.reminderEnabled, list.reminderDate, list.reminderHour, list.reminderMinute)
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        setReminder((true, date, parts.hour ?? 18, parts.minute ?? 0), list)
        let id = Self.id(list.id)
        return .done(AskChange(message: "Reminder set for \(list.name), \(Self.day(date))", listID: list.id, undo: {
            guard let list = self.list(id), list.reminderDate == date else { return Self.changedSince }
            guard self.canEdit(list) else { return Self.viewOnlyNow }
            self.setReminder(old, list)
            return "Undone."
        }, needsNotifications: true))
    }

    private func setReminder(_ value: (enabled: Bool, date: Date?, hour: Int, minute: Int), _ list: ClearList) {
        list.reminderEnabled = value.enabled
        list.reminderDate = value.date
        list.reminderHour = value.hour
        list.reminderMinute = value.minute
        list.markAsUpdated()
        save()
        NotificationService.shared.refresh(list)
    }

    private func createList(title: String, lines: [String]) -> AskApplied {
        let list = ClearList(name: ServerBounds.text(title, limit: ServerBounds.nameLength))
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        for new in newItems(lines, for: list.listType) { _ = insert(new, into: list, typed: false) }
        save()
        let id = list.id, made = revision(of: list)
        let madeItems = Dictionary(items(of: list).map { ($0.id, revision(of: $0)) }, uniquingKeysWith: { first, _ in first })
        return .done(AskChange(message: "Created \(list.name)", listID: id) {
            guard let list = self.list(Self.id(id)) else { return AskStep.undone(state: "not_found", kept: 0) }
            guard self.canEdit(list) else { return Self.viewOnlyNow }
            let items = self.items(of: list)
            guard self.revision(of: list) == made, !list.isSharedRemotely, items.count == madeItems.count,
                  items.allSatisfy({ madeItems[$0.id] == self.revision(of: $0) }) else { return Self.changedSince }
            for item in items { self.context.delete(item) }
            self.context.delete(list)
            self.save()
            return "Undone."
        })
    }

    /// A project's own fields a person can change, beyond a list's.
    private func projectStamp(_ project: ClearList) -> String {
        AskRevision.make([revision(of: project), project.emoji, project.projectType ?? "", "\(project.projectBudgetMinor ?? -1)",
                          project.projectBudgetCurrency ?? "", project.parentListID?.uuidString ?? "",
                          "\(project.localProjectLinks.count)"])
    }

    /// A general project, made as the New Project sheet makes one. A project has no note.
    private func createProject(title: String) -> AskApplied {
        let name = ServerBounds.text(title, limit: ServerBounds.nameLength)
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return .closed("A project needs a name.") }
        let project = ProjectEdits.create(name: name, type: .general, date: nil, budget: nil, in: context)
        save()
        let id = project.id, made = projectStamp(project)
        return .done(AskChange(message: "Created the project \(project.name)", listID: id) {
            guard let project = self.list(Self.id(id)) else { return AskStep.undone(state: "not_found", kept: 0) }
            guard self.canEdit(project) else { return Self.viewOnlyNow }
            // Only one nobody has touched: no tasks, no links, nothing filed in it, not shared.
            guard self.projectStamp(project) == made, !project.isSharedRemotely, self.items(of: project).isEmpty,
                  !self.lists.contains(where: { $0.parentListID == id }) else { return Self.changedSince }
            self.context.delete(project)
            self.save()
            return "Undone."
        })
    }

    private func changeTrip(_ trip: ClearList, field: String, value: String) -> AskApplied {
        let changed = Self.changedSince
        guard trip.isTripNode, !trip.isStop else { return .closed(AskStep.from(state: "not_found").closedMessage) }
        guard canEdit(trip) else { return .closed(AskStep.from(state: "read_only").closedMessage) }
        let id = Self.id(trip.id)
        switch field {
        case "title":
            let old = trip.name, new = ServerBounds.text(value, limit: ServerBounds.nameLength)
            trip.name = new
            ListAboutReader.shared.renamed(trip, from: old)
            saveList(trip)
            return .done(AskChange(message: "Renamed to \(new)", listID: trip.id) {
                guard let trip = self.list(id), trip.name == new else { return changed }
                guard self.canEdit(trip) else { return Self.viewOnlyNow }
                trip.name = old
                ListAboutReader.shared.renamed(trip, from: new)
                self.saveList(trip)
                return "Undone."
            })
        case "destination":
            let old = (trip.eventPlace, trip.place), new = ServerBounds.text(value, limit: ServerBounds.displayNameLength)
            // The old map place no longer matches the words.
            trip.place = nil
            trip.eventPlace = new
            saveList(trip)
            return .done(AskChange(message: "Changed the place of \(trip.name)", listID: trip.id) {
                guard let trip = self.list(id), trip.eventPlace == new else { return changed }
                guard self.canEdit(trip) else { return Self.viewOnlyNow }
                trip.place = old.1
                trip.eventPlace = old.0
                self.saveList(trip)
                return "Undone."
            })
        case "start_day", "end_day":
            let all = lists
            guard TripTree.children(of: trip.id, in: all).isEmpty else { return .closed(AskStep.from(state: "needs_app").closedMessage) }
            let span = days(of: trip, in: all)
            let first = field == "start_day" ? value : span.first ?? value
            let last = field == "end_day" ? value : span.last ?? value
            let zone = TripTree.zone(of: trip, in: all)
            guard last >= first, let start = TripTime.noon(day: first, zone: zone), let end = TripTime.noon(day: last, zone: zone),
                  end.timeIntervalSince(start) <= 366 * 86_400 else { return .closed(AskStep.from(state: "dates").closedMessage) }
            let kept = Set(TripTime.days(start: start, end: end, zone: zone))
            guard items(of: trip).allSatisfy({ $0.dayDate.map(kept.contains) ?? true }) else {
                return .closed(AskStep.from(state: "needs_app").closedMessage)
            }
            let old = (trip.eventDate, trip.eventEndDate)
            trip.eventDate = start
            trip.eventEndDate = last > first ? end : nil
            let set = (trip.eventDate, trip.eventEndDate)
            saveList(trip)
            return .done(AskChange(message: "Changed the dates of \(trip.name)", listID: trip.id) {
                guard let trip = self.list(id), trip.eventDate == set.0, trip.eventEndDate == set.1 else { return changed }
                guard self.canEdit(trip) else { return Self.viewOnlyNow }
                trip.eventDate = old.0
                trip.eventEndDate = old.1
                self.saveList(trip)
                return "Undone."
            })
        default:
            return .closed("This can't be changed here.")
        }
    }

    private func saveList(_ list: ClearList) {
        list.markAsUpdated()
        save()
        syncEngine.pushListMetadata(list)
    }

    private func assign(itemID: String, to userID: String) -> AskApplied {
        guard let (item, list) = item(itemID),
              let person = people(for: list).first(where: { $0.userID?.lowercased() == userID }) else {
            return .closed(AskStep.from(state: "not_found").closedMessage)
        }
        guard canEdit(list) else { return .closed(AskStep.from(state: "read_only").closedMessage) }
        let old = people(for: list).first { $0.id == item.assigneeKey }
        set(person, item, list)
        let key = item.assigneeKey
        return .done(AskChange(message: "Gave \(item.name) to \(person.name)", listID: list.id) {
            guard let (item, list) = self.item(itemID), item.assigneeKey == key else { return Self.changedSince }
            guard self.canEdit(list) else { return Self.viewOnlyNow }
            self.set(old, item, list)
            return "Undone."
        })
    }

    private func set(_ person: AssignablePerson?, _ item: ListItem, _ list: ClearList) {
        item.assign(to: person)
        list.markAsUpdated()
        syncEngine.itemAssigned(item, in: list)
        save()
    }

    /// An approved proposal the server left to the app (§17.4 `device`). The caller has checked the approval's key and
    /// the target's revision.
    func apply(_ proposal: AskProposal) -> AskApplied {
        let gone = AskApplied.closed(AskStep.from(state: "not_found").closedMessage)
        let target = proposal.target
        switch proposal.action {
        case "item.add":
            guard let list = list(target?.id) else { return gone }
            return add(newItems(proposal.lines("items"), for: list.listType), to: list, typed: false)
        case "item.mark":
            guard let target else { return gone }
            return mark(itemID: target.id, done: proposal.text("state") == "done")
        case "reminder.propose":
            guard let target, let day = proposal.text("day") else { return gone }
            if target.type == "item" { return remind(itemID: target.id, day: day, time: proposal.text("time")) }
            guard let list = list(target.id) else { return gone }
            return remind(list: list, day: day, time: proposal.text("time"))
        case "list.create":
            return createList(title: proposal.text("title") ?? "", lines: proposal.lines("items"))
        case "project.create":
            return createProject(title: proposal.text("title") ?? "")
        case "trip.change":
            guard let trip = list(target?.id), let field = proposal.text("field"), let value = proposal.text("value") else { return gone }
            return changeTrip(trip, field: field, value: value)
        case "assignment.propose":
            guard let target, let person = proposal.ref("assignee") else { return gone }
            return assign(itemID: target.id, to: person.id)
        default:
            return .closed("This can't be done here.")
        }
    }
}

extension AskStep {
    var closedMessage: String {
        if case .closed(let message) = self { return message }
        return ""
    }
}
