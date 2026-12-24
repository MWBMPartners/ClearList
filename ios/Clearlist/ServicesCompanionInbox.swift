//
//  ServicesCompanionInbox.swift
//  Clearlist
//
//  What Siri, App Intents, the widget, the Watch and the Share sheet queue in the App Group, applied to SwiftData.
//

import Foundation
import SwiftData

/// One App Group queue: how a batch is read and how an applied one is acknowledged.
struct InboxChannel<Payload: Codable> {
    let read: (_ accountScope: String) throws -> [InboxEntry<Payload>]
    let clear: (_ ids: Set<UUID>, _ accountScope: String) throws -> Void
}

/// The four queues the app drains. The default is the real App Group; tests pass their own.
struct CompanionInboxQueues {
    var imports = InboxChannel<ImportQueueItem>(
        read: { try AppGroupService.readQueue(accountScope: $0) },
        clear: { try AppGroupService.clearQueue(processedIDs: $0, accountScope: $1) })
    var toggles = InboxChannel<ToggleQueueItem>(
        read: { try AppGroupService.readToggleQueue(accountScope: $0) },
        clear: { try AppGroupService.clearToggleQueue(processedIDs: $0, accountScope: $1) })
    var travel = InboxChannel<TravelImportItem>(
        read: { try AppGroupService.readTravelQueue(accountScope: $0) },
        clear: { try AppGroupService.clearTravelQueue(processedIDs: $0, accountScope: $1) })
    var createList = InboxChannel<CreateListQueueItem>(
        read: { try AppGroupService.readCreateListQueue(accountScope: $0) },
        clear: { try AppGroupService.clearCreateListQueue(processedIDs: $0, accountScope: $1) })
}

/// Applies queued companion changes to SwiftData exactly once: a marker per applied operation is saved with the
/// changes, the batch is acknowledged only after that save, and a pass whose acknowledgment failed is not applied again.
/// `ContentView` keeps the alert state and shows `errorMessage` and `redirect`.
@MainActor
final class CompanionInboxApplier {
    let context: ModelContext
    let accountScope: String
    let nativeGroceryListID: String
    let smartSuggestions: Bool
    var queues = CompanionInboxQueues()
    /// Imports already reported as having nowhere to go (alert once per batch).
    var reportedStuckImports: Set<UUID> = []
    /// The last problem a pass hit, if any; later ones replace earlier ones.
    private(set) var errorMessage: String?
    /// Items that went to the primary list because the one they were sent to is gone, archived or read-only.
    private(set) var redirect: (count: Int, fallback: ClearList)?

    init(context: ModelContext, accountScope: String, nativeGroceryListID: String, smartSuggestions: Bool,
         reportedStuckImports: Set<UUID> = []) {
        self.context = context
        self.accountScope = accountScope
        self.nativeGroceryListID = nativeGroceryListID
        self.smartSuggestions = smartSuggestions
        self.reportedStuckImports = reportedStuckImports
    }

    private static let notSavedMessage = "Your imported changes are still queued. Free up storage or restart ClearList, then try again."

    /// The order the app has always drained in.
    func drainAll() {
        processImports()
        processToggles()
        processTravelImports()
        processCreateLists()
    }

    // MARK: - Import queue

