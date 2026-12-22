//
//  RecipeLibraryTests.swift
//  ClearlistTests
//
//  ClearList V2 Phase 6's stored fields and the recipe delete rule (docs/clearlist-v2/ARCHITECTURE.md A6): a store a
//  released app wrote opens with nothing lost; V1 still deletes a list's recipes with it; V2's library keeps them.
//  Android: `ClearlistMigrationsTest` and `RecipeLibraryTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct RecipeLibraryTests {
    /// A store file written by the models as they were, with a list, two items, its recipe and an inbox recipe.
    private func v1Store() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "v1-\(UUID().uuidString).store")
        let container = try ModelContainer(for: V1Store.schema,
                                           configurations: ModelConfiguration(schema: V1Store.schema, url: url, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = V1Store.ClearList(name: "Dinner")
        context.insert(list)
        for (name, day) in [("Pasta", nil), ("Leeks", "2026-12-26")] as [(String, String?)] {
            let item = V1Store.ListItem(name: name)
            item.recipeSource = "Pie"
            item.linkPriceMinor = 1299
            item.dayDate = day
            context.insert(item)
            item.list = list
        }
        for (name, owner) in [("Pie", list), ("Inbox soup", nil)] as [(String, V1Store.ClearList?)] {
            let recipe = V1Store.Recipe(name: name)
            recipe.ingredientsJSON = #"["200 g pasta","2 leeks"]"#
            recipe.servings = "4"
            context.insert(recipe)
            recipe.list = owner
        }
        try context.save()
        return url
    }

    private func open(_ url: URL) throws -> (ModelContainer, ModelContext) {
        let schema = Schema([ClearList.self, ListItem.self, Recipe.self, StoreLayout.self])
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
