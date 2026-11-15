//
//  ModelsHouseholdMember.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Household Member

@Model
final class HouseholdMember {
    var id: UUID = UUID()
    var name: String = ""
    var emoji: String = "🧑"
    var colorHex: String = "#2DD4BF"
    var isCurrentUser: Bool = false
    var createdAt: Date = Date()

    init(
        name: String,
        emoji: String = "🧑",
        colorHex: String = "#2DD4BF",
        isCurrentUser: Bool = false,
        createdAt: Date = .now
    ) {
        self.id = UUID()
        self.name = name
        self.emoji = emoji
        self.colorHex = colorHex
        self.isCurrentUser = isCurrentUser
        self.createdAt = createdAt
    }
}

// MARK: - Current User

extension HouseholdMember {
    /// Every device creates its own "You" and CloudKit merges them, so keep
    /// exactly one: the oldest, with the id as tiebreak so every device keeps
    /// the same row. Receipts credited to a removed duplicate move to it.
    static func ensureSingleCurrentUser(in context: ModelContext) throws {
        let currentUsers = try context.fetch(FetchDescriptor<HouseholdMember>(
            predicate: #Predicate { $0.isCurrentUser == true }
        )).sorted { $0.createdAt != $1.createdAt ? $0.createdAt < $1.createdAt : $0.id.sortsBefore($1.id) }

        guard let survivor = currentUsers.first else {
            context.insert(HouseholdMember(name: "You", isCurrentUser: true))
            return
        }
        for duplicate in currentUsers.dropFirst() {
            let duplicateID: UUID? = duplicate.id
            let credited = try context.fetch(FetchDescriptor<Receipt>(
                predicate: #Predicate { $0.householdMemberId == duplicateID }
            ))
            for receipt in credited { receipt.householdMemberId = survivor.id }
            context.delete(duplicate)
        }
    }
}

// MARK: - Default Member Colors

extension HouseholdMember {
    static let memberColors: [(hex: String, label: String)] = [
        ("#2DD4BF", "Teal"),
        ("#FF6B6B", "Coral"),
        ("#5856D6", "Indigo"),
        ("#FFCC00", "Amber"),
        ("#34C759", "Emerald"),
        ("#FF2D55", "Rose"),
        ("#AF52DE", "Violet"),
        ("#FF9500", "Orange"),
    ]
}
