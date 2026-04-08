//
//  ServicesEngagementTracker.swift
//  Clearlist
//
//  Tracks how users interact with suggestions, notifications, and feature prompts.
//  Features that are consistently dismissed get their prominence reduced over time;
//  features that are engaged with maintain or increase prominence.
//
//  Engagement scoring:
//    - Each feature starts with a score of 1.0 (full prominence)
//    - Interaction (tap/use) adds +0.15 (capped at 1.0)
//    - Dismissal subtracts -0.1
//    - Ignoring (shown but no action) subtracts -0.02
//    - Score decays naturally by -0.01 per day of non-use
//    - Score is clamped to [0.0, 1.0]
//
//  Prominence levels based on score:
//    - 0.7–1.0: Full (normal display)
//    - 0.4–0.7: Reduced (smaller/less frequent)
//    - 0.15–0.4: Minimal (collapsed/hidden by default)
//    - 0.0–0.15: Suppressed (not shown unless user seeks it out)
//

import Foundation
import Combine

// MARK: - Feature Keys

/// Features whose prominence adapts based on user engagement.
enum EngageableFeature: String, CaseIterable, Codable {
    // Suggestions
    case timeSuggestions       = "timeSuggestions"
    case seasonalSuggestions   = "seasonalSuggestions"
    case duplicateWarnings     = "duplicateWarnings"
    case smartReorder          = "smartReorder"
    case frequentlyBought      = "frequentlyBought"
    case shakeSuggest          = "shakeSuggest"

    // Notifications
    case restockReminders      = "restockReminders"
    case budgetAlerts          = "budgetAlerts"
    case storeArrival          = "storeArrival"

    // Feature prompts
    case nlInputHint           = "nlInputHint"
    case receiptScanHint       = "receiptScanHint"
    case priceComparisonHint   = "priceComparisonHint"

    var displayName: String {
        switch self {
        case .timeSuggestions:     return "Day/time suggestions"
        case .seasonalSuggestions: return "Seasonal suggestions"
        case .duplicateWarnings:   return "Duplicate warnings"
        case .smartReorder:        return "Smart reorder"
        case .frequentlyBought:    return "Frequently bought together"
        case .shakeSuggest:        return "Shake to suggest"
        case .restockReminders:    return "Restock reminders"
        case .budgetAlerts:        return "Budget alerts"
        case .storeArrival:        return "Store arrival alerts"
        case .nlInputHint:         return "Natural language input hints"
        case .receiptScanHint:     return "Receipt scan hints"
        case .priceComparisonHint: return "Price comparison hints"
        }
    }
}

// MARK: - Engagement Event

enum EngagementEvent {
    /// User tapped/used the feature
    case interacted
    /// User explicitly dismissed (X button, swipe away)
    case dismissed
    /// Feature was shown but user took no action (timeout, navigated away)
    case ignored
}

// MARK: - Prominence Level

enum ProminenceLevel: Int, Comparable {
    case full       = 3   // 0.7–1.0: Normal display
    case reduced    = 2   // 0.4–0.7: Smaller/less frequent
    case minimal    = 1   // 0.15–0.4: Collapsed/hidden by default
    case suppressed = 0   // 0.0–0.15: Not shown

    static func < (lhs: ProminenceLevel, rhs: ProminenceLevel) -> Bool {
        lhs.rawValue < rhs.rawValue
    }
}

// MARK: - Stored Engagement Data

private struct EngagementData: Codable {
    var score: Double
    var interactionCount: Int
    var dismissCount: Int
    var ignoreCount: Int
    var lastEventDate: Date
    var lastDecayDate: Date

    static let initial = EngagementData(
        score: 1.0,
        interactionCount: 0,
        dismissCount: 0,
        ignoreCount: 0,
        lastEventDate: Date(),
        lastDecayDate: Date()
    )
}

// MARK: - Engagement Tracker

final class EngagementTracker {

    static let shared = EngagementTracker()

    private let storageKey = "clearlist.engagement"
    private let interactDelta: Double  =  0.15
    private let dismissDelta: Double   = -0.1
    private let ignoreDelta: Double    = -0.02
    private let dailyDecay: Double     = -0.01
    private let minScore: Double       =  0.0
    private let maxScore: Double       =  1.0

