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

// MARK: - Basket Cost

enum BasketCost {
    /// The newest unit price, and its store, for every receipt item name.
    /// `receipts` must be ordered newest first.
    static func latestPrices<Receipts: Sequence>(in receipts: Receipts) -> [String: (price: Double, store: String)]
    where Receipts.Element == Receipt {
        var latest: [String: (price: Double, store: String)] = [:]
        for receipt in receipts {
            // Savings and refund lines are not the item's price.
            for item in receipt.items where item.isPurchaseLine && latest[item.normalizedName] == nil {
                latest[item.normalizedName] = (item.unitPrice, receipt.storeName)
            }
        }
        return latest
    }

    /// Basket cost over time, like-for-like: the first point fixes the basket to the
    /// items priced by then (at least half the tracked items), and every later point
    /// sums the latest prices of only those items — so an item first seen later can't
    /// look like inflation. `observations` must be in date order.
    static func series(
        _ observations: [(date: Date, prices: [(name: String, unitPrice: Double)])],
        trackedNames: Set<String>
    ) -> [(date: Date, cost: Double)] {
        var latestPrices: [String: Double] = [:]
        var basket: Set<String>?
        var points: [(date: Date, cost: Double)] = []

        for observation in observations {
            let tracked = observation.prices.filter { trackedNames.contains($0.name) }
            guard !tracked.isEmpty else { continue }
            for price in tracked { latestPrices[price.name] = price.unitPrice }

            if basket == nil, latestPrices.count >= max(1, trackedNames.count / 2) {
                basket = Set(latestPrices.keys)
            }
            guard let basket, tracked.contains(where: { basket.contains($0.name) }) else { continue }
            let cost = basket.compactMap { latestPrices[$0] }.moneySum
            points.append((observation.date, cost))
        }
        return points
    }
}
