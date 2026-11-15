//
//  CompanionInboxTests.swift
//  ClearlistTests
//
//  What Siri, App Intents, the widget, the Watch and the Share sheet queue in the App Group, applied to SwiftData:
//  each queued item lands exactly once, in order, and is acknowledged only after it was saved.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

/// An in-memory stand-in for one App Group queue.
private final class FakeQueue<Payload: Codable> {
    var entries: [InboxEntry<Payload>] = []
    var cleared: [Set<UUID>] = []
    var failClear = false
    var failRead = false
    struct Down: LocalizedError { var errorDescription: String? { "inbox unavailable" } }

    @discardableResult
    func add(_ payload: Payload) -> UUID {
        let id = UUID()
        entries.append(InboxEntry(id: id, accountScope: "alice", payload: payload))
        return id
    }

    var channel: InboxChannel<Payload> {
        InboxChannel(
            read: { _ in
                if self.failRead { throw Down() }
                return self.entries
            },
            clear: { ids, _ in
                if self.failClear { throw Down() }
                self.cleared.append(ids)
                self.entries.removeAll { ids.contains($0.id) }
            })
    }
}

@MainActor
private final class Fixture {
    let container: ModelContainer
    let context: ModelContext
    let imports = FakeQueue<ImportQueueItem>()
    let toggles = FakeQueue<ToggleQueueItem>()
    let travel = FakeQueue<TravelImportItem>()
    let createList = FakeQueue<CreateListQueueItem>()
    var nativeGroceryListID = ""
    var reportedStuck: Set<UUID> = []

    init() throws {
        container = try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self, PurchaseHistory.self, DetectedTrip.self,
            UserCustomItem.self, CustomEmojiMapping.self, StoreLayout.self, Recipe.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
    }

    func inbox() -> CompanionInboxApplier {
        let inbox = CompanionInboxApplier(context: context, accountScope: "alice", nativeGroceryListID: nativeGroceryListID,
                                   smartSuggestions: false, reportedStuckImports: reportedStuck)
        inbox.queues = CompanionInboxQueues(imports: imports.channel, toggles: toggles.channel,
                                            travel: travel.channel, createList: createList.channel)
        return inbox
    }

    @discardableResult
    func drain() -> CompanionInboxApplier {
        let inbox = inbox()
        inbox.drainAll()
        reportedStuck = inbox.reportedStuckImports
        return inbox
    }

    @discardableResult
    func list(_ name: String, type: ListType = .general, viewer: Bool = false, archived: Bool = false) -> ClearList {
        let list = ClearList(name: name, listType: type, isArchived: archived)
        if viewer { list.isSharedRemotely = true; list.shareRole = "viewer"; list.sharedAccountScope = "alice" }
        context.insert(list)
        return list
    }

    @discardableResult
    func item(_ name: String, in list: ClearList, sortOrder: Int = 0, checked: Bool = false) -> ListItem {
        let item = ListItem(name: name, isChecked: checked, sortOrder: sortOrder)
        item.list = list
        context.insert(item)
        return item
    }

    func names(in list: ClearList) -> [String] { list.orderedItems.map(\.name) }
    var markers: [AppliedInboxOperation] { (try? context.fetch(FetchDescriptor<AppliedInboxOperation>())) ?? [] }
    var itemCount: Int { (try? context.fetchCount(FetchDescriptor<ListItem>())) ?? -1 }
}

private func importing(_ names: [String], to list: ClearList, recipe: String? = nil) -> ImportQueueItem {
    ImportQueueItem(listID: list.id.uuidString, items: names.map { ImportItem(name: $0) }, recipeSource: recipe, addedAt: .now)
}

// MARK: - Import queue (Share sheet, Siri, App Intents)

@MainActor
@Suite struct CompanionImportTests {
    @Test func importAddsItemsAfterExistingOnesInQueueOrderAndAcknowledgesTheBatch() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        f.item("Bread", in: list, sortOrder: 4)
        let first = f.imports.add(importing(["Milk", "Eggs"], to: list, recipe: "Pancakes"))
        let second = f.imports.add(importing(["Jam"], to: list))

        let result = f.drain()