    private var cache: [String: EngagementData] = [:]
    private var loaded = false

    private init() {}

    // MARK: - Public API

    /// Records an engagement event for a feature.
    func record(_ event: EngagementEvent, for feature: EngageableFeature) {
        ensureLoaded()
        var data = cache[feature.rawValue] ?? .initial

        switch event {
        case .interacted:
            data.score += interactDelta
            data.interactionCount += 1
        case .dismissed:
            data.score += dismissDelta
            data.dismissCount += 1
        case .ignored:
            data.score += ignoreDelta
            data.ignoreCount += 1
        }

        data.score = max(minScore, min(maxScore, data.score))
        data.lastEventDate = Date()
        cache[feature.rawValue] = data
        persist()
    }

    /// Returns the current engagement score (0.0–1.0) for a feature.
    func score(for feature: EngageableFeature) -> Double {
        ensureLoaded()
        var data = cache[feature.rawValue] ?? .initial
        applyTimeDecay(&data)
        cache[feature.rawValue] = data
        return data.score
    }

    /// Returns the prominence level for a feature based on its engagement score.
    func prominence(for feature: EngageableFeature) -> ProminenceLevel {
        let s = score(for: feature)
        if s >= 0.7  { return .full }
        if s >= 0.4  { return .reduced }
        if s >= 0.15 { return .minimal }
        return .suppressed
    }

    /// Whether a feature should be shown at all (score > 0.15).
    func shouldShow(_ feature: EngageableFeature) -> Bool {
        prominence(for: feature) != .suppressed
    }

    /// Whether a feature should show at full prominence (score >= 0.7).
    func isFullProminence(_ feature: EngageableFeature) -> Bool {
        prominence(for: feature) == .full
    }

    /// Resets a feature's engagement to full prominence.
    /// Called when a user explicitly re-enables a feature in settings.
    func reset(_ feature: EngageableFeature) {
        ensureLoaded()
        cache[feature.rawValue] = .initial
        persist()
    }

    /// Resets all feature engagement scores.
    func resetAll() {
        cache = [:]
        persist()
    }

    /// Returns engagement stats for display in settings.
    func stats(for feature: EngageableFeature) -> (interactions: Int, dismissals: Int, score: Double) {
        ensureLoaded()
        let data = cache[feature.rawValue] ?? .initial
        return (data.interactionCount, data.dismissCount, data.score)
    }

    /// The maximum number of notifications/suggestions per day based on engagement.
    /// Full prominence: unlimited. Reduced: 3/day. Minimal: 1/day. Suppressed: 0.
    func dailyLimit(for feature: EngageableFeature) -> Int {
        switch prominence(for: feature) {
        case .full:       return .max
        case .reduced:    return 3
        case .minimal:    return 1
        case .suppressed: return 0
        }
    }

    // MARK: - Time Decay

    /// Applies time-based decay to a feature's score.
    /// Score decays by 0.01 per day of non-interaction, down to 0.3 minimum
    /// (time decay alone won't suppress — only active dismissals do that).
    private func applyTimeDecay(_ data: inout EngagementData) {
        let daysSinceLastEvent = Date().timeIntervalSince(data.lastDecayDate) / 86400
        guard daysSinceLastEvent >= 1 else { return }

        let daysToDecay = Int(daysSinceLastEvent)
        let decayAmount = Double(daysToDecay) * dailyDecay
        // Time decay has a floor of 0.3 — only active dismissals push below
        data.score = max(0.3, data.score + decayAmount)
        data.lastDecayDate = Date()
    }

    // MARK: - Storage

    private func ensureLoaded() {
        guard !loaded else { return }
        loaded = true

        guard let data = UserDefaults.standard.data(forKey: storageKey),
              let decoded = try? JSONDecoder().decode([String: EngagementData].self, from: data) else {
            return
        }
        cache = decoded
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(cache) else { return }
        UserDefaults.standard.set(data, forKey: storageKey)
    }
}
