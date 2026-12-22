//
//  RecipeLibraryTests.swift
//  ClearlistTests
//
//  ClearList V2 Phase 6's stored fields and the recipe delete rule (docs/clearlist-v2/ARCHITECTURE.md A6): a store a
//  released app wrote opens with nothing lost; V1 still deletes a list's recipes with it; V2's library keeps them.
//  Android: `ClearlistMigrationsTest` and `RecipeLibraryTest`.
//

import CoreData
import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct RecipeLibraryTests {
    private static let models: [any PersistentModel.Type] = [ClearList.self, ListItem.self, Recipe.self, StoreLayout.self]
    /// What Phase 6 added. Everything else in the three models is as a released app has it.
    private static let added = ["ListItem": ["mealJSON", "mealShoppingJSON"], "Recipe": ["documentJSON", "sharedRevision", "isFavourite", "tagsJSON", "notes"]]

    /// A store file as a released app leaves it, with a list, two items, its recipe and an inbox recipe: written by
    /// today's models, then taken back to the layout without what Phase 6 added. (A second set of model classes would do it
    /// more directly, but SwiftData crashes when two classes in a process have one entity name.)
    private func v1Store() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "v1-\(UUID().uuidString).store")
        try autoreleasepool {
            let (container, context) = try open(url)
            let list = ClearList(name: "Dinner")
            context.insert(list)
            for (name, day) in [("Pasta", nil), ("Leeks", "2026-12-26")] as [(String, String?)] {
                let item = ListItem(name: name)
                item.recipeSource = "Pie"
                item.linkPriceMinor = 1299
                item.dayDate = day
                context.insert(item)
                item.list = list
            }
            for (name, owner) in [("Pie", list), ("Inbox soup", nil)] as [(String, ClearList?)] {
                let recipe = Recipe(name: name)
                recipe.ingredientsJSON = #"["200 g pasta","2 leeks"]"#
                recipe.servings = "4"
                context.insert(recipe)
                recipe.list = owner
            }
            try context.save()
            withExtendedLifetime(container) {}
        }
        let today = try #require(NSManagedObjectModel.makeManagedObjectModel(for: Self.models))
        let released = try #require(today.copy() as? NSManagedObjectModel)
        for (name, fields) in Self.added {
            let entity = try #require(released.entitiesByName[name])
            let kept = entity.properties.filter { !fields.contains($0.name) }
            #expect(kept.count == entity.properties.count - fields.count)
            entity.properties = kept
        }
        let coordinator = NSPersistentStoreCoordinator(managedObjectModel: released)
        let store = try coordinator.addPersistentStore(type: .sqlite, at: url, options: [
            NSMigratePersistentStoresAutomaticallyOption: true, NSInferMappingModelAutomaticallyOption: true,
            NSPersistentHistoryTrackingKey: true,
        ])
        // The file is the released layout, and not today's.
        #expect(released.isConfiguration(withName: nil, compatibleWithStoreMetadata: store.metadata))
        #expect(!today.isConfiguration(withName: nil, compatibleWithStoreMetadata: store.metadata))
        try coordinator.remove(store)
        return url
    }

    private func open(_ url: URL) throws -> (ModelContainer, ModelContext) {
        let schema = Schema(Self.models)
        let container = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none))
        return (container, ModelContext(container))
    }

    private func recipes(_ context: ModelContext) throws -> [Recipe] {
        try context.fetch(FetchDescriptor<Recipe>(sortBy: [SortDescriptor(\.name)]))
    }

    @Test func aReleasedAppsStoreOpensWithEveryRowAndTheNewFieldsEmpty() throws {
        let url = try v1Store()
        var (container, context) = try open(url)
        let items = try context.fetch(FetchDescriptor<ListItem>(sortBy: [SortDescriptor(\.name)]))
        #expect(items.map(\.name) == ["Leeks", "Pasta"])
        #expect(items.allSatisfy { $0.list?.name == "Dinner" && $0.linkPriceMinor == 1299 && $0.recipeSource == "Pie" })
        #expect(items.map(\.dayDate) == ["2026-12-26", nil])
        #expect(items.allSatisfy { $0.mealJSON == nil && $0.mealShoppingJSON == nil && $0.meal == nil })
        let found = try recipes(context)
        #expect(found.map(\.name) == ["Inbox soup", "Pie"] && found.map(\.list?.name) == [nil, "Dinner"])
        #expect(found.allSatisfy { $0.ingredientsJSON == #"["200 g pasta","2 leeks"]"# && $0.documentJSON == nil && $0.sharedRevision == nil })
        #expect(found.allSatisfy { !$0.isFavourite && $0.tagsJSON == nil && $0.notes == nil })

        // The new fields are kept, with what was there.
        let meal = PlannedMeal(date: "2026-12-26", slot: .dinner, servings: 6)
        #expect(items[0].setMeal(meal))
        found[1].documentJSON = "{}"
        found[1].sharedRevision = 2
        try context.save()
        (container, context) = try open(url)
        let leeks = try #require(try context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.name == "Leeks" })).first)
        #expect(leeks.meal == meal && leeks.dayDate == "2026-12-26")
        #expect(try recipes(context).map(\.sharedRevision) == [nil, 2])
        withExtendedLifetime(container) {}
    }

    @Test func v1StillDeletesAListsRecipesWithIt() throws {
        let (container, context) = try open(try v1Store())
        context.delete(try #require(try context.fetch(FetchDescriptor<ClearList>()).first))
        try context.save()
        #expect(try recipes(context).map(\.name) == ["Inbox soup"])
        withExtendedLifetime(container) {}
    }

    @Test func anotherAccountsRecipeStaysOnItsListAndOutOfTheLibrary() throws {
        let (container, context) = try open(try v1Store())
        let list = try #require(try context.fetch(FetchDescriptor<ClearList>()).first)
        list.isSharedRemotely = true
        list.sharedAccountScope = "another-account"
        try context.save()
        #expect(RecipeLibrary.adopt(in: context) == 0)
        let kept = try #require(list.recipes.first)
        #expect(!kept.isVisibleToCurrentAccount)
        #expect(try recipes(context).filter(\.isVisibleToCurrentAccount).map(\.name) == ["Inbox soup"])
        withExtendedLifetime(container) {}
    }

    @Test func theLibraryKeepsARecipeWhenItsListIsDeleted() throws {
        let url = try v1Store()
        var (container, context) = try open(url)
        #expect(RecipeLibrary.adopt(in: context) == 1)
        #expect(RecipeLibrary.adopt(in: context) == 0)
        // Nothing but the tie to the list has changed.
        let list = try #require(try context.fetch(FetchDescriptor<ClearList>()).first)
        #expect(list.recipes.isEmpty && list.items.count == 2)
        #expect(try recipes(context).map(\.servings) == ["4", "4"])
        // Opened again, so that the rule is what is on disk, not what is in memory.
        (container, context) = try open(url)
        context.delete(try #require(try context.fetch(FetchDescriptor<ClearList>()).first))
        try context.save()
        #expect(try recipes(context).map(\.name) == ["Inbox soup", "Pie"])
        #expect(try context.fetchCount(FetchDescriptor<ListItem>()) == 0)
        withExtendedLifetime(container) {}
    }
}
