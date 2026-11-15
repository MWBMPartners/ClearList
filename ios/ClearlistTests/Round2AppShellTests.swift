//
//  Round2AppShellTests.swift
//  ClearlistTests
//
//  App shell: opening the store without a crash loop, the permanent-list
//  tidy-up, the starter Groceries list, companion ordering and queued imports.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@MainActor
private func makeContext() throws -> (ModelContainer, ModelContext) {
    let container = try ModelContainer(for: ClearList.self,
        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    return (container, ModelContext(container))
}

@MainActor
@discardableResult
private func addItem(_ name: String, to list: ClearList, checkedAt: Date? = nil, sortOrder: Int = 0,
                     in context: ModelContext) -> ListItem {
    let item = ListItem(name: name, isChecked: checkedAt != nil, sortOrder: sortOrder)
    item.checkedAt = checkedAt
    item.list = list
    context.insert(item)
    return item
}

// MARK: - Opening the store

@MainActor
@Suite struct StoreFallbackTests {
    private func makeDefaults() throws -> (UserDefaults, String) {
        let name = "Round2AppShellTests-\(UUID().uuidString)"
        return (try #require(UserDefaults(suiteName: name)), name)
    }

    @Test func unopenableStoresFallBackToATemporaryStoreInsteadOfCrashing() throws {
        let (defaults, name) = try makeDefaults()
        defer { defaults.removePersistentDomain(forName: name) }
        // A store file that isn't a database, like one a failed migration leaves.
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("Round2-\(UUID().uuidString).store")
        let garbage = Data(repeating: 0x5A, count: 8192)
        try garbage.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let schema = Schema([ClearList.self])
        let unopenable = ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none)

        let container = ClearlistApp.openContainer(schema: schema, cloudKit: unopenable, local: unopenable, defaults: defaults)

        #expect(defaults.string(forKey: StoreHealth.cloudKitFailureKey) != nil)
        #expect(defaults.string(forKey: StoreHealth.localFailureKey) != nil)
        #expect(try Data(contentsOf: url) == garbage, "The saved store is never replaced")
        let context = ModelContext(container)
        context.insert(ClearList(name: "Scratch"))
        try context.save()
        #expect(try context.fetchCount(FetchDescriptor<ClearList>()) == 1)
    }

    @Test func aStoreThatOpensClearsLastLaunchsWarnings() throws {
        let (defaults, name) = try makeDefaults()
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set("disk full", forKey: StoreHealth.localFailureKey)
        defaults.set("no account", forKey: StoreHealth.cloudKitFailureKey)
        let schema = Schema([ClearList.self])
        let healthy = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)

        _ = ClearlistApp.openContainer(schema: schema, cloudKit: healthy, local: healthy, defaults: defaults)

        #expect(defaults.string(forKey: StoreHealth.localFailureKey) == nil)
        #expect(defaults.string(forKey: StoreHealth.cloudKitFailureKey) == nil)
    }
}

// MARK: - Permanent lists

