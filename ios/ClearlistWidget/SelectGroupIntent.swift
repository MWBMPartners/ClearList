//
//  SelectGroupIntent.swift
//  ClearlistWidget
//
//  The Group widget's configuration: which group to show (docs/widgets/DESIGN.md §5.3). The picker and the data come only
//  from `clearlist.widgetGroups`, which holds the groups this account can read (W13), so a list-only member is never
//  offered a group, and no group name reaches a widget they can see.
//

import AppIntents
import WidgetKit

// MARK: - Group entity

struct GroupEntity: AppEntity {
    let id: String   // the group root's lowercase UUID string
    let name: String
    let emoji: String

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Folder"
    static let defaultQuery = GroupEntityQuery()

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(emoji) \(name)") }

    init(_ group: WidgetGroupSnapshot) {
        id = group.id
        name = group.name
        emoji = group.emoji
    }
}

struct GroupEntityQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [GroupEntity] {
        AppGroupService.readWidgetGroups().filter { identifiers.contains($0.id) }.map(GroupEntity.init)
    }

    func suggestedEntities() async throws -> [GroupEntity] {
        AppGroupService.readWidgetGroups().map(GroupEntity.init)
    }

    /// The first group.
    func defaultResult() async -> GroupEntity? {
        AppGroupService.readWidgetGroups().first.map(GroupEntity.init)
    }
}

// MARK: - Configuration intent

struct SelectGroupIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Select Folder"
    static let description = IntentDescription("Choose which folder to display in the widget.")

    @Parameter(title: "Folder")
    var group: GroupEntity?

    // OWNER REVIEW: the option titles (docs/widgets/DESIGN.md W3).
    @Parameter(title: "Style", default: .matchApp)
    var style: WidgetStyleOption

    @Parameter(title: "Hide on Lock Screen", default: false)
    var hideOnLockScreen: Bool
}
