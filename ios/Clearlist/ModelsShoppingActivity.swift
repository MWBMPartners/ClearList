//
//  ModelsShoppingActivity.swift
//  Clearlist
//
//  ActivityAttributes for the Shopping Mode Live Activity.
//  This file is included in both the main app and ClearlistWidget targets.
//

#if canImport(ActivityKit) && os(iOS)
import ActivityKit
import Foundation

/// Pure values, shared with the widget extension and ActivityKit's nonisolated calls.
nonisolated struct ShoppingActivityAttributes: ActivityAttributes {

    // Static — set once when the activity starts
    let listID:         String
    let listName:       String
    let listEmoji:      String
    let totalItems:     Int
    let accentColorHex: String
    let mode:           ShoppingMode
    var accountScope: String? = nil

    enum ShoppingMode: String, Codable, Hashable {
        case solo           // Single-list shopping
        case combined       // Multiple lists combined
        case receiptScan    // Receipt scanning progress
    }

    // Dynamic — updated as items are checked
    struct ContentState: Codable, Hashable {
        var checkedCount: Int
        var currentAisle: String?   // e.g. "🥦 Produce"

        // Enhanced shopping fields
        var estimatedTotal: Double?     // Running total of checked items' prices
        var aisleProgress: Int?         // Number of completed aisles
        var totalAisles: Int?           // Total aisle count

        // Receipt scan mode
        var scanItemsFound: Int?        // Items detected so far
        var scanStoreName: String?      // Detected store name

        // Interactive items for expanded Dynamic Island (max 5 for 4KB limit)
        var currentAisleItems: [LiveActivityItem]?
        var totalItems: Int? = nil

        /// This state after a tap checked or unchecked one item, for when no shopping
        /// screen is running to recompute it: a shown item flips and the count follows,
        /// clamped to `0...total`. An item not shown only moves the count when
        /// `countsUnshownItem` (it belongs to the activity's single list). Nil when nothing changes.
        func reflectingTap(itemID: String, listID: String, checked: Bool, total: Int,
                           countsUnshownItem: Bool) -> Self? {
            var state = self
            if let index = currentAisleItems?.firstIndex(where: { $0.id == itemID && $0.listID == listID }) {
                guard state.currentAisleItems?[index].isChecked != checked else { return nil }
                state.currentAisleItems?[index].isChecked = checked
            } else if !countsUnshownItem {
                return nil
            }
            let total = max(total, 0)
            let current = min(max(checkedCount, 0), total)
            state.checkedCount = checked ? (current < total ? current + 1 : total) : max(current - 1, 0)
            return state
        }

        /// The shown row to pick up next: the first unchecked one, as the shopping screen
        /// sends the current aisle in route order.
        var nextItemIndex: Int? { currentAisleItems?.firstIndex { !$0.isChecked } }
        var nextItem: LiveActivityItem? { nextItemIndex.flatMap { currentAisleItems?[$0] } }

        /// Up to `limit` shown rows with their positions, moved along so the next item
        /// stays tappable after taps ticked the rows above it.
        func islandRows(limit: Int) -> [(index: Int, item: LiveActivityItem)] {
            let items = currentAisleItems ?? []
            let limit = max(limit, 0)
            let end = max(min(items.count, limit), (nextItemIndex ?? -1) + 1)
            return (max(end - limit, 0)..<end).map { ($0, items[$0]) }
        }
    }
}

/// What a shopping trip's Live Activity shows, from its start attributes and latest state.
nonisolated struct ShoppingActivityPresentation {
    let collected: Int
    let total: Int
    let nextItem: LiveActivityItem?
    private let listName: String
    private let listEmoji: String

    init(_ attributes: ShoppingActivityAttributes, _ state: ShoppingActivityAttributes.ContentState) {
        // A combined session can change size, so the live total wins over the count at start.
        total = max(state.totalItems ?? attributes.totalItems, 0)
        collected = min(max(state.checkedCount, 0), total)
        nextItem = state.nextItem
        listName = attributes.listName
        listEmoji = attributes.listEmoji
    }

    var isComplete: Bool { total > 0 && collected == total }
    var fraction: Double { total > 0 ? Double(collected) / Double(total) : 0 }
    var countText: String { "\(collected)/\(total)" }

    /// The next item's emoji, ✅ once everything is collected, else the list's.
    var emoji: String {
        if let emoji = nextItem?.emoji.trimmingCharacters(in: .whitespacesAndNewlines), !emoji.isEmpty { return emoji }
        return isComplete ? "✅" : listEmoji
    }

    /// The next item's name, else whether the trip is done.
    var title: String { nextItem?.name ?? (isComplete ? "All collected" : listName) }

    /// The Lock Screen's main line, beside the next item's emoji.
    var headline: String { nextItem == nil ? title : "Next: \(title)" }

    var accessibilityLabel: String {
        let progress = "\(collected) of \(total) collected"
        if let nextItem { return "Next item: \(nextItem.name), \(progress)" }
        // "All 1 item collected" for a list of one (automatic grammar agreement).
        let all = String(AttributedString(localized: "All ^[\(total) item](inflect: true) collected").characters)
        return isComplete ? all : "\(listName), \(progress)"
    }
}

