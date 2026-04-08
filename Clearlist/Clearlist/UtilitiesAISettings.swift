//
//  UtilitiesAISettings.swift
//  Clearlist
//
//  Centralized AI permission checks for all App Intents.
//  Stored in the shared App Group UserDefaults so intents can read them
//  without SwiftData access.
//

import Foundation
import Combine

// MARK: - AI Settings

/// Keys and helpers for AI & Automation settings.
/// All stored in the shared App Group UserDefaults so intents can read them.
enum AISettings {

    // MARK: - Keys

    static let masterKey          = "clearlist.ai.enabled"
    static let addingItemsKey     = "clearlist.ai.addingItems"
    static let readingListsKey    = "clearlist.ai.readingLists"
    static let readingSpendingKey = "clearlist.ai.readingSpending"
    static let creatingListsKey   = "clearlist.ai.creatingLists"
    static let checkingOffKey     = "clearlist.ai.checkingOff"

    // MARK: - Shared Defaults Reader

    private static var defaults: UserDefaults? {
        UserDefaults(suiteName: AppGroup.identifier)
    }

    // MARK: - Permission Checks (called by intents)

    static var isEnabled: Bool {
        defaults?.bool(forKey: masterKey) ?? false
    }

    static var canAddItems: Bool {
        isEnabled && (defaults?.bool(forKey: addingItemsKey) ?? false)
    }

    static var canReadLists: Bool {
        isEnabled && (defaults?.bool(forKey: readingListsKey) ?? false)
    }

    static var canReadSpending: Bool {
        isEnabled && (defaults?.bool(forKey: readingSpendingKey) ?? false)
    }

    static var canCreateLists: Bool {
        isEnabled && (defaults?.bool(forKey: creatingListsKey) ?? false)
    }

    static var canCheckOff: Bool {
        isEnabled && (defaults?.bool(forKey: checkingOffKey) ?? false)
    }

    // MARK: - Permission Error Helper

    static func permissionDeniedError(for action: String) -> AIPermissionError {
        if !isEnabled {
            return .aiDisabled
        }
        return .featureDisabled(action)
    }
}

// MARK: - Permission Error

enum AIPermissionError: LocalizedError {
    case aiDisabled
    case featureDisabled(String)

    var errorDescription: String? {
        switch self {
        case .aiDisabled:
            return "AI & Automation is turned off. Enable it in Clearlist Settings → AI & Automation."
        case .featureDisabled(let action):
            return "\(action) is turned off. Enable it in Clearlist Settings → AI & Automation."
        }
    }
}