        #expect(f.names(in: list) == ["Bread", "Milk", "Eggs", "Jam"])
        #expect(list.orderedItems.map(\.sortOrder) == [4, 5, 6, 7])
        #expect(list.orderedItems.map(\.recipeSource) == [nil, "Pancakes", "Pancakes", nil])
        #expect(f.imports.cleared == [[first, second]])
        #expect(f.imports.entries.isEmpty)
        #expect(f.markers.isEmpty, "Acknowledged operations leave no marker behind")
        #expect(result.redirect == nil)
        #expect(result.errorMessage == nil)
    }

    @Test func importKeepsAnAmountItCameWithAndAnImportedItemIsNotMergedWithADuplicate() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        f.item("Milk", in: list)
        f.imports.add(ImportQueueItem(listID: list.id.uuidString,
                                      items: [ImportItem(name: "Milk", quantity: 3, unit: "pint")],
                                      recipeSource: nil, addedAt: .now))
        f.drain()
        #expect(f.names(in: list) == ["Milk", "Milk"])
        let added = try #require(list.orderedItems.last)
        #expect(added.quantity == 3 && added.unit == "pint")
    }

    @Test func importRedirectsToPrimaryAndCountsItems() throws {
        let f = try Fixture()
        let groceries = f.list("Groceries", type: .grocery)
        let gone = f.list("Old", archived: true)
        let viewer = f.list("Shared", viewer: true)
        f.imports.add(importing(["A", "B"], to: gone))
        f.imports.add(importing(["C"], to: viewer))
        f.imports.add(ImportQueueItem(listID: "not-a-uuid", items: [ImportItem(name: "D")], recipeSource: nil, addedAt: .now))
        f.imports.add(ImportQueueItem(listID: UUID().uuidString, items: [], recipeSource: nil, addedAt: .now))

        let result = f.drain()

        #expect(f.names(in: groceries) == ["A", "B", "C", "D"])
        #expect(f.names(in: gone).isEmpty && f.names(in: viewer).isEmpty)
        #expect(result.redirect?.count == 4)
        #expect(result.redirect?.fallback === groceries)
        #expect(f.imports.entries.isEmpty)
    }

    @Test func anImportToAnOpenWritableListIsNeverRedirected() throws {
        let f = try Fixture()
        f.list("Groceries", type: .grocery)
        let todo = f.list("To do")
        f.imports.add(importing(["Call"], to: todo))
        let result = f.drain()
        #expect(f.names(in: todo) == ["Call"])
        #expect(result.redirect == nil)
    }

    @Test func failedAcknowledgmentKeepsMarkersAndTheRetryNeverAddsTheItemsTwice() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        let id = f.imports.add(importing(["Milk"], to: list))

        f.imports.failClear = true
        let failed = f.drain()
        #expect(f.names(in: list) == ["Milk"])
        #expect(f.markers.map(\.operationID) == [id])
        #expect(f.imports.entries.count == 1, "Still queued: the acknowledgment failed")
        #expect(failed.errorMessage == "inbox unavailable")

        f.imports.failClear = false
        f.drain()
        #expect(f.names(in: list) == ["Milk"], "The marker stopped a second add")
        #expect(f.imports.cleared == [[id]])
        #expect(f.markers.isEmpty)
    }

    @Test func anItemQueuedAfterAFailedPassIsAddedOnceAndTheEarlierOneIsNot() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        f.imports.add(importing(["Milk"], to: list))
        f.imports.failClear = true
        f.drain()
        f.imports.failClear = false
        f.imports.add(importing(["Eggs"], to: list))   // queued while the app was in the background
        f.drain()
        #expect(f.names(in: list) == ["Milk", "Eggs"])
        #expect(f.imports.entries.isEmpty)
    }

    @Test func importWithNowhereToGoStaysQueuedAndIsReportedOnce() throws {
        let f = try Fixture()
        let archived = f.list("Old", archived: true)
        let id = f.imports.add(importing(["Milk"], to: archived))

        let first = f.drain()
        #expect(f.itemCount == 0)
        #expect(f.imports.entries.map(\.id) == [id])
        #expect(f.imports.cleared == [[]], "Nothing is removed, though the pass still acknowledges its (empty) batch")
        #expect(f.markers.isEmpty)
        #expect(first.errorMessage?.hasPrefix("Items from Siri or the Share sheet are waiting") == true)
        #expect(f.reportedStuck == [id])

        let second = f.drain()
        #expect(second.errorMessage == nil, "The same stuck import is not reported again")

        let groceries = f.list("Groceries", type: .grocery)
        f.drain()
        #expect(f.names(in: groceries) == ["Milk"])
        #expect(f.imports.entries.isEmpty)
    }

    @Test func anEmptyQueueChangesNothingAndAcknowledgesNothing() throws {
        let f = try Fixture()
        f.list("Groceries", type: .grocery)
        let result = f.drain()
        #expect(f.itemCount == 0 && f.markers.isEmpty)
        #expect(f.imports.cleared.isEmpty && f.toggles.cleared.isEmpty)
        #expect(f.travel.cleared.isEmpty && f.createList.cleared.isEmpty)
        #expect(result.errorMessage == nil && result.redirect == nil)
    }

    @Test func anUnreadableInboxIsReportedAndNothingIsApplied() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        f.imports.add(importing(["Milk"], to: list))
        f.imports.failRead = true
        let result = f.drain()
        #expect(f.itemCount == 0 && f.markers.isEmpty)
        #expect(result.errorMessage == "inbox unavailable")
        #expect(f.imports.entries.count == 1)
    }

    @Test func theMarkedOperationsOfAnotherAccountDoNotBlockAnImport() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        let id = f.imports.add(importing(["Milk"], to: list))
        f.context.insert(AppliedInboxOperation(operationID: id, accountScope: "bob"))
        f.drain()
        #expect(f.names(in: list) == ["Milk"])
    }
}

