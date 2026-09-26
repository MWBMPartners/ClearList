//
//  StoreLayout.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftData

@Model
final class StoreLayout {
    var id: UUID = UUID()
    var storeName: String = ""
    var aisleOrder: [AisleCategory] = []
    
    // Inverse relationship
    var lists: [ClearList]?
    
    init(
        id: UUID = UUID(),
        storeName: String,
        aisleOrder: [AisleCategory] = AisleCategory.defaultOrder
    ) {
        self.id = id
        self.storeName = storeName
        self.aisleOrder = aisleOrder
    }
}
// MARK: - Helper Methods

extension StoreLayout {
    /// Reset to default aisle order
    func resetToDefault() {
        aisleOrder = AisleCategory.defaultOrder
    }
    
    /// Move an aisle category to a new position
    func moveCategory(_ category: AisleCategory, to index: Int) {
        aisleOrder.removeAll { $0 == category }
        aisleOrder.insert(category, at: min(index, aisleOrder.count))
    }
}

// MARK: - AisleCategory Default Order

extension AisleCategory {
    /// Default store aisle order (typical grocery store flow)
    static var defaultOrder: [AisleCategory] {
        [
            .produce,
            .bakery,
            .meatSeafood,
            .dairy,
            .frozen,
            .cannedPantry,
            .spicesCondiments,
            .snacks,
            .beverages,
            .household,
            .cleaning,
            .healthPharmacy,
            .other
        ]
    }
}