@MainActor
@Suite struct PermanentTripSweepTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private func hoursAgo(_ hours: Double) -> Date { now.addingTimeInterval(-hours * 3600) }

    private func permanentList(in context: ModelContext) -> ClearList {
        let list = ClearList(name: "Weekly Shop", listType: .grocery, isPermanent: true)
        context.insert(list)
        addItem("Bread", to: list, in: context)
        return list
    }

    private func archives(in context: ModelContext) throws -> [ClearList] {
        try context.fetch(FetchDescriptor<ClearList>()).filter(\.isArchived)
    }

    @Test func aTripThatMayStillBeInProgressIsLeftAlone() throws {
        let (container, context) = try makeContext()
        let list = permanentList(in: context)
        addItem("Milk", to: list, checkedAt: hoursAgo(20), in: context)
        addItem("Eggs", to: list, checkedAt: hoursAgo(1), in: context)

        #expect(PermanentListCycle.archiveEndedTrip(list, now: now, in: context) == 0)
        #expect(list.items.count == 3)
        #expect(try archives(in: context).isEmpty)
        _ = container
    }

    @Test func anEndedTripIsArchivedThenCleared() throws {
        let (container, context) = try makeContext()
        let list = permanentList(in: context)
        addItem("Milk", to: list, checkedAt: hoursAgo(30), in: context)
        addItem("Eggs", to: list, checkedAt: hoursAgo(13), in: context)

        #expect(PermanentListCycle.archiveEndedTrip(list, now: now, in: context) == 2)
        try context.save()

        #expect(list.items.map(\.name) == ["Bread"])
        let archive = try #require(try archives(in: context).first)
        #expect(Set(archive.items.map(\.name)) == ["Milk", "Eggs"])
        #expect(archive.items.allSatisfy { $0.isChecked })
        // Dated by the trip, not by when the app next opened.
        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        #expect(archive.name == "Weekly Shop · \(formatter.string(from: hoursAgo(13)))")
        _ = container
    }

    @Test func sharedNonPermanentAndUntimedListsFollowTheRules() throws {
        let (container, context) = try makeContext()
        let shared = permanentList(in: context)
        shared.isSharedRemotely = true
        shared.sharedAccountScope = "alice"
        addItem("Milk", to: shared, checkedAt: hoursAgo(48), in: context)
        let everyday = permanentList(in: context)
        everyday.isPermanent = false
        addItem("Milk", to: everyday, checkedAt: hoursAgo(48), in: context)

        #expect(PermanentListCycle.archiveEndedTrip(shared, now: now, in: context) == 0)
        #expect(PermanentListCycle.archiveEndedTrip(everyday, now: now, in: context) == 0)
        #expect(shared.items.count == 2 && everyday.items.count == 2)

        // Check-offs from builds that didn't record a time count as long over.
        let legacy = permanentList(in: context)
        addItem("Tea", to: legacy, checkedAt: nil, in: context).isChecked = true
        #expect(PermanentListCycle.archiveEndedTrip(legacy, now: now, in: context) == 1)
        #expect(legacy.items.map(\.name) == ["Bread"])
        _ = container
    }
}

// MARK: - Starter Groceries

@MainActor
@Suite struct StarterGroceryListTests {
    @Test func seedsOnlyIntoAnEmptyStore() throws {
        let (container, context) = try makeContext()
        let starter = try #require(StarterGroceryList.seed(in: context))
        #expect(starter.name == "Groceries" && starter.isPinned && starter.listType == .grocery)
        #expect(StarterGroceryList.seed(in: context) == nil)
        #expect(try context.fetchCount(FetchDescriptor<ClearList>()) == 1)
        _ = container
    }

    @Test func anUnusedStarterGoesOnceOlderGroceriesArriveFromICloud() throws {
        let (container, context) = try makeContext()
        let starter = try #require(StarterGroceryList.seed(in: context))
        #expect(!StarterGroceryList.settle(starter.id, in: context))

        let older = Date().addingTimeInterval(-86_400 * 30)
        context.insert(ClearList(name: "Groceries", listType: .grocery, isPinned: true, createdAt: older, updatedAt: older))
        #expect(StarterGroceryList.settle(starter.id, in: context))
        try context.save()

        let remaining = try context.fetch(FetchDescriptor<ClearList>())
        #expect(remaining.count == 1)
        #expect(remaining.first?.createdAt == older)
        _ = container
    }