// MARK: - Toggle queue (widget, Watch, Siri, Live Activity)

@MainActor
@Suite struct CompanionToggleTests {
    private func toggle(_ item: ListItem, checked: Bool) -> ToggleQueueItem {
        ToggleQueueItem(listID: item.list?.id.uuidString ?? "", itemID: item.id.uuidString, targetChecked: checked, requestedAt: .now)
    }
    private func historyCount(_ f: Fixture) -> Int { (try? f.context.fetchCount(FetchDescriptor<PurchaseHistory>())) ?? -1 }

    @Test func toggleRecordsHistoryOnlyForGrocery() throws {
        let f = try Fixture()
        let groceries = f.list("Groceries", type: .grocery)
        let todo = f.list("To do")
        let milk = f.item("Milk", in: groceries)
        let call = f.item("Call", in: todo)
        f.toggles.add(toggle(milk, checked: true))
        f.toggles.add(toggle(call, checked: true))

        f.drain()

        #expect(milk.isChecked && call.isChecked)
        #expect(historyCount(f) == 1)

        f.toggles.add(toggle(milk, checked: false))
        f.drain()
        #expect(!milk.isChecked)
        #expect(historyCount(f) == 0, "Unchecking within the window takes the purchase back out")
    }

    @Test func toggleOfAnItemThatNoLongerExistsOrOfAViewerListIsDroppedButAcknowledged() throws {
        let f = try Fixture()
        let viewer = f.list("Shared", type: .grocery, viewer: true)
        let theirs = f.item("Milk", in: viewer)
        let gone = ToggleQueueItem(listID: UUID().uuidString, itemID: UUID().uuidString, targetChecked: true, requestedAt: .now)
        let a = f.toggles.add(gone)
        let b = f.toggles.add(toggle(theirs, checked: true))
        let c = f.toggles.add(ToggleQueueItem(listID: "x", itemID: "not-a-uuid", targetChecked: true, requestedAt: .now))

        f.drain()

        #expect(!theirs.isChecked)
        #expect(f.toggles.cleared == [[a, b, c]])
        #expect(f.markers.isEmpty)
    }

    @Test func aToggleWhoseAcknowledgmentFailedIsNotReappliedOverALaterEdit() throws {
        let f = try Fixture()
        let groceries = f.list("Groceries", type: .grocery)
        let milk = f.item("Milk", in: groceries)
        let id = f.toggles.add(toggle(milk, checked: true))
        f.toggles.failClear = true
        f.drain()
        #expect(milk.isChecked && f.markers.map(\.operationID) == [id])

        milk.isChecked = false   // the person unchecks it before the retry
        f.toggles.failClear = false
        f.drain()

        #expect(!milk.isChecked)
        #expect(f.toggles.entries.isEmpty && f.markers.isEmpty)
    }

    @Test func togglesApplyInQueueOrder() throws {
        let f = try Fixture()
        let groceries = f.list("Groceries", type: .grocery)
        let milk = f.item("Milk", in: groceries)
        f.toggles.add(toggle(milk, checked: true))
        f.toggles.add(toggle(milk, checked: false))
        f.drain()
        #expect(!milk.isChecked)
        #expect(historyCount(f) == 0)
    }
}

// MARK: - Travel and create-list queues

