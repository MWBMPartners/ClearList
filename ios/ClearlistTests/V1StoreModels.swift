//
//  V1StoreModels.swift
//  ClearlistTests
//
//  The three models ClearList V2 Phase 6 touches, with the stored properties they had before it (main at 83d935562): a
//  store written with these is the one a released app leaves (RecipeLibraryTests). Not to be updated.
//

import Foundation
import SwiftData
@testable import Clearlist

enum V1Store {
    static let schema = Schema([V1Store.ClearList.self, V1Store.ListItem.self, V1Store.Recipe.self, StoreLayout.self])

    @Model final class ClearList {
        var id: UUID = UUID()
        var name: String = ""
        var emoji: String = "📝"
        var listType: ListType = ListType.general
        var accentColorHex: String = "#007AFF"
        var isPinned: Bool = false
        var isArchived: Bool = false
        var isPermanent: Bool = false
        var isSplit: Bool = false
        var isTemplate: Bool = false
        var eventDate: Date? = nil
        var eventPlace: String? = nil
        var eventEndDate: Date? = nil
        var placeName: String? = nil
        var placeAddress: String? = nil
        var placeLatitude: Double? = nil
        var placeLongitude: Double? = nil
        var placeMapsID: String? = nil
        var placeTimeZoneID: String? = nil
        var createdAt: Date = Date()
        var updatedAt: Date = Date()
        @Relationship(deleteRule: .cascade, inverse: \V1Store.ListItem.list) var storedItems: [V1Store.ListItem]? = []
        @Relationship(deleteRule: .cascade, inverse: \V1Store.Recipe.list) var storedRecipes: [V1Store.Recipe]? = []
        var storeLayout: StoreLayout?
        var cloudShareRecordName: String? = nil
        var isSharedRemotely: Bool = false
        var sharedAccountScope: String? = nil
        var backupAccountScope: String? = nil
        var legacyRecoveryCompleted: Bool = false
        var shareRole: String? = nil
        var shareOwnerId: String? = nil
        var budget: Double? = nil
        var archiveReason: String? = nil
        var completedAt: Date? = nil
        var weeklyBudgetResetDate: Date? = nil
        var budgetCarryover: Double? = nil
        var recurrenceFrequency: Int = 0
        var recurrenceWeekday: Int? = nil
        var recurrenceDay: Int? = nil
        var recurrenceHour: Int = 20
        var recurrenceMinute: Int = 0
        var lastResetAt: Date? = nil
        var reminderEnabled: Bool = false
        var reminderHour: Int = 17
        var reminderMinute: Int = 0
        var reminderWeekday: Int? = nil
        var reminderDate: Date? = nil
        var layout: String? = nil
        var parentListID: UUID? = nil
        var rootListID: UUID? = nil
        var sortOrderInParent: Int? = nil
        var groupID: UUID? = nil
        var ruleMembersAdd: Bool? = nil
        var ruleMembersTick: Bool? = nil
        var ruleTickApproval: Bool? = nil
        var ruleMembersClear: Bool? = nil
        var ruleMembersDeleteOwn: Bool? = nil
        var rulesFollowGroup: Bool? = nil
        var rulesRev: Int? = nil

        init(name: String) { self.name = name }
    }

    @Model final class ListItem {
        var id: UUID = UUID()
        var name: String = ""
        var emoji: String = ""
        var quantity: Double = 1
        var unit: String = "each"
        var category: AisleCategory = AisleCategory.other
        var isChecked: Bool = false
        var checkedBy: String?
        var checkedAt: Date?
        var crossedOutAt: Date? = nil
        var crossedOutBy: String? = nil
        var notes: String?
        var estimatedPrice: Double?
        var isRecurring: Bool = false
        var recurringInterval: RecurringInterval?
        var recipeSource: String?
        var addedBy: String?
        var assignedTo: String?
        var assignedToUserID: String? = nil
        var dueDate: Date? = nil
        var link: String? = nil
        var linkPriceMinor: Int64? = nil
        var linkPriceCurrency: String? = nil
        var linkPriceAt: Date? = nil
        var linkPriceKey: String? = nil
        var startAt: Date? = nil
        var endAt: Date? = nil
        var durationMinutes: Int? = nil
        var dayDate: String? = nil
        var placeName: String? = nil
        var placeAddress: String? = nil
        var placeLatitude: Double? = nil
        var placeLongitude: Double? = nil
        var placeMapsID: String? = nil
        var placeTimeZoneID: String? = nil
        var bookingRef: String? = nil
        var costMinor: Int? = nil
        var currency: String? = nil
        var travelModeToNext: String? = nil
        var addedByUserID: String? = nil
        var checkedByUserID: String? = nil
        var tickPendingBy: String? = nil
        var tickPendingAt: Date? = nil
        var tickPendingName: String? = nil
        var tickAsked: Bool? = nil
        var sortOrder: Int = 0
        var createdAt: Date = Date()
        var photoData: Data?
        var extensionToggleSequencesJSON: String?
        var list: V1Store.ClearList?

        init(name: String) { self.name = name }
    }

    @Model final class Recipe {
        var id: UUID = UUID()
        var name: String = ""
        var sourceURL: String?
        var imageURL: String?
        var servings: String?
        var prepTime: String?
        var cookTime: String?
        var ingredientsJSON: String = "[]"
        var instructionsJSON: String = "[]"
        var createdAt: Date = Date()
        var updatedAt: Date = Date()
        var list: V1Store.ClearList?

        init(name: String) { self.name = name }
    }
}
