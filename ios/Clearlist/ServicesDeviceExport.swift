//
//  ServicesDeviceExport.swift
//  Clearlist
//
//  The part of "Download My Data" that only this device (and its iCloud) holds (ClearList V2 G12): the server's export
//  has the rows it stores, but not the recipe library with its favourites, tags and notes, a personal project's links, or
//  anything on a list that was never uploaded. So V2 adds `clearlist-device-export.json`: recipes, projects with their
//  tasks and links, planned meals, what meal plans put on shopping lists, stay drafts, item details, what lists are for, what ClearList read them to be for and what was noted at home. It takes in the shared lists this account sees, so it can hold names that other people wrote there.
//

import Foundation
import SwiftData

@MainActor
enum DeviceExport {
    static let fileName = "clearlist-device-export.json"

    static func json(in context: ModelContext, now: Date = Date(), pantry: [Pantry.Entry]? = nil,
                     about: ListsAbout? = nil) throws -> Data {
        let about = about ?? InboxStore.shared.filingMemory.memory.about
        var seen: Set<UUID> = []   // iCloud can hold a list twice
        let lists = try context.fetch(FetchDescriptor<ClearList>())
            .filter { $0.isVisibleToCurrentAccount && seen.insert($0.id).inserted }
            .sorted { ($0.createdAt, $0.id.uuidString) < ($1.createdAt, $1.id.uuidString) }
        let recipes = try context.fetch(FetchDescriptor<Recipe>(sortBy: [SortDescriptor(\.createdAt)]))
            .filter(\.isVisibleToCurrentAccount)
        let names = Dictionary(lists.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
        let recipeNames = Dictionary(recipes.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })

        var projects: [[String: Any]] = [], meals: [[String: Any]] = [], shopping: [[String: Any]] = [], stays: [[String: Any]] = []
        var details: [[String: Any]] = [], purposes: [[String: Any]] = [], readings: [[String: Any]] = [], places: [[String: Any]] = []
        for list in lists {
            let items = list.items.sorted { ($0.sortOrder, $0.id.uuidString) < ($1.sortOrder, $1.id.uuidString) }
            if list.isProject || list.wasProject {
                var project: [String: Any] = ["id": id(list.id), "name": list.name, "type": list.projectType ?? ProjectType.general.rawValue,
                                              "created_at": time(list.createdAt), "archived": list.isArchived]
                project["date"] = list.eventDate.map(time)
                project["budget_minor"] = list.projectBudgetMinor
                project["budget_currency"] = list.projectBudgetCurrency
                project["tasks"] = items.map { ["name": $0.name, "done": $0.isChecked] as [String: Any] }
                project["links"] = list.localProjectLinks.map { link -> [String: Any] in
                    var row: [String: Any] = ["role": link.role.rawValue, "kind": link.kind.rawValue, "target_id": id(link.target)]
                    row["target_name"] = link.kind == .list ? names[link.target] : recipeNames[link.target]
                    return row
                }
                projects.append(project)
            }
            for item in items {
                let base: [String: Any] = ["list_id": id(list.id), "list": list.name, "item_id": id(item.id), "name": item.name]
                if let same = item.sameItemID { places.append(base.merging(["same_item_id": id(same)]) { old, _ in old }) }
                if let meal = item.mealJSON { meals.append(base.merging(["meal": value(meal)]) { old, _ in old }) }
                if let record = item.mealShoppingJSON { shopping.append(base.merging(["record": value(record)]) { old, _ in old }) }
                // All of them: where a photo was taken is only here.
                if let facts = item.factsJSON, !facts.isEmpty { details.append(base.merging(["facts": value(facts)]) { old, _ in old }) }
            }
            if let purpose = list.purpose, !purpose.isEmpty {
                purposes.append(["list_id": id(list.id), "list": list.name, "purpose": purpose])
            }
            if let entry = about?.lists[id(list.id)] {
                readings.append(["list_id": id(list.id), "list": list.name, "read_as": entry.name, "words": entry.words]
                    .merging(entry.line.map { ["line": $0] } ?? [:]) { first, _ in first })
            }
            if let draft = list.stayDraftJSON {
                stays.append(["trip_id": id(list.id), "trip": list.name, "draft": value(draft)])
            }
        }

        let document: [String: Any] = [
            "v": 1,
            "generated_at": time(now),
            "recipes": recipes.map(recipe),
            "projects": projects,
            "planned_meals": meals,
            "shopping_records": shopping,
            "stay_drafts": stays,
            "item_details": details,
            "list_purposes": purposes,
            "list_readings": readings,
            "item_places": places,
            "pantry": (pantry ?? PantryStore().entries()).map {
                ["name": $0.name, "quantity": $0.quantity, "noted_on": $0.day, "used_up": $0.gone == true]
            },
        ]
        return try JSONSerialization.data(withJSONObject: document, options: [.prettyPrinted, .sortedKeys])
    }

    private static func recipe(_ recipe: Recipe) -> [String: Any] {
        var row: [String: Any] = ["id": id(recipe.id), "name": recipe.name, "favourite": recipe.isFavourite, "tags": recipe.tags,
                                  "ingredients": value(recipe.ingredientsJSON), "instructions": value(recipe.instructionsJSON),
                                  "created_at": time(recipe.createdAt), "updated_at": time(recipe.updatedAt)]
        row["notes"] = recipe.notes
        row["source_url"] = recipe.sourceURL
        row["image_url"] = recipe.imageURL
        row["servings"] = recipe.servings
        row["prep_time"] = recipe.prepTime
        row["cook_time"] = recipe.cookTime
        row["document"] = recipe.documentJSON.map(value)
        return row
    }

    /// Stored JSON text as JSON; what can't be read goes out as the text it is, so nothing is left behind.
    private static func value(_ text: String) -> Any {
        (try? JSONSerialization.jsonObject(with: Data(text.utf8), options: [.fragmentsAllowed])) ?? text
    }

    private static func id(_ id: UUID) -> String { id.uuidString.lowercased() }
    private static func time(_ date: Date) -> String { ISO8601DateFormatter().string(from: date) }
}