@MainActor
@Suite struct CompanionCreationTests {
    @Test func travelImportMakesATripAndItsPackingListOnce() throws {
        let f = try Fixture()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let id = f.travel.add(TravelImportItem(destination: "Lisbon", startDate: start, endDate: nil,
                                               tripTypeRaw: TripType.city.rawValue,
                                               weatherCategoryRaw: WeatherCategory.mild.rawValue, rawText: "Flight to Lisbon"))
        f.travel.failClear = true
        f.drain()
        f.travel.failClear = false
        f.drain()

        let trips = try f.context.fetch(FetchDescriptor<DetectedTrip>())
        let trip = try #require(trips.first)
        #expect(trips.count == 1, "The retry after a failed acknowledgment did not repeat it")
        #expect(trip.destination == "Lisbon" && trip.source == "shareSheet")
        #expect(trip.endDate == start.addingTimeInterval(7 * 24 * 60 * 60))
        #expect(trip.isConvertedToList)
        let converted = try #require(trip.convertedListID)
        #expect(try f.context.fetch(FetchDescriptor<ClearList>()).filter { $0.id == converted }.count == 1)
        #expect(f.travel.cleared == [[id]])
    }

    @Test func createListBuildsATypedListWithStyledItemsFromZero() throws {
        let f = try Fixture()
        let id = f.createList.add(CreateListQueueItem(name: "Camping", listTypeRaw: ListType.grocery.rawValue, emoji: nil,
                                                      itemNames: ["Milk", "Tent", "Matches"], requestedAt: .now))
        f.createList.add(CreateListQueueItem(name: "Misc", listTypeRaw: "no-such-type", emoji: "🎒", itemNames: [], requestedAt: .now))

        f.drain()

        let lists = try f.context.fetch(FetchDescriptor<ClearList>()).sorted { $0.name < $1.name }
        #expect(lists.map(\.name) == ["Camping", "Misc"])
        let camping = lists[0], misc = lists[1]
        #expect(camping.listType == .grocery && camping.emoji == ListType.grocery.defaultEmoji)
        #expect(f.names(in: camping) == ["Milk", "Tent", "Matches"])
        #expect(camping.orderedItems.map(\.sortOrder) == [0, 1, 2])
        #expect(camping.orderedItems.first?.category == .dairy)
        #expect(misc.listType == .general && misc.emoji == "🎒" && misc.items.isEmpty)
        #expect(f.createList.cleared.first?.contains(id) == true && f.createList.entries.isEmpty)
    }

    @Test func createListWhoseAcknowledgmentFailedIsNotCreatedTwice() throws {
        let f = try Fixture()
        f.createList.add(CreateListQueueItem(name: "Camping", listTypeRaw: "general", emoji: nil, itemNames: ["Tent"], requestedAt: .now))
        f.createList.failClear = true
        f.drain()
        f.createList.failClear = false
        f.drain()
        #expect(try f.context.fetchCount(FetchDescriptor<ClearList>()) == 1)
        #expect(f.itemCount == 1)
    }

    @Test func queuesAreDrainedImportsFirstSoAListMadeInTheSamePassIsNotAnImportTarget() throws {
        let f = try Fixture()
        let ghost = ClearList(name: "Ghost")
        f.imports.add(importing(["Milk"], to: ghost))
        f.createList.add(CreateListQueueItem(name: "New", listTypeRaw: "general", emoji: nil, itemNames: [], requestedAt: .now))

        let first = f.drain()
        #expect(f.itemCount == 0 && f.imports.entries.count == 1)
        #expect(first.errorMessage?.hasPrefix("Items from Siri") == true)

        f.drain()   // the next pass finds the new list
        #expect(f.itemCount == 1 && f.imports.entries.isEmpty)
    }
}

// MARK: - Finishing an undo-delete the app was killed during

@MainActor
@Suite(.serialized) struct OrphanedItemDeleteTests {
    private func clean() { PendingItemDelete.clear() }

    @Test func recordedOrphanDeletedButListedItemKept() throws {
        defer { clean() }
        let f = try Fixture()
        let list = f.list("Groceries")
        let kept = f.item("Kept", in: list)
        let orphan = ListItem(name: "Orphan"); f.context.insert(orphan)
        let unrecorded = ListItem(name: "Unrecorded orphan"); f.context.insert(unrecorded)
        try f.context.save()

        PendingItemDelete.record(orphan.id)
        CompanionInboxApplier.deleteOrphanedItem(in: f.context)
        try f.context.save()

        let names = try f.context.fetch(FetchDescriptor<ListItem>()).map(\.name).sorted()
        #expect(names == ["Kept", "Unrecorded orphan"], "Only the recorded item goes; another item without a list may still be arriving")
        #expect(PendingItemDelete.recordedID == nil)

        PendingItemDelete.record(kept.id)
        CompanionInboxApplier.deleteOrphanedItem(in: f.context)
        #expect(f.itemCount == 2, "A recorded item that has a list is kept")
        #expect(PendingItemDelete.recordedID == nil, "The record is used up either way")
    }

