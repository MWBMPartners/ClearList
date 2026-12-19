//
//  WatchSelectListIntent.swift
//  ClearlistWatchWidgets
//
//  Which list a complication shows (docs/widgets/DESIGN.md W34). watchOS has no editing UI for a complication, so
//  `recommendations()` offers one entry per list, the first 8 in Home order, and the face's picker lists them.
//

import AppIntents
import WidgetKit

struct WatchListEntity: AppEntity {
    let id: String
    let name: String
    let emoji: String

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static let defaultQuery = WatchListEntityQuery()

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(emoji) \(name)") }

    init(_ list: WidgetListSnapshot) {
        id = list.id
        name = list.name
        emoji = list.emoji
    }
}

struct WatchListEntityQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [WatchListEntity] {
        WatchListPicks.lists().filter { identifiers.contains($0.id) }.map(WatchListEntity.init)
    }

    func suggestedEntities() async throws -> [WatchListEntity] {
        WatchListPicks.lists().map(WatchListEntity.init)
    }

    func defaultResult() async -> WatchListEntity? {
        WatchListPicks.lists().first.map(WatchListEntity.init)
    }
}

struct WatchSelectListIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Select List"
    static let description = IntentDescription("Choose which list to show.")

    @Parameter(title: "List")
    var list: WatchListEntity?
}

/// The lists a complication can show, in Home order: the featured list, then the others.
enum WatchListPicks {
    static let limit = 8

    static func order(_ lists: [WidgetListSnapshot], groceryID: String) -> [WidgetListSnapshot] {
        let featured = WidgetListSnapshot.primary(in: lists, groceryID: groceryID)
        return Array(([featured].compactMap { $0 } + lists.filter { $0.id != featured?.id }).prefix(limit))
    }

    static func lists() -> [WidgetListSnapshot] {
        order(AppGroupService.readWidgetData(), groceryID: AppGroupService.readGroceryListID() ?? "")
    }
}
