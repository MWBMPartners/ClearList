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

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static var defaultQuery = ListEntityQuery()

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
        // Default: first pinned list, or first list
        let all = AppGroupService.readWidgetData()
        let snap = all.first { $0.isPinned } ?? all.first
        return snap.map { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }
}

// MARK: - Configuration Intent

struct SelectListIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource       = "Select List"
    static var description = IntentDescription("Choose which list to display in the widget.")

    @Parameter(title: "List")
    var list: ListEntity?
}
