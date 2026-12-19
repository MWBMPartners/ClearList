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
    /// The group it is in, shown as "in {group}" under the name (docs/groups/DESIGN.md D40); nil outside a group.
    var groupName: String? = nil

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static let defaultQuery = ListEntityQuery()

    var displayRepresentation: DisplayRepresentation {
        // OWNER REVIEW: the subtitle.
        groupName.map { DisplayRepresentation(title: "\(emoji) \(name)", subtitle: "in \($0)") }
            ?? DisplayRepresentation(title: "\(emoji) \(name)")
    }
}

// MARK: - Entity Query

struct ListEntityQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [ListEntity] {
        AppGroupService.readWidgetData()
            .filter { identifiers.contains($0.id) }
            .map    { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji, groupName: $0.groupName) }
    }

    func suggestedEntities() async throws -> [ListEntity] {
        AppGroupService.readWidgetData()
            .map { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji, groupName: $0.groupName) }
    }

    func defaultResult() async -> ListEntity? {
        WidgetListSnapshot.primary(in: AppGroupService.readWidgetData(), groceryID: AppGroupService.readGroceryListID())
            .map { ListEntity(id: $0.id, name: $0.name, emoji: $0.emoji, groupName: $0.groupName) }
    }
}

// MARK: - Configuration Intent

struct SelectListIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource       = "Select List"
    static let description = IntentDescription("Choose which list to display in the widget.")

    @Parameter(title: "List")
    var list: ListEntity?

    // OWNER REVIEW: the option titles (docs/widgets/DESIGN.md W3). Existing widgets read the defaults.
    @Parameter(title: "Style", default: .matchApp)
    var style: WidgetStyleOption

    /// Redacts every name the widget draws where the system hides names: the Lock Screen and StandBy (W25).
    @Parameter(title: "Hide on Lock Screen", default: false)
    var hideOnLockScreen: Bool
}
