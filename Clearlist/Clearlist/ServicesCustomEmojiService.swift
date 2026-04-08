//
//  ServicesCustomEmojiService.swift
//  Clearlist
//
//  Manages custom emoji mappings: user-chosen overrides take priority
//  over the built-in EmojiMatchingService dictionary.
//

import Foundation
import Combine
import SwiftData

struct CustomEmojiService {

    /// Returns the user's custom emoji for an item, or nil if none saved.
    static func customEmoji(for name: String, in context: ModelContext) -> String? {
        let lower = name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !lower.isEmpty else { return nil }
        let descriptor = FetchDescriptor<CustomEmojiMapping>(
            predicate: #Predicate<CustomEmojiMapping> { $0.itemName == lower }
        )
        return (try? context.fetch(descriptor))?.first?.emoji
    }

    /// Save or update a custom emoji mapping for an item name.
    static func saveMapping(itemName: String, emoji: String, in context: ModelContext) {
        let lower = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !lower.isEmpty else { return }

        let descriptor = FetchDescriptor<CustomEmojiMapping>(
            predicate: #Predicate<CustomEmojiMapping> { $0.itemName == lower }
        )
        if let existing = (try? context.fetch(descriptor))?.first {
            existing.emoji = emoji
            existing.updatedAt = .now
        } else {
            context.insert(CustomEmojiMapping(itemName: lower, emoji: emoji))
        }
    }

    /// Best emoji for an item: custom override first, then built-in dictionary.
    static func bestEmoji(for name: String, in context: ModelContext) -> String {
        customEmoji(for: name, in: context) ?? EmojiMatchingService.bestEmoji(for: name)
    }
}
