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

        /// The state as a remote count update leaves it (W27): a `.solo` activity whose pushed state has no rows, with
        /// items left, draws the first `limit` unticked rows of its list from this device's own snapshot. Names never
        /// come from the push. Any other state is returned as it is.
        func fillingRemoteRows(_ attributes: ShoppingActivityAttributes, snapshot: [WidgetListSnapshot],
                               limit: Int = 3) -> Self {
            let total = max(totalItems ?? attributes.totalItems, 0)
            guard attributes.mode == .solo, currentAisleItems == nil, checkedCount < total else { return self }
            let rows = LiveActivityRows.fallback(listID: attributes.listID, snapshot: snapshot, limit: limit)
            guard !rows.isEmpty else { return self }
            var filled = self
            filled.currentAisleItems = rows.map {
                LiveActivityItem(id: $0.id, listID: attributes.listID, name: $0.name, emoji: $0.emoji,
                                 isChecked: false, canTick: true)
            }
            return filled
        }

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
    /// Items still to collect.
    var left: Int { max(total - collected, 0) }
    /// "5 left", under the ring (OWNER REVIEW).
    var leftText: String { isComplete ? "Done" : "\(left) left" }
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
    /// False when this person's tap on the row would be refused (a viewer, or "only the adder ticks"): the island draws
    /// a bullet, not a button. Nil, as in states an older build wrote, reads as true (docs/widgets/DESIGN.md §6.1).
    var canTick: Bool? = nil

    var isTickable: Bool { canTick != false }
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
        /// `clearlist://directions?trip=<id>&plan=<id>` when the plan has a place with coordinates (§4.5). Older
        /// states have none.
        var directionsLink: String? = nil
    }
}

extension NowNextPhase {
    /// The phase of a Live Activity's state at `now`.
    init(state: TripNowNextAttributes.ContentState, now: Date) {
        self.init(start: state.start, leaveBy: state.leaveBy, now: now)
    }
}

#endif
