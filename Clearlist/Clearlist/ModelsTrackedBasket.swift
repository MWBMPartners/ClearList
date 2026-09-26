//
//  ModelsTrackedBasket.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Tracked Basket

@Model
final class TrackedBasket {
    var id: UUID = UUID()
    var name: String = ""
    var emoji: String = "🛒"
    var createdAt: Date = Date()

    @Relationship(deleteRule: .cascade, inverse: \TrackedBasketItem.basket)
    var storedTrackedItems: [TrackedBasketItem]? = []

    var trackedItems: [TrackedBasketItem] {
        get { storedTrackedItems ?? [] }
        set { storedTrackedItems = newValue }
        _modify {
            var copy = storedTrackedItems ?? []
            yield &copy
            storedTrackedItems = copy
        }
    }

    init(
        name: String,
        emoji: String = "🛒",
        createdAt: Date = .now
    ) {
        self.id = UUID()
        self.name = name
        self.emoji = emoji
        self.createdAt = createdAt
    }
}

// MARK: - Tracked Basket Item

@Model
final class TrackedBasketItem {
    var id: UUID = UUID()
    var normalizedItemName: String = ""
    var displayName: String = ""
    var emoji: String = "📦"

    var basket: TrackedBasket?

    init(
        normalizedItemName: String,
        displayName: String,
        emoji: String = "📦"
    ) {
        self.id = UUID()
        self.normalizedItemName = normalizedItemName
        self.displayName = displayName
        self.emoji = emoji
    }
}

// MARK: - Weekly Essentials Template

extension TrackedBasket {
    static let weeklyEssentialsItems: [(name: String, emoji: String)] = [
        ("milk", "🥛"),
        ("bread", "🍞"),
        ("eggs", "🥚"),
        ("butter", "🧈"),
        ("chicken", "🍗"),
        ("rice", "🍚"),
        ("pasta", "🍝"),
        ("bananas", "🍌"),
        ("onions", "🧅"),
        ("potatoes", "🥔"),
    ]
}