/// Represents a single item visible in the expanded Dynamic Island.
/// Keep this small — Live Activity ContentState has a 4KB limit.
nonisolated struct LiveActivityItem: Codable, Hashable {
    let id: String          // ListItem UUID string
    let listID: String      // ClearList UUID string
    let name: String
    let emoji: String
    var isChecked: Bool
}

/// The final-hour countdown to a list's event (the flight out, the party). Shared with the
/// widget extension, which draws it; the app starts, updates and ends it.
nonisolated struct EventCountdownAttributes: ActivityAttributes {
    let listID:         String
    let listName:       String
    let listEmoji:      String
    let accentColorHex: String

    struct ContentState: Codable, Hashable {
        /// The moment counted down to; changes if the event is moved.
        var eventDate: Date
    }
}

/// "Now and next" during a trip: the next plan, its travel and when to leave. Fixed per trip; the plan changes in
/// the content state. Shared with the widget extension, which draws it.
nonisolated struct TripNowNextAttributes: ActivityAttributes {
    let tripID:         String   // root id, lowercase
    let tripName:       String
    let tripEmoji:      String
    let accentColorHex: String

    struct ContentState: Codable, Hashable {
        var planID: String
        var stopID: String
        var day: String
        var planName: String
        /// "Next · Tower of London · 11:00" (NowNextText.caption).
        var caption: String
        var start: Date
        /// "11:00" in the stop's zone.
        var startText: String
        var leaveBy: Date?
        /// "14 min walking" (TravelText.journey).
        var journey: String?
        /// TravelText.symbol(mode): figure.walk / car.fill / tram.fill.
        var modeSymbol: String?
    }
}

extension NowNextPhase {
    /// The phase of a Live Activity's state at `now`.
    init(state: TripNowNextAttributes.ContentState, now: Date) {
        self.init(start: state.start, leaveBy: state.leaveBy, now: now)
    }
}

/// Keeps an accent readable: the lowest-contrast list colours (Amber on white, navy on black)
/// are mixed toward black or white, in 2% steps, until they reach `minimum` against the
/// background. Pure maths on "#RRGGBB" strings, shared with the widget extension.
nonisolated enum AccentContrast {
    /// WCAG's bar for large text and graphics.
    static let minimum = 3.0

    private static func channels(_ hex: String) -> (Double, Double, Double) {
        let digits = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        guard digits.count == 6, let value = UInt32(digits, radix: 16) else { return (0.5, 0.5, 0.5) }
        return (Double(value >> 16 & 0xFF) / 255, Double(value >> 8 & 0xFF) / 255, Double(value & 0xFF) / 255)
    }

    private static func luminance(_ c: (Double, Double, Double)) -> Double {
        func lin(_ v: Double) -> Double { v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(c.0) + 0.7152 * lin(c.1) + 0.0722 * lin(c.2)
    }

    /// WCAG contrast ratio, 1...21.
    static func ratio(_ a: String, _ b: String) -> Double {
        let la = luminance(channels(a)), lb = luminance(channels(b))
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /// The lowest contrast `hex` has against any of `backgrounds`.
    static func ratio(_ hex: String, onAll backgrounds: [String]) -> Double {
        backgrounds.map { ratio(hex, $0) }.min() ?? .infinity
    }

    /// `hex` laid over `background` at `opacity`, as the colour the eye sees.
    static func composited(_ hex: String, opacity: Double, over background: String) -> String {
        let a = channels(hex), b = channels(background)
        return Self.hex((b.0 + (a.0 - b.0) * opacity, b.1 + (a.1 - b.1) * opacity, b.2 + (a.2 - b.2) * opacity))
    }

    /// `hex` with `fraction` of black laid over it, as the flip clock's bottom half (7%).
    static func darkened(_ hex: String, by fraction: Double) -> String {
        let c = channels(hex)
        return Self.hex((c.0 * (1 - fraction), c.1 * (1 - fraction), c.2 * (1 - fraction)))
    }

    static func hex(_ c: (Double, Double, Double)) -> String {
        func byte(_ v: Double) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", byte(c.0), byte(c.1), byte(c.2))
    }

    /// `hex`, or the nearest mix toward black (light background) or white (dark one) that
    /// reaches `minimum` against `background`.
    static func readable(_ hex: String, on background: String, minimum: Double = AccentContrast.minimum) -> String {
        readable(hex, onAll: [background], minimum: minimum)
    }

    /// `hex`, or the nearest mix that reaches `minimum` against every one of `backgrounds` (a card and its
    /// darker half). The mix goes toward black when the first background is light, white when dark.
    static func readable(_ hex: String, onAll backgrounds: [String], minimum: Double = AccentContrast.minimum) -> String {
        if ratio(hex, onAll: backgrounds) >= minimum { return hex }
        let c = channels(hex)
        let target: Double = luminance(channels(backgrounds.first ?? "#FFFFFF")) > 0.5 ? 0 : 1
        for step in 1...50 {
            let t = Double(step) * 0.02
            let mixed = (c.0 + (target - c.0) * t, c.1 + (target - c.1) * t, c.2 + (target - c.2) * t)
            let candidate = Self.hex(mixed)
            if ratio(candidate, onAll: backgrounds) >= minimum { return candidate }
        }
        return Self.hex((target, target, target))
    }
}

#endif