    /// Items queued by the Share Extension or an App Intent. Items whose list was deleted, archived or became
    /// read-only go to the primary list (with a notice) rather than wait forever.
    func processImports() {
        guard let queue = readInbox({ try queues.imports.read(accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareChanges() else { return }

        let lists = Self.activeLists(in: context, accountScope: accountScope)
        let fallback = Self.primaryWritableList(in: lists, preferredID: nativeGroceryListID)
        guard let applied = appliedIDs(in: queue) else { return }
        var completed = applied
        var stuck: Set<UUID> = []
        var redirectedCount = 0
        for envelope in queue where !applied.contains(envelope.id) {
            let entry = envelope.payload
            guard let list = Self.importDestination(listID: entry.listID, in: lists, fallback: fallback) else {
                stuck.insert(envelope.id)
                continue
            }
            if list.id != UUID(uuidString: entry.listID) { redirectedCount += entry.items.count }
            context.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            completed.insert(envelope.id)
            Self.append(entry.items.map { imp in
                // An import without its own amount gets the remembered one, as typed adds do.
                let amount = imp.quantity == 1 && imp.unit == "each"
                    ? ListDetailView.defaultAmount(for: imp.name, smartSuggestions: smartSuggestions, in: context)
                    : (quantity: imp.quantity, unit: imp.unit)
                return Self.draft(imp.name, quantity: amount.quantity, unit: amount.unit, recipeSource: entry.recipeSource, in: context)
            }, to: list, in: context)
        }
        if commit() {
            acknowledge(completed) { try queues.imports.clear($0, accountScope) }
            if redirectedCount > 0, let fallback { redirect = (redirectedCount, fallback) }
        }
        if !stuck.isSubset(of: reportedStuckImports) {
            reportedStuckImports.formUnion(stuck)
            errorMessage = "Items from Siri or the Share sheet are waiting for a list to go to. Create a list and they'll be added next time you open ClearList."
        }
    }

    // MARK: - Toggle queue

    /// Check/uncheck taps from the widget, Watch, Siri and Live Activity, keeping purchase history in step like
    /// in-app check-offs.
    func processToggles() {
        guard let queue = readInbox({ try queues.toggles.read(accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareChanges() else { return }

        let targetIDs = queue.compactMap { UUID(uuidString: $0.payload.itemID) }
        guard let targets = try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { targetIDs.contains($0.id) })) else { return }
        let scope = accountScope
        let itemsByID = Dictionary(targets.filter { $0.list?.isVisible(in: scope) == true }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        guard let applied = appliedIDs(in: queue) else { return }
        for envelope in queue where !applied.contains(envelope.id) {
            context.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let toggle = envelope.payload
            guard let itemID = UUID(uuidString: toggle.itemID), let item = itemsByID[itemID] else { continue }
            let wasChecked = item.isChecked
            let wasPending = item.isTickPending
            let applied = ExtensionItemMutation.apply(toggle, to: item)
            // A tick that now waits for approval (W11) goes up as one, as an in-app tick does.
            if applied, !wasPending, item.isTickPending, let list = item.list {
                SharedListSyncEngine.shared.itemTickAsked(item, in: list)
            }
            if applied, item.isChecked != wasChecked { ItemPlaces.ticked([item], in: context) }
            guard applied, item.isChecked != wasChecked,
                  let list = item.list, list.listType == .grocery else { continue }
            if item.isChecked {
                PurchaseHistoryService.record(item, listName: list.name, in: context)
            } else {
                PurchaseHistoryService.unrecord(item, in: context)
            }
        }
        if commit() { acknowledge(Set(queue.map(\.id))) { try queues.toggles.clear($0, accountScope) } }
    }

    // MARK: - Travel import queue

    /// Travel bookings shared from the Share Extension, into DetectedTrips + packing lists.
    func processTravelImports() {
        guard let travelItems = readInbox({ try queues.travel.read(accountScope) }) else { return }
        guard !travelItems.isEmpty else { return }
        guard prepareChanges() else { return }

        guard let applied = appliedIDs(in: travelItems) else { return }
        for envelope in travelItems where !applied.contains(envelope.id) {
            context.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let item = envelope.payload
            let startDate = item.startDate ?? .now
            let trip = DetectedTrip(
                destination: item.destination,
                startDate: startDate,
                endDate: item.endDate ?? startDate.addingTimeInterval(7 * 24 * 60 * 60),
                tripTypeRaw: item.tripTypeRaw,
                weatherCategoryRaw: item.weatherCategoryRaw,
                source: "shareSheet",
                rawText: item.rawText
            )
            context.insert(trip)

            let list = PackingListGenerator.generate(for: trip, in: context)
            trip.isConvertedToList = true
            trip.convertedListID = list.id
        }

        if commit() { acknowledge(Set(travelItems.map(\.id))) { try queues.travel.clear($0, accountScope) } }
    }

    // MARK: - Create list queue

    /// List-creation requests queued by AI intents.
    func processCreateLists() {
        guard let queue = readInbox({ try queues.createList.read(accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareChanges() else { return }

        guard let applied = appliedIDs(in: queue) else { return }
        for envelope in queue where !applied.contains(envelope.id) {
            context.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let entry = envelope.payload
            let listType = ListType(lenientRawValue: entry.listTypeRaw) ?? .general
            let emoji = entry.emoji ?? listType.defaultEmoji
            let list = ClearList(
                name: entry.name,
                emoji: emoji,
                listType: listType,
                accentColorHex: "#007AFF"
            )
            AccountDataMigration.bindNewPersonalList(list)
            context.insert(list)

            Self.append(entry.itemNames.map { Self.draft($0, in: context) }, to: list, in: context, markUpdated: false)
        }
        if commit() { acknowledge(Set(queue.map(\.id))) { try queues.createList.clear($0, accountScope) } }
    }

    // MARK: - Adding items

    /// An item about to be added: its name, the saved or catalogue emoji and aisle, and its amount.
    struct NewItem {
        let name: String
        var emoji = ""
        var category: AisleCategory = .other
        var quantity = 1.0
        var unit = "each"
        var recipeSource: String?
    }

    /// `name` with the emoji and aisle the app gives it everywhere else.
    static func draft(_ name: String, quantity: Double = 1, unit: String = "each", recipeSource: String? = nil,
                      in context: ModelContext) -> NewItem {
        let style = CustomEmojiService.listItemStyle(name, in: context)
        return NewItem(name: name, emoji: style.emoji, category: style.category, quantity: quantity, unit: unit, recipeSource: recipeSource)
    }

    /// Adds `items` after the list's last one, in order. A new list passes `markUpdated: false`.
    static func append(_ items: [NewItem], to list: ClearList, in context: ModelContext, markUpdated: Bool = true) {
        var sortOrder = list.nextSortOrder
        for new in items {
            let item = ListItem(
                name:         new.name,
                emoji:        new.emoji,
                quantity:     new.quantity,
                unit:         new.unit,
                category:     new.category,
                recipeSource: new.recipeSource,
                sortOrder:    sortOrder
            )
            sortOrder += 1
            item.list = list
            context.insert(item)
        }
        if markUpdated { list.markAsUpdated() }
    }

    /// `clearlist://addItems?listId=…&items=a,b&recipe=…`: the named items go to that list while it is visible
    /// to this account and writable. Names are trimmed and blanks dropped.
    static func addLinkedItems(listID: String, itemsParam: String, recipe: String?, accountScope: String, in context: ModelContext) {
        let allLists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        let wanted = listID.lowercased()
        guard let list = allLists.first(where: {
            $0.id.uuidString.lowercased() == wanted && $0.isVisible(in: accountScope) && mayFile(into: $0)
        }) else { return }
        let names = itemsParam
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        append(names.map { draft($0, recipeSource: recipe, in: context) }, to: list, in: context)
    }

    /// A shared recipe's ingredients, with their own amounts, go to `list`.
    static func addIngredients(_ ingredients: [SharedRecipeIngredient], recipeTitle: String, to list: ClearList, in context: ModelContext) {
        append(ingredients.map { ingredient in
            let style = ContentView.itemStyle(for: ingredient, in: context)
            return NewItem(name: ingredient.name, emoji: style.emoji, category: style.category,
                           quantity: ingredient.quantity ?? 1, unit: ingredient.unit ?? "each", recipeSource: recipeTitle)
        }, to: list, in: context)
    }

    // MARK: - Exactly-once markers

    /// Markers of batch operations already applied by a pass whose acknowledgment
    /// failed, so the retry never applies them twice. Fetches only this batch's IDs.
    static func appliedInboxMarkers(for ids: [UUID], accountScope: String, in context: ModelContext) throws -> [AppliedInboxOperation] {
        try context.fetch(FetchDescriptor<AppliedInboxOperation>(predicate: #Predicate {
            ids.contains($0.operationID) && $0.accountScope == accountScope
        }))
    }

    private func appliedIDs<T>(in queue: [InboxEntry<T>]) -> Set<UUID>? {
        readInbox { Set(try Self.appliedInboxMarkers(for: queue.map(\.id), accountScope: accountScope, in: context).map(\.operationID)) }
    }

    /// Reads, or records why it couldn't.
    private func readInbox<T>(_ read: () throws -> T) -> T? {
        do { return try read() }
        catch { errorMessage = error.localizedDescription; return nil }
    }

    /// Acknowledged operations can't be read again, so their markers go too.
    private func acknowledge(_ ids: Set<UUID>, _ acknowledge: (Set<UUID>) throws -> Void) {
        do { try acknowledge(ids) }
        catch { errorMessage = error.localizedDescription; return }
        let markers = (try? Self.appliedInboxMarkers(for: Array(ids), accountScope: accountScope, in: context)) ?? []
        for marker in markers { context.delete(marker) }
    }

    /// Earlier builds kept every marker: drop those whose operation has left the inbox.
    func pruneAppliedMarkers() {
        let scope = accountScope
        guard let pending = try? AppGroupService.pendingOperationIDs(accountScope: scope),
              let markers = try? context.fetch(FetchDescriptor<AppliedInboxOperation>(predicate: #Predicate { $0.accountScope == scope }))
        else { return }
        for marker in markers where !pending.contains(marker.operationID) { context.delete(marker) }
    }

    /// Preserve unrelated edits before applying a queue batch, so a failed
    /// batch can be rolled back and safely retried without duplicate imports.
    private func prepareChanges() -> Bool {
        do {
            if context.hasChanges { try context.save() }
            return true
        } catch {
            errorMessage = Self.notSavedMessage
            return false
        }
    }

    private func commit() -> Bool {
        do {
            try context.save()
            return true
        } catch {
            context.undoUnsaved()
            errorMessage = Self.notSavedMessage
            return false
        }
    }

    // MARK: - Lists

    /// This account's open lists (not archived, not templates, and not a group root, which holds no items; docs/groups/DESIGN.md
    /// D40) in Home order, so
    /// companions show them as Home does and unchanged data encodes identically.
    static func activeLists(in context: ModelContext, accountScope: String) -> [ClearList] {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { !$0.isArchived && !$0.isTemplate })
        return activeLists(of: (try? context.fetch(descriptor)) ?? [], accountScope: accountScope)
    }

    /// `activeLists(in:)` for lists already held.
    static func activeLists(of lists: [ClearList], accountScope: String) -> [ClearList] {
        ClearList.inHomeOrder(lists.filter {
            !$0.isDeleted && !$0.isArchived && !$0.isTemplate && $0.isVisible(in: accountScope) && $0.isEverydayList && !$0.isGroup
        })
    }

    /// The list Siri, widgets and the Watch treat as groceries — this device's own
    /// Groceries while it is writable, else the first writable grocery list — and
    /// failing that, for imports with nowhere else to go, the first writable list.
    /// A project is never picked: things go into one only when the person chooses it.
    static func primaryWritableList(in lists: [ClearList], preferredID: String) -> ClearList? {
        let writable = lists.filter { mayFile(into: $0) && !$0.isProject }
        let groceries = writable.filter { $0.listType == .grocery }
        return groceries.first { $0.id.uuidString == preferredID } ?? groceries.first ?? writable.first
    }

    /// Where a queued import lands: its own list while that is open and writable,
    /// else `fallback`; nil keeps it queued.
    static func importDestination(listID: String, in lists: [ClearList], fallback: ClearList?) -> ClearList? {
        let id = UUID(uuidString: listID)
        return lists.first { $0.id == id && mayFile(into: $0) } ?? fallback
    }

    /// Where an import may land: a list this person can write to and, on a shared list, add to under its List Rules
    /// (docs/groups/DESIGN.md D32). Nothing else is offered or filled.
    static func mayFile(into list: ClearList) -> Bool {
        !list.isSharedViewer && SharedListSyncEngine.shared.canAdd(to: list)
    }

    /// Finishes an undo-delete the app was killed in the middle of. Only the
    /// recorded item is touched: CloudKit can deliver items before their list
    /// relationship, so "has no list" alone doesn't mean abandoned.
    static func deleteOrphanedItem(in context: ModelContext) {
        guard let pendingID = PendingItemDelete.recordedID else { return }
        PendingItemDelete.clear()
        let descriptor = FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == pendingID })
        guard let item = try? context.fetch(descriptor).first, item.list == nil else { return }
        ItemPlaces.handOver([item], in: context)
        context.delete(item)
    }
}
