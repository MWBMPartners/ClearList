//
//  ServicesShoppingActivityService.swift
//  Clearlist
//
//  Manages the Shopping Mode Live Activity lifecycle.
//  Starts on Shopping Mode entry, updates on item check/uncheck,
//  and ends on Done / dismiss (with a 5-second lingering window).
//

import Foundation

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@MainActor
final class ShoppingActivityService {

    static let shared = ShoppingActivityService()
    private init() {}

    private var currentActivity: Activity<ShoppingActivityAttributes>?

    // MARK: - Start (Solo)

    func start(for list: ClearList) {
        let attrs = ShoppingActivityAttributes(
            listID:         list.id.uuidString,
            listName:       list.name,
            listEmoji:      list.emoji,
            totalItems:     list.totalCount,
            accentColorHex: list.accentColorHex,
            mode:           .solo
        )
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: list.checkedCount,
            currentAisle: nil
        )
        launchActivity(attributes: attrs, state: state)
    }

    // MARK: - Start (Combined Session)

    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String) {
        let attrs = ShoppingActivityAttributes(
            listID:         UUID().uuidString,
            listName:       name,
            listEmoji:      emoji,
            totalItems:     totalItems,
            accentColorHex: accentColorHex,
            mode:           .combined
        )
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: checkedCount,
            currentAisle: nil
        )
        launchActivity(attributes: attrs, state: state)
    }

    // MARK: - Start (Receipt Scan)

    func startReceiptScan() {
        let attrs = ShoppingActivityAttributes(
            listID:         UUID().uuidString,
            listName:       "Scanning Receipt",
            listEmoji:      "🧾",
            totalItems:     0,
            accentColorHex: "#007AFF",
            mode:           .receiptScan
        )
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: 0,
            scanItemsFound: 0,
            scanStoreName: nil
        )
        launchActivity(attributes: attrs, state: state)
    }

    // MARK: - Update (Shopping)

    func update(
        checkedCount: Int,
        currentAisle: String?,
        estimatedTotal: Double? = nil,
        aisleProgress: Int? = nil,
        totalAisles: Int? = nil,
        currentAisleItems: [LiveActivityItem]? = nil,
        totalItems: Int? = nil
    ) {
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount:      checkedCount,
            currentAisle:      currentAisle,
            estimatedTotal:    estimatedTotal,
            aisleProgress:     aisleProgress,
            totalAisles:       totalAisles,
            currentAisleItems: currentAisleItems?.prefix(5).map { $0 },
            totalItems: totalItems
        )
        push(state)
    }

    // MARK: - Update (Receipt Scan)

    func updateReceiptScan(itemsFound: Int, storeName: String?) {
        push(ShoppingActivityAttributes.ContentState(
            checkedCount:  0,
            scanItemsFound: itemsFound,
            scanStoreName:  storeName
        ))
    }

    // MARK: - End (with summary linger)

    /// Call when the user taps "Done Shopping". Activity lingers 5 s then auto-dismisses.
    func end(checkedCount: Int, total: Int) {
        guard let activity = currentActivity else { return }
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: checkedCount,
            currentAisle: nil,
            totalItems: total
        )
        let content = ActivityContent(state: state, staleDate: nil)
        Task {
            await activity.end(content, dismissalPolicy: .after(Date().addingTimeInterval(5)))
        }
        currentActivity = nil
    }

    // MARK: - End All (immediate cleanup)

    /// Call on xmark dismiss, at launch, or as an onDisappear safety net. Ends exactly the
    /// activities that exist now: they are captured before any await, so an activity a
    /// `start…` call requests right after this can never be ended by it.
    func endAll() {
        let stale = Activity<ShoppingActivityAttributes>.activities
        currentActivity = nil
        guard !stale.isEmpty else { return }
        Task {
            for activity in stale {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }

    // MARK: - Private

    /// Every start: ends any stale activity first, then requests the new one for the active account.
    private func launchActivity(
        attributes: ShoppingActivityAttributes,
        state: ShoppingActivityAttributes.ContentState
    ) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        endAll()
        var attributes = attributes
        attributes.accountScope = try? AppGroupService.activeAccountScope()
        do {
            currentActivity = try Activity.request(
                attributes: attributes,
                content:    Self.content(state),
                pushType:   nil
            )
        } catch {
            print("[ShoppingActivityService] Failed to start Live Activity: \(error.localizedDescription)")
        }
    }

    private func push(_ state: ShoppingActivityAttributes.ContentState) {
        guard let activity = currentActivity else { return }
        let content = Self.content(state)
        Task { await activity.update(content) }
    }

    /// Content goes stale after 4 h so an abandoned trip stops looking live.
    private static func content(_ state: ShoppingActivityAttributes.ContentState) -> ActivityContent<ShoppingActivityAttributes.ContentState> {
        ActivityContent(state: state, staleDate: Date().addingTimeInterval(4 * 3600))
    }
}

#else

// No-op stub for macOS (Designed for iPad) where ActivityKit is unavailable.
@MainActor
final class ShoppingActivityService {
    static let shared = ShoppingActivityService()
    private init() {}
    func start(for list: ClearList) {}
    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String) {}
    func startReceiptScan() {}
    func update(checkedCount: Int, currentAisle: String?, estimatedTotal: Double? = nil, aisleProgress: Int? = nil, totalAisles: Int? = nil, currentAisleItems: [Any]? = nil, totalItems: Int? = nil) {}
    func updateReceiptScan(itemsFound: Int, storeName: String?) {}
    func end(checkedCount: Int, total: Int) {}
    func endAll() {}
}

#endif
