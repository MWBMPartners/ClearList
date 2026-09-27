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

// MARK: - Fetching

extension UserCustomItem {
    /// The user's learned items for a list type, most used first.
    static func descriptor(for listType: ListType) -> FetchDescriptor<UserCustomItem> {
        let raw = listType.rawValue
        return FetchDescriptor(
            predicate: #Predicate { $0.listTypeRaw == raw },
            sortBy: [SortDescriptor(\.useCount, order: .reverse)]
        )
    }

    /// The learned item with this name (ignoring case) for a list type. The store
    /// narrows the candidates; only those are compared in memory.
    static func named(_ name: String, listType: ListType, in context: ModelContext) -> UserCustomItem? {
        let raw = listType.rawValue
        let descriptor = FetchDescriptor<UserCustomItem>(
            predicate: #Predicate { $0.listTypeRaw == raw && $0.name.localizedStandardContains(name) }
        )
        let lower = name.lowercased()
        return (try? context.fetch(descriptor))?.first { $0.name.lowercased() == lower }
    }
}
