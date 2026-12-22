//
//  DeviceExportTests.swift
//  ClearlistTests
//
//  "Download My Data" (ClearList V2 G12): what only the device holds goes into the zip beside the server's export.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct DeviceExportTests {
    @Test func recipesProjectsMealsShoppingAndStaysAreAllThere() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, Recipe.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)

        let recipe = Recipe(name: "Pie", ingredients: ["2 leeks"], instructions: ["Bake."])
        recipe.isFavourite = true
        recipe.tags = ["british"]
        recipe.notes = "Less salt"
        context.insert(recipe)

        let shop = ClearList(name: "Shop")
        context.insert(shop)
        let bought = ListItem(name: "Leeks")
        bought.mealShoppingJSON = #"{"key":"leek","link":"l","name":"Leeks"}"#
        context.insert(bought)
        bought.list = shop

        let project = ClearList(name: "Party")
        project.layout = ProjectLayout.project
        project.projectType = ProjectType.dinnerParty.rawValue
        project.projectBudget = ProjectBudget(minor: 4_000, currency: "GBP")
        context.insert(project)
        project.localProjectLinks = [LocalProjectLink(role: .shopping, kind: .list, target: shop.id),
                                     LocalProjectLink(role: .menu, kind: .recipe, target: recipe.id)]
        let meal = ListItem(name: "Pie night")
        meal.mealJSON = #"{"date":"2026-12-26","slot":"dinner"}"#
        meal.assignedTo = "Someone Else"
        context.insert(meal)
        meal.list = project

        let trip = ClearList(name: "Italy")
        trip.layout = TripLayout.itinerary
        trip.stayDraftJSON = "not json"
        context.insert(trip)
        try context.save()

        let data = try DeviceExport.json(in: context, now: Date(timeIntervalSince1970: 0))
        let document = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        func rows(_ key: String) -> [[String: Any]] { document[key] as? [[String: Any]] ?? [] }

        let saved = try #require(rows("recipes").first)
        #expect(saved["favourite"] as? Bool == true && saved["tags"] as? [String] == ["british"] && saved["notes"] as? String == "Less salt")
        #expect(saved["ingredients"] as? [String] == ["2 leeks"])
        let party = try #require(rows("projects").first)
        #expect(party["budget_minor"] as? Int == 4_000 && party["type"] as? String == "dinner_party")
        #expect((party["links"] as? [[String: Any]])?.compactMap { $0["target_name"] as? String } == ["Shop", "Pie"])
        #expect((rows("planned_meals").first?["meal"] as? [String: Any])?["slot"] as? String == "dinner")
        #expect((rows("shopping_records").first?["record"] as? [String: Any])?["key"] as? String == "leek")
        #expect(rows("stay_drafts").first?["draft"] as? String == "not json", "what can't be read goes out as it is")
        #expect(!String(decoding: data, as: UTF8.self).contains("Someone Else"))
    }

    @Test func theDeviceFileAndItsNoteAreOnlyThereWhenAsked() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "device-export-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appending(path: DeviceExport.fileName), readme = folder.appending(path: InboxExportFiles.readmeName)

        try InboxExportFiles.writeFiles(json: nil, accountJSON: Data("{}".utf8), unavailable: false, missing: [], content: folder)
        #expect(!FileManager.default.fileExists(atPath: file.path))
        #expect(try !String(contentsOf: readme, encoding: .utf8).contains(DeviceExport.fileName))

        try InboxExportFiles.writeFiles(json: nil, accountJSON: Data("{}".utf8), deviceJSON: Data("{}".utf8), unavailable: false,
                                        missing: [], content: folder)
        #expect(FileManager.default.fileExists(atPath: file.path))
        #expect(try String(contentsOf: readme, encoding: .utf8).contains(DeviceExport.fileName))
    }
}
