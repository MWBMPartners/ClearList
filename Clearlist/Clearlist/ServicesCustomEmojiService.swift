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
        RememberedEmoji.shared.set(emoji, for: key)
    }

    /// Forgets the user's emoji for an item name (they removed it).
    static func removeMapping(itemName: String, in context: ModelContext) {
        let key = EmojiMatchingService.key(for: itemName)
        guard !key.isEmpty else { return }
        let descriptor = FetchDescriptor<CustomEmojiMapping>(
            predicate: #Predicate<CustomEmojiMapping> { $0.itemName == key }
        )
        for mapping in (try? context.fetch(descriptor)) ?? [] { context.delete(mapping) }
        RememberedEmoji.shared.set(nil, for: key)
    }

    /// Emoji and aisle for a new list item: only an emoji the user chose for
    /// this name before (none otherwise; the app no longer picks one), and the
    /// caller's aisle else the catalog's.
    static func listItemStyle(_ name: String, category: AisleCategory? = nil,
                              in context: ModelContext) -> (emoji: String, category: AisleCategory) {
        let emoji = customEmoji(for: name, in: context) ?? ""
        if let category { return (emoji, category) }
        return (emoji, EmojiMatchingService.bestMatch(for: name)?.category ?? .other)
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

// MARK: - Remembered emoji

/// The user's chosen emoji by item name, kept in memory so rows can look one up
/// as they draw. Loaded at launch and after iCloud imports; kept current by
/// `saveMapping` and `removeMapping`.
@Observable
final class RememberedEmoji {
    static let shared = RememberedEmoji()

    private(set) var byName: [String: String] = [:]

    func reload(from context: ModelContext) {
        let mappings = (try? context.fetch(FetchDescriptor<CustomEmojiMapping>())) ?? []
        byName = Dictionary(mappings.map { ($0.itemName, $0.emoji) }, uniquingKeysWith: { first, _ in first })
    }

    func set(_ emoji: String?, for key: String) {
        byName[key] = emoji
    }
}

// MARK: - Item emoji

/// Which emoji an item shows: only one a person chose. Items no longer get an
/// emoji by themselves; those the app used to add (from its catalog, a
/// suggestion chip, or its 📦 placeholder) are hidden rather than rewritten,
/// so nothing changes in anyone's synced data.
enum ItemEmoji {
    static func shown(for item: ListItem) -> String? {
        shown(item.emoji, name: item.name, remembered: RememberedEmoji.shared.byName)
    }

    static func shown(_ emoji: String, name: String, remembered: [String: String]) -> String? {
        guard !emoji.isEmpty else { return nil }
        let key = EmojiMatchingService.key(for: name)
        if remembered[key] == emoji { return emoji }
        return automatic(for: key).contains(emoji) ? nil : emoji
    }

    /// The emoji the app would once have given an item called `key` by itself.
    static func automatic(for key: String) -> Set<String> {
        if let cached = automaticCache[key] { return cached }
        var found: Set<String> = ["📦", "📝"]
        if let match = EmojiMatchingService.bestMatch(for: key) { found.insert(match.emoji) }
        if let match = EmojiMatchingService.exactMatch(for: key) { found.insert(match.emoji) }
        if let suggested = suggestionEmoji[key] { found.insert(suggested) }
        automaticCache[key] = found
        return found
    }

    private static var automaticCache: [String: Set<String>] = [:]

    /// Every suggestion chip's emoji, by lowercased name.
    private static let suggestionEmoji: [String: String] = {
        var byName: [String: String] = [:]
        for type in ListType.allCases {
            for item in SuggestionBankService.items(for: type) {
                byName[EmojiMatchingService.key(for: item.name)] = item.emoji
            }
        }
        return byName
    }()
}
