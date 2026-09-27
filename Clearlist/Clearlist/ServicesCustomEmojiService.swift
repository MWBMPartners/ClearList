//
//  ServicesCustomEmojiService.swift
//  Clearlist
//
//  Manages custom emoji mappings: user-chosen overrides take priority
//  over the built-in EmojiMatchingService catalog.
//

import Foundation
import SwiftData

struct CustomEmojiService {

    /// Returns the user's custom emoji for an item, or nil if none saved.
    static func customEmoji(for name: String, in context: ModelContext) -> String? {
        let key = EmojiMatchingService.key(for: name)
        guard !key.isEmpty else { return nil }
        var descriptor = FetchDescriptor<CustomEmojiMapping>(
            predicate: #Predicate<CustomEmojiMapping> { $0.itemName == key }
        )
        descriptor.fetchLimit = 1
        return (try? context.fetch(descriptor))?.first?.emoji
    }

    /// Save or update a custom emoji mapping for an item name.
    static func saveMapping(itemName: String, emoji: String, in context: ModelContext) {
        let key = EmojiMatchingService.key(for: itemName)
        guard !key.isEmpty else { return }

        let descriptor = FetchDescriptor<CustomEmojiMapping>(
            predicate: #Predicate<CustomEmojiMapping> { $0.itemName == key }
        )
        if let existing = (try? context.fetch(descriptor))?.first {
            existing.emoji = emoji
            existing.updatedAt = .now
        } else {
            context.insert(CustomEmojiMapping(itemName: key, emoji: emoji))
        }
    }

    /// Emoji and aisle for an item name. Emoji precedence: the user's saved choice
    /// (`custom`), then the caller's `suggested` emoji, then the catalog; the catalog
    /// is only searched for what the caller didn't supply.
    static func resolve(
        _ name: String,
        custom: String?,
        suggested: String? = nil,
        category: AisleCategory? = nil
    ) -> (emoji: String, category: AisleCategory) {
        if let emoji = custom ?? suggested, let category { return (emoji, category) }
        let match = EmojiMatchingService.bestMatch(for: name)
        return (custom ?? suggested ?? match?.emoji ?? "📦", category ?? match?.category ?? .other)
    }

    /// `resolve` with the user's saved emoji looked up in `context`.
    static func resolve(
        _ name: String,
        suggested: String? = nil,
        category: AisleCategory? = nil,
        in context: ModelContext
    ) -> (emoji: String, category: AisleCategory) {
        resolve(name, custom: customEmoji(for: name, in: context), suggested: suggested, category: category)
    }
}
