//
//  ModelsUserCustomItem.swift
//  Clearlist
//
//  Auto-learned custom items that appear in Quick Add chips
//  after the user adds them 2+ times.
//

import Foundation
import SwiftData

@Model
final class UserCustomItem {
    var id: UUID = UUID()
    var name: String = ""
    var emoji: String = "📦"
    var category: AisleCategory = AisleCategory.other
    /// Raw string for `#Predicate` compatibility (enums can't be compared directly).
    var listTypeRaw: String = ListType.general.rawValue
    var useCount: Int = 0
    var lastUsedAt: Date = Date()
    var createdAt: Date = Date()

    /// Convenience accessor.
    var listType: ListType { ListType(rawValue: listTypeRaw) ?? .general }

    init(
        name: String,
        emoji: String = "📦",
        category: AisleCategory = .other,
        listTypeRaw: String = "general",
        useCount: Int = 1,
        lastUsedAt: Date = .now,
        createdAt: Date = .now
    ) {
        self.id = UUID()
        self.name = name
        self.emoji = emoji
        self.category = category
        self.listTypeRaw = listTypeRaw
        self.useCount = useCount
        self.lastUsedAt = lastUsedAt
        self.createdAt = createdAt
    }
}
