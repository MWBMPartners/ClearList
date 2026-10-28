//
//  SelectListIntent.swift
//  ClearlistWidget
//
//  WidgetConfigurationIntent that lets users pick which list to display.
//

import AppIntents
import WidgetKit

// MARK: - List Entity

struct ListEntity: AppEntity {
    let id:    String   // ClearList UUID string
    let name:  String
    let emoji: String

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static let defaultQuery = ListEntityQuery()

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(emoji) \(name)")
    }
}

// MARK: - Entity Query

struct ListEntityQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [ListEntity] {
        AppGroupService.readWidgetData()
            .filter { identifiers.contains($0.id) }
            .map    { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }

    func suggestedEntities() async throws -> [ListEntity] {
        AppGroupService.readWidgetData()
            .map { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }

    func defaultResult() async -> ListEntity? {
        WidgetListSnapshot.primary(in: AppGroupService.readWidgetData(), groceryID: AppGroupService.readGroceryListID())
            .map { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }
}

// MARK: - Configuration Intent

struct SelectListIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource       = "Select List"
    static let description = IntentDescription("Choose which list to display in the widget.")

    @Parameter(title: "List")
    var list: ListEntity?
}
