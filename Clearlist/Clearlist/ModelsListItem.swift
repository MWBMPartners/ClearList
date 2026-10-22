//
//  ListItem.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftData

@Model
final class ListItem {
    var id: UUID = UUID()
    var name: String = ""
    /// One a person chose, else empty (see `ItemEmoji`).
    var emoji: String = ""
    var quantity: Double = 1
    var unit: String = "each"
    var category: AisleCategory = AisleCategory.other
    var isChecked: Bool = false
    var checkedBy: String?
    var checkedAt: Date?
    var notes: String?
    var estimatedPrice: Double?
    var isRecurring: Bool = false
    var recurringInterval: RecurringInterval?
    var recipeSource: String?
    var addedBy: String?
    /// Who's getting this item: a display name (see `AssignablePerson`).
    var assignedTo: String?
    /// The assignee's account when they're a member of a shared list; nil for
    /// someone without the app or on a personal list.
    var assignedToUserID: String? = nil
    /// When it should be done by (a chore, a party job); the person it's for is reminded.
    var dueDate: Date? = nil
    var sortOrder: Int = 0
    var createdAt: Date = Date()
    var photoData: Data?
    /// Highest accepted Watch sequence per source. Saved with the mutation so
    /// an older delivery remains obsolete after a crash or another batch.
    var extensionToggleSequencesJSON: String?

    // MARK: AI agent state (server-owned; see `AIItemState`)
    //
    // Set by the person's connected AI agent through Supabase and applied when
    // the row syncs; never sent back by the app. `aiStatus` is an `AIStatus`
    // raw value; `aiClaimedBy` the connected app's OAuth client id.
    var aiStatus: String = "idle"
    var aiResult: String? = nil
    var aiQuestion: String? = nil
    var aiAnswer: String? = nil
    var aiClaimedBy: String? = nil

    // Inverse relationship
    var list: ClearList?
    
    init(
        id: UUID = UUID(),
        name: String,
        emoji: String = "",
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
    var quantityText: String { QuantityFormat.text(quantity, unit: unit) }
    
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
