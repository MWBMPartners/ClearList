//
//  UpgradeSafetyTests.swift
//  ClearlistTests
//
//  ClearList V2 G12: an upgrade from V1 interrupted part way, a store restored from an older V2 build, and edits queued
//  offline for a project the person has since left. A "kill" is a copy of the store's files taken while it is still open
//  (what is committed, and no clean close). No network: `TreeServer` (TripTreeEngineTests) stands in.
//

import CoreData
import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

@MainActor
private enum Stores {
    static let models: [any PersistentModel.Type] = [ClearList.self, ListItem.self, StoreLayout.self, Recipe.self]

    /// What V1 has not: Phases 2 to 7.
    static let sinceV1 = [
        "ClearList": ["travellers", "stayDraftJSON", "projectType", "projectBudgetMinor", "projectBudgetCurrency", "projectLinksData"],
        "ListItem": ["mealJSON", "mealShoppingJSON", "cancelByText", "bookingSaidJSON"],
        "Recipe": ["documentJSON", "sharedRevision", "isFavourite", "tagsJSON", "notes"],
    ]
    /// An earlier V2 build: meals and recipes, before the trip hub.
    static let sinceEarlierV2 = ["ClearList": ["travellers", "stayDraftJSON"], "ListItem": ["cancelByText", "bookingSaidJSON"]]

    static func newURL() throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appending(path: "upgrade-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appending(path: "Clearlist.store")
    }

    static func remove(_ urls: URL...) { for url in urls { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) } }

    /// A store file without `missing`, holding the rows `fill` writes. (A second set of model classes would do it more
    /// directly, but SwiftData crashes when two classes in a process have one entity name.)
    static func older(than missing: [String: [String]], fill: (NSManagedObjectContext) -> Void) throws -> URL {
        let url = try newURL()
        let today = try #require(NSManagedObjectModel.makeManagedObjectModel(for: models))
        let old = try #require(today.copy() as? NSManagedObjectModel)
        for (name, fields) in missing {
            let entity = try #require(old.entitiesByName[name])
            let kept = entity.properties.filter { !fields.contains($0.name) }
            #expect(kept.count == entity.properties.count - fields.count, "\(name)")
            entity.properties = kept
        }
        let coordinator = NSPersistentStoreCoordinator(managedObjectModel: old)
        let store = try coordinator.addPersistentStore(type: .sqlite, at: url, options: [NSPersistentHistoryTrackingKey: true])
        let context = NSManagedObjectContext(concurrencyType: .mainQueueConcurrencyType)
        context.persistentStoreCoordinator = coordinator
        fill(context)
        try context.save()
        #expect(!today.isConfiguration(withName: nil, compatibleWithStoreMetadata: try #require(coordinator.persistentStores.first).metadata))
        try coordinator.remove(store)
        return url
    }

    static func row(_ entity: String, in context: NSManagedObjectContext, _ values: [String: Any]) -> NSManagedObject {
        let row = NSEntityDescription.insertNewObject(forEntityName: entity, into: context)
        for (key, value) in values { row.setValue(value, forKey: key) }
        return row
    }

    static func open(_ url: URL) throws -> (ModelContainer, ModelContext) {
        let schema = Schema(models)
        let container = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none))
        let context = ModelContext(container)
        context.autosaveEnabled = false
        return (container, context)
    }

    /// The files as a killed process leaves them.
    static func killed(_ url: URL) throws -> URL {
        let copy = try newURL()
        for suffix in ["", "-wal", "-shm"] {
            let from = URL(filePath: url.path + suffix)
            if FileManager.default.fileExists(atPath: from.path) {
                try FileManager.default.copyItem(at: from, to: URL(filePath: copy.path + suffix))
            }
        }
        return copy
    }
}

@MainActor
@Suite struct UpgradeSafetyTests {
    private let listID = UUID()

