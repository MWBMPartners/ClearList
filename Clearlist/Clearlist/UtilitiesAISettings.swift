//
//  UtilitiesAISettings.swift
//  Clearlist
//
//  Centralized AI permission checks for all App Intents.
//  Stored in the shared App Group UserDefaults so intents can read them
//  without SwiftData access.
//

import Foundation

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

    static var canAddItems: Bool { allows(addingItemsKey, in: defaults) }

    static var canReadLists: Bool { allows(readingListsKey, in: defaults) }

    static var canReadSpending: Bool { allows(readingSpendingKey, in: defaults) }

    static var canCreateLists: Bool { allows(creatingListsKey, in: defaults) }

    static var canCheckOff: Bool { allows(checkingOffKey, in: defaults) }

    /// Sub-permissions are on by default (as Settings shows them) until the user turns one
    /// off, so an unset key allows the action; the master switch still gates them all.
    static func allows(_ key: String, in defaults: UserDefaults?) -> Bool {
        guard let defaults, defaults.bool(forKey: masterKey) else { return false }
        return defaults.object(forKey: key) as? Bool ?? true
    }

    // MARK: - Permission Error Helper

    /// Intents call this first: throws the reason `action` isn't allowed (AI off, or that permission off).
    static func require(_ allowed: Bool, for action: String) throws {
        guard !allowed else { return }
        throw isEnabled ? AIPermissionError.featureDisabled(action) : AIPermissionError.aiDisabled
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
