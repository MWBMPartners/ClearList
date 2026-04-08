//
//  PurchaseHistory.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import Combine
import SwiftData

@Model
final class PurchaseHistory {
    var id: UUID
    /// Normalized item name (lowercased, trimmed) for consistent frequency matching.
    var itemName: String
    var quantity: Double
    var unit: String
    var purchasedAt: Date
    var storeName: String?
    var listName: String? = nil
    var emoji: String? = nil
    var category: String? = nil

    init(
        itemName: String,
        quantity: Double,
        unit: String,
        purchasedAt: Date = .now,
        storeName: String? = nil,
        listName: String? = nil,
        emoji: String? = nil,
        category: String? = nil
    ) {
        self.id = UUID()
        self.itemName = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        self.quantity = quantity
        self.unit = unit
        self.purchasedAt = purchasedAt
        self.storeName = storeName
        self.listName = listName
        self.emoji = emoji
        self.category = category
    }
}