    private func v1Store() throws -> URL {
        try Stores.older(than: Stores.sinceV1) { context in
            let list = Stores.row("ClearList", in: context, ["id": listID, "name": "Dinner", "emoji": "🍝", "budget": 40.0])
            for name in ["Pasta", "Leeks"] {
                _ = Stores.row("ListItem", in: context, ["id": UUID(), "name": name, "recipeSource": "Pie", "list": list])
            }
            _ = Stores.row("Recipe", in: context, ["id": UUID(), "name": "Pie", "servings": "4",
                                                   "ingredientsJSON": #"["200 g pasta","2 leeks"]"#, "list": list])
            _ = Stores.row("Recipe", in: context, ["id": UUID(), "name": "Soup"])
        }
    }

    private func expectEverything(_ context: ModelContext) throws {
        let list = try #require(try context.fetch(FetchDescriptor<ClearList>()).first)
        #expect(list.id == listID && list.name == "Dinner" && list.budget == 40)
        #expect(list.items.map(\.name).sorted() == ["Leeks", "Pasta"])
        #expect(list.items.allSatisfy { $0.recipeSource == "Pie" && $0.mealJSON == nil && $0.bookingSaidJSON == nil })
        let recipes = try context.fetch(FetchDescriptor<Recipe>()).sorted { $0.name < $1.name }
        #expect(recipes.map(\.name) == ["Pie", "Soup"])
        #expect(recipes[0].servings == "4" && recipes[0].ingredientLines == ["200 g pasta", "2 leeks"])
        #expect(recipes.allSatisfy { !$0.isFavourite && $0.tags.isEmpty })
    }

    /// Killed after the store was migrated, then again with V2's move of recipes into the library half done, then after it.
    @Test func anUpgradeKilledBetweenStepsLosesNothing() throws {
        let v1 = try v1Store()
        let (first, firstContext) = try Stores.open(v1)
        let migrated = try Stores.killed(v1)
        withExtendedLifetime((first, firstContext)) {}

        let (second, secondContext) = try Stores.open(migrated)
        try expectEverything(secondContext)
        for recipe in try secondContext.fetch(FetchDescriptor<Recipe>()) { recipe.list = nil }   // changed, not yet saved
        let midway = try Stores.killed(migrated)
        withExtendedLifetime(second) {}

        let (third, thirdContext) = try Stores.open(midway)
        try expectEverything(thirdContext)
        #expect(try thirdContext.fetch(FetchDescriptor<Recipe>()).filter { $0.list != nil }.count == 1, "the unsaved move is not there")
        #expect(RecipeLibrary.adopt(in: thirdContext) == 1)
        let adopted = try Stores.killed(midway)
        withExtendedLifetime(third) {}

        let (fourth, fourthContext) = try Stores.open(adopted)
        try expectEverything(fourthContext)
        #expect(RecipeLibrary.adopt(in: fourthContext) == 0)
        #expect(try fourthContext.fetch(FetchDescriptor<Recipe>()).allSatisfy { $0.list == nil })
        withExtendedLifetime(fourth) {}
        Stores.remove(v1, migrated, midway, adopted)
    }

    @Test func aStoreRestoredFromAnEarlierV2BuildOpens() throws {
        let meal = #"{"date":"2026-12-26","slot":"dinner"}"#
        let earlier = try Stores.older(than: Stores.sinceEarlierV2) { context in
            let project = Stores.row("ClearList", in: context, [
                "id": listID, "name": "Party", "emoji": "🍽️", "layout": "project", "projectType": "dinner_party",
                "projectBudgetMinor": 4_000, "projectBudgetCurrency": "GBP"])
            _ = Stores.row("ListItem", in: context, ["id": UUID(), "name": "Pie night", "mealJSON": meal, "list": project])
            _ = Stores.row("Recipe", in: context, ["id": UUID(), "name": "Pie", "isFavourite": true, "tagsJSON": #"["british"]"#,
                                                   "notes": "Less salt"])
        }
        let restored = try Stores.killed(earlier)   // a backup's copy, somewhere new
        let (container, context) = try Stores.open(restored)
        let project = try #require(try context.fetch(FetchDescriptor<ClearList>()).first)
        #expect(project.isProject && project.projectKind == .dinnerParty && project.projectBudget?.minor == 4_000)
        #expect(project.stayDraftJSON == nil && project.travellers == nil)
        #expect(project.items.first?.mealJSON == meal)
        let recipe = try #require(try context.fetch(FetchDescriptor<Recipe>()).first)
        #expect(recipe.isFavourite && recipe.tags == ["british"] && recipe.notes == "Less salt")
        project.travellers = 3
        try context.save()
        withExtendedLifetime(container) {}
        Stores.remove(earlier, restored)
    }
}

// MARK: - Offline edits for a project since left

@MainActor
@Suite(.serialized) final class LeftProjectOfflineTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private var server: TreeServer { device.server }

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// Edited offline; meanwhile the person left on another device (or was removed). Back online, the pull sees that
    /// before anything queued is sent: nothing is written, and the edits are dropped.
    @Test func queuedEditsAreDroppedAndNeverWritten() async throws {
        let project = ClearList(name: "Party", emoji: "🍽️")
        project.layout = ProjectLayout.project
        project.projectType = ProjectType.dinnerParty.rawValue
        project.backupAccountScope = scope
        project.isSharedRemotely = true
        project.sharedAccountScope = scope
        project.shareRole = "editor"
        project.shareOwnerId = "someone"
        device.context.insert(project)
        let kept = device.plan("Invite", in: project), doomed = device.plan("Cook", in: project)
        server.put(project.id, name: "Party", parent: nil, root: nil, owner: "someone", layout: ProjectLayout.project)
        server.putItem(kept.id, name: "Invite", in: project.id)
        server.putItem(doomed.id, name: "Cook", in: project.id)
        try await device.start()

        server.offline = true
        kept.name = "Invite everyone"
        kept.markAsUpdated()
        let added = device.plan("Tidy", in: project)
        device.engine.itemWillBeDeleted(doomed, from: project)
        device.context.delete(doomed)
        project.name = "Birthday"
        project.markAsUpdated()
        try device.context.save()
        try await Task.sleep(for: .milliseconds(700))   // the save's push waits 400 ms, then fails offline and is queued
        await device.engine.settle()
        #expect(device.engine.hasUnsentItems(in: project.id))

        server.lists[lower(project.id)] = nil   // RLS no longer shows the row
        server.items[lower(project.id)] = nil
        server.offline = false
        server.clearLog()
        device.engine.handleScenePhaseActive()
        await device.engine.settle()

        let written = server.log.filter { !$0.hasPrefix("GET ") && !$0.contains("/rpc/") }
        #expect(written.isEmpty, "\(written)")
        #expect(!device.engine.hasUnsentItems(in: project.id))
        #expect(project.shareRole == "revoked", "the copy stays, read only")
        #expect(added.name == "Tidy")

        // Nothing comes back on the next foreground either.
        device.engine.handleScenePhaseActive()
        await device.engine.settle()
        #expect(server.log.filter { !$0.hasPrefix("GET ") && !$0.contains("/rpc/") }.isEmpty)
    }
}
