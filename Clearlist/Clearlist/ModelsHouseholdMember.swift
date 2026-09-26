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
