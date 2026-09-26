//
//  ModelsCustomEmojiMapping.swift
//  Clearlist
//
//  Stores user-chosen emoji overrides per item name.
//  Checked before the built-in EmojiMatchingService dictionary.
//

import Foundation
import SwiftData

@Model
final class CustomEmojiMapping {
    var id: UUID = UUID()
    /// Lowercased, trimmed item name for consistent lookup.
    var itemName: String = ""
    /// The user-chosen emoji.
    var emoji: String = ""
    var updatedAt: Date = Date()

    init(
        id: UUID = UUID(),
        itemName: String,
        emoji: String,
        updatedAt: Date = .now
    ) {
        self.id = id
        self.itemName = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        self.emoji = emoji
        self.updatedAt = updatedAt
    }
}
