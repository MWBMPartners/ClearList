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