    @Test func nothingRecordedDeletesNothing() throws {
        defer { clean() }
        clean()
        let f = try Fixture()
        f.context.insert(ListItem(name: "Orphan"))
        CompanionInboxApplier.deleteOrphanedItem(in: f.context)
        #expect(f.itemCount == 1)
    }
}

// MARK: - Deep links that add items (clearlist://addItems, clearlist://recipe)

@MainActor
@Suite struct DeepLinkAddItemsTests {
    @Test func addItemsTrimsDropsBlanksKeepsOrderAndStampsTheRecipe() throws {
        let f = try Fixture()
        let list = f.list("Groceries", type: .grocery)
        f.item("Bread", in: list, sortOrder: 2)

        CompanionInboxApplier.addLinkedItems(listID: list.id.uuidString, itemsParam: " Milk, ,Eggs ,,Jam",
                                             recipe: "Pancakes", accountScope: "alice", in: f.context)

        #expect(f.names(in: list) == ["Bread", "Milk", "Eggs", "Jam"])
        #expect(list.orderedItems.map(\.sortOrder) == [2, 3, 4, 5])
        #expect(list.orderedItems.map(\.recipeSource) == [nil, "Pancakes", "Pancakes", "Pancakes"])
    }

    @Test func addItemsSkipsViewOnlyAndBlanks() throws {
        let f = try Fixture()
        let viewer = f.list("Shared", viewer: true)
        let archivedStillWritable = f.list("Old", archived: true)

        CompanionInboxApplier.addLinkedItems(listID: viewer.id.uuidString, itemsParam: "Milk", recipe: nil, accountScope: "alice", in: f.context)
        CompanionInboxApplier.addLinkedItems(listID: UUID().uuidString, itemsParam: "Milk", recipe: nil, accountScope: "alice", in: f.context)
        CompanionInboxApplier.addLinkedItems(listID: archivedStillWritable.id.uuidString, itemsParam: " , ,", recipe: nil, accountScope: "alice", in: f.context)

        #expect(f.itemCount == 0)
    }

    @Test func addItemsToAListSharedWithAnotherAccountIsIgnored() throws {
        let f = try Fixture()
        let theirs = f.list("Theirs")
        theirs.isSharedRemotely = true
        theirs.sharedAccountScope = "bob"
        CompanionInboxApplier.addLinkedItems(listID: theirs.id.uuidString, itemsParam: "Milk", recipe: nil, accountScope: "alice", in: f.context)
        #expect(f.itemCount == 0)
    }

    @Test func recipeGoesToPrimaryWritable() throws {
        let f = try Fixture()
        f.list("To do")
        let viewer = f.list("Shared", type: .grocery, viewer: true)
        let groceries = f.list("Groceries", type: .grocery)
        let lists = CompanionInboxApplier.activeLists(in: f.context, accountScope: "alice")
        let target = try #require(CompanionInboxApplier.primaryWritableList(in: lists, preferredID: ""))
        #expect(target === groceries && target !== viewer)

        let ingredients = [
            SharedRecipeIngredient(id: "1", name: "Flour", normalizedName: "flour", emoji: nil, quantity: 250, unit: "g",
                                   groceryCategory: "baking", isOptional: false, sortOrder: 0),
            SharedRecipeIngredient(id: "2", name: "Eggs", normalizedName: "egg", emoji: nil, quantity: nil, unit: nil,
                                   groceryCategory: "dairy", isOptional: false, sortOrder: 1),
        ]
        CompanionInboxApplier.addIngredients(ingredients, recipeTitle: "Pancakes", to: target, in: f.context)

        #expect(f.names(in: groceries) == ["Flour", "Eggs"])
        let added = groceries.orderedItems
        #expect(added.map(\.quantity) == [250, 1] && added.map(\.unit) == ["g", "each"])
        #expect(added.map(\.recipeSource) == ["Pancakes", "Pancakes"])
        #expect(added[1].category == .dairy)
    }

    @Test func recipeWithNoWritableListHasNowhereToGo() throws {
        let f = try Fixture()
        f.list("Shared", type: .grocery, viewer: true)
        let lists = CompanionInboxApplier.activeLists(in: f.context, accountScope: "alice")
        #expect(CompanionInboxApplier.primaryWritableList(in: lists, preferredID: "") == nil)
    }
}