    @Test func aStarterInUseOrWithoutAnOlderPersonalGroceryListStays() throws {
        let (container, context) = try makeContext()
        let starter = try #require(StarterGroceryList.seed(in: context))
        let older = Date().addingTimeInterval(-86_400)

        // Newer lists (made by the user since) and shared lists don't replace it.
        context.insert(ClearList(name: "Big Shop", listType: .grocery, createdAt: .now.addingTimeInterval(60)))
        let shared = ClearList(name: "House", listType: .grocery, createdAt: older)
        shared.isSharedRemotely = true
        context.insert(shared)
        #expect(!StarterGroceryList.settle(starter.id, in: context))

        context.insert(ClearList(name: "Groceries", listType: .grocery, createdAt: older, updatedAt: older))
        addItem("Milk", to: starter, in: context)
        #expect(StarterGroceryList.settle(starter.id, in: context))
        #expect(ListViewSafety.isAvailable(starter, in: context))
        #expect(StarterGroceryList.settle(UUID(), in: context))
        _ = container
    }
}

// MARK: - Companion ordering, restore, imports

@MainActor
@Suite struct AppShellOrderingTests {
    @Test func companionsSeeListsAndItemsInHomeOrder() throws {
        let (container, context) = try makeContext()
        let base = Date(timeIntervalSince1970: 1_800_000_000)
        let old = ClearList(name: "Old", updatedAt: base)
        let recent = ClearList(name: "Recent", updatedAt: base.addingTimeInterval(60))
        let pinned = ClearList(name: "Pinned", isPinned: true, updatedAt: base.addingTimeInterval(-60))
        for list in [old, recent, pinned] { context.insert(list) }
        #expect(ClearList.inHomeOrder([old, recent, pinned]).map(\.name) == ["Pinned", "Recent", "Old"])

        addItem("Third", to: old, sortOrder: 2, in: context)
        addItem("First", to: old, sortOrder: 0, in: context)
        addItem("Second", to: old, sortOrder: 1, in: context)
        #expect(old.orderedItems.map(\.name) == ["First", "Second", "Third"])
        _ = container
    }

    @Test func restoringAListClearsItsCompletion() throws {
        let (container, context) = try makeContext()
        let list = ClearList(name: "Party", isArchived: true)
        list.completedAt = Date()
        context.insert(list)
        list.restoreFromArchive()
        #expect(!list.isArchived)
        #expect(list.completedAt == nil)
        _ = container
    }

    @Test func importsForAGoneOrReadOnlyListGoToThePrimaryList() throws {
        let (container, context) = try makeContext()
        let todo = ClearList(name: "Jobs", listType: .todo)
        let groceries = ClearList(name: "Groceries", listType: .grocery)
        let viewer = ClearList(name: "Theirs", listType: .grocery)
        viewer.isSharedRemotely = true
        viewer.shareRole = "viewer"
        let lists = [viewer, todo, groceries]
        for list in lists { context.insert(list) }

        let primary = CompanionInboxApplier.primaryWritableList(in: lists, preferredID: "")
        #expect(primary === groceries)
        #expect(CompanionInboxApplier.importDestination(listID: todo.id.uuidString.lowercased(), in: lists, fallback: primary) === todo)
        #expect(CompanionInboxApplier.importDestination(listID: viewer.id.uuidString, in: lists, fallback: primary) === groceries)
        #expect(CompanionInboxApplier.importDestination(listID: UUID().uuidString, in: lists, fallback: primary) === groceries)
        // With no grocery list, any writable list; with none at all, it stays queued.
        #expect(CompanionInboxApplier.primaryWritableList(in: [viewer, todo], preferredID: "") === todo)
        #expect(CompanionInboxApplier.importDestination(listID: UUID().uuidString, in: [viewer], fallback:
            CompanionInboxApplier.primaryWritableList(in: [viewer], preferredID: "")) == nil)
        _ = container
    }

    @Test func learnedRouteConfidenceNeverTrapsOnSyncedValues() {
        #expect(SettingsView.confidencePercent(.nan) == 0)
        #expect(SettingsView.confidencePercent(.infinity) == 0)
        #expect(SettingsView.confidencePercent(-3) == 0)
        #expect(SettingsView.confidencePercent(7) == 100)
        #expect(SettingsView.confidencePercent(0.555) == 56)
    }
}
