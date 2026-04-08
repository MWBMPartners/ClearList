//
//  ListItem.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import Combine
import SwiftData

@Model
final class ListItem {
    var id: UUID
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: AisleCategory
    var isChecked: Bool
    var checkedBy: String?
    var checkedAt: Date?
    var notes: String?
    var estimatedPrice: Double?
    var isRecurring: Bool
    var recurringInterval: RecurringInterval?
    var recipeSource: String?
    var addedBy: String?
    var assignedTo: String?
    var sortOrder: Int
    var createdAt: Date
    var photoData: Data?

    // Inverse relationship
    var list: ClearList?
    
    init(
        id: UUID = UUID(),
        name: String,
        emoji: String = "📦",
        quantity: Double = 1,
        unit: String = "each",
        category: AisleCategory = .other,
        isChecked: Bool = false,
        checkedBy: String? = nil,
        checkedAt: Date? = nil,
        notes: String? = nil,
        estimatedPrice: Double? = nil,
        isRecurring: Bool = false,
        recurringInterval: RecurringInterval? = nil,
        recipeSource: String? = nil,
        addedBy: String? = nil,
        assignedTo: String? = nil,
        sortOrder: Int = 0,
        createdAt: Date = Date(),
        photoData: Data? = nil
    ) {
        self.id = id
        self.name = name
        self.emoji = emoji
        self.quantity = quantity
        self.unit = unit
        self.category = category
        self.isChecked = isChecked
        self.checkedBy = checkedBy
        self.checkedAt = checkedAt
        self.notes = notes
        self.estimatedPrice = estimatedPrice
        self.isRecurring = isRecurring
        self.recurringInterval = recurringInterval
        self.recipeSource = recipeSource
        self.addedBy = addedBy
        self.assignedTo = assignedTo
        self.sortOrder = sortOrder
        self.createdAt = createdAt
        self.photoData = photoData
    }
}
// MARK: - Computed Properties

extension ListItem {
    /// Full display text for quantity and unit
    var quantityText: String {
        if quantity == 1 && unit == "each" {
            return ""
        }
        
        let formatter = NumberFormatter()
        formatter.minimumFractionDigits = 0
        formatter.maximumFractionDigits = 2
        
        let quantityStr = formatter.string(from: NSNumber(value: quantity)) ?? "\(quantity)"
        return "\(quantityStr) \(unit)"
    }
    
    /// Toggle checked state
    func toggleChecked(by userName: String? = nil) {
        isChecked.toggle()
        if isChecked {
            checkedBy = userName
            checkedAt = Date()
        } else {
            checkedBy = nil
            checkedAt = nil
        }
    }
}

