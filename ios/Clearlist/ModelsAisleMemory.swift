//
//  ModelsAisleMemory.swift
//  Clearlist
//
//  Created by Xavi Manasse on 27/02/2026.
//

import Foundation
import SwiftData

// MARK: - Shopping Path Record

/// Records the category check-off sequence for a single shopping trip.
/// Used by AisleMemoryService to learn the user's typical route through a store.
@Model
final class ShoppingPathRecord {
    var id: UUID = UUID()
    var storeName: String = ""
    var categorySequence: [String] = []
    var recordedAt: Date = Date()
    var itemCount: Int = 0

    init(
        storeName: String,
        categorySequence: [String],
        itemCount: Int,
        recordedAt: Date = .now
    ) {
        self.id = UUID()
        self.storeName = ShoppingPathRecord.storeKey(storeName)
        self.categorySequence = categorySequence
        self.recordedAt = recordedAt
        self.itemCount = itemCount
    }

    /// How aisle memory keys a store: lowercased and trimmed.
    static func storeKey(_ storeName: String) -> String {
        storeName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

// MARK: - Learned Store Layout

/// A learned aisle ordering for a specific store, derived from multiple ShoppingPathRecords.
/// Confidence indicates how consistent the user's route has been across trips.
@Model
final class LearnedStoreLayout {
    var id: UUID = UUID()
    var storeName: String = ""
    var learnedOrder: [String] = []
    var confidence: Double = 0
    var tripCount: Int = 0
    var lastUpdatedAt: Date = Date()

    init(
        storeName: String,
        learnedOrder: [String],
        confidence: Double,
        tripCount: Int,
        lastUpdatedAt: Date = .now
    ) {
        self.id = UUID()
        self.storeName = ShoppingPathRecord.storeKey(storeName)
        self.learnedOrder = learnedOrder
        self.confidence = confidence
        self.tripCount = tripCount
        self.lastUpdatedAt = lastUpdatedAt
    }

    /// The learned order as AisleCategory values
    var aisleOrder: [AisleCategory] {
        learnedOrder.compactMap { AisleCategory(rawValue: $0) }
    }
}
