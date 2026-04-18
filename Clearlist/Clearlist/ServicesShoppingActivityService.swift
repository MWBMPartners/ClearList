//
//  ServicesShoppingActivityService.swift
//  Clearlist
//
//  Manages the Shopping Mode Live Activity lifecycle.
//  Starts on Shopping Mode entry, updates on item check/uncheck,
//  and ends on Done / dismiss (with a 5-second lingering window).
//

import Foundation
import OSLog

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@MainActor
final class ShoppingActivityService {

    static let shared = ShoppingActivityService()
    private init() {}

    private static let logger = Logger(subsystem: "com.mwbm.Clearlist", category: "LiveActivity")

    private var currentActivity: Activity<ShoppingActivityAttributes>?

    /// Surfaced to the UI so a banner can explain why the Live Activity didn't start.
    private(set) var lastStartFailureReason: String?

    // MARK: - Start (Solo)

    func start(for list: ClearList, mode: ShoppingActivityAttributes.ShoppingMode = .solo) {
        guard preflight() else { return }

        // Snapshot stale activities BEFORE requesting the new one. Ending them
        // asynchronously is fine — the snapshot doesn't contain the activity
        // we're about to create, so we can't race and kill it.
        endStaleSnapshot()

        let attrs = ShoppingActivityAttributes(
            listID:         list.id.uuidString,
            listName:       list.name,
            listEmoji:      list.emoji,
            totalItems:     list.totalCount,
            accentColorHex: list.accentColorHex,
            mode:           mode
        )
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: list.checkedCount,
            currentAisle: nil
        )
        launchActivity(attributes: attrs, state: state)
    }

    // MARK: - Start (Combined Session)

    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String) {
        guard preflight() else { return }
        endStaleSnapshot()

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
        guard preflight() else { return }
        endStaleSnapshot()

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

    // MARK: - Preflight

    /// Checks iOS-level authorization, logs and stores a human-readable reason on failure.
    private func preflight() -> Bool {
        let info = ActivityAuthorizationInfo()
        guard info.areActivitiesEnabled else {
            lastStartFailureReason = "Live Activities are turned off. Enable them in Settings → Clearlist → Allow Live Activities, and in Settings → Face ID & Passcode → Live Activities."
            Self.logger.error("Live Activities disabled (areActivitiesEnabled = false)")
            return false
        }
        lastStartFailureReason = nil
        return true
    }

    /// Snapshots and async-ends the set of activities that exist at call time.
    /// Safe to call before `launchActivity` — the new activity is created after
    /// this snapshot is taken, so the async cleanup cannot touch it.
    private func endStaleSnapshot() {
        let stale = Activity<ShoppingActivityAttributes>.activities
        currentActivity = nil
        guard !stale.isEmpty else { return }
        Task {
            for activity in stale {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }

    // MARK: - Update (Shopping)

    func update(
        checkedCount: Int,
        currentAisle: String?,
        estimatedTotal: Double? = nil,
        aisleProgress: Int? = nil,
        totalAisles: Int? = nil,
        currentAisleItems: [LiveActivityItem]? = nil
    ) {
        guard let activity = currentActivity else { return }
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount:      checkedCount,
            currentAisle:      currentAisle,
            estimatedTotal:    estimatedTotal,
            aisleProgress:     aisleProgress,
            totalAisles:       totalAisles,
            currentAisleItems: currentAisleItems?.prefix(5).map { $0 }
        )
        let content = ActivityContent(
            state:     state,
            staleDate: Date().addingTimeInterval(4 * 3600)
        )
        Task { await activity.update(content) }
    }

    // MARK: - Update (Receipt Scan)

    func updateReceiptScan(itemsFound: Int, storeName: String?) {
        guard let activity = currentActivity else { return }
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount:  0,
            scanItemsFound: itemsFound,
            scanStoreName:  storeName
        )
        let content = ActivityContent(
            state:     state,
            staleDate: Date().addingTimeInterval(4 * 3600)
        )
        Task { await activity.update(content) }
    }

    // MARK: - End (with summary linger)

    /// Call when the user taps "Done Shopping". Activity lingers 5 s then auto-dismisses.
    func end(checkedCount: Int, total: Int) {
        guard let activity = currentActivity else { return }
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: checkedCount,
            currentAisle: nil
        )
        let content = ActivityContent(state: state, staleDate: nil)
        Task {
            await activity.end(content, dismissalPolicy: .after(Date().addingTimeInterval(5)))
        }
        currentActivity = nil
    }

    // MARK: - End All (immediate cleanup)

    /// Call on xmark dismiss or as an onDisappear safety net.
    func endAll() {
        Task {
            for activity in Activity<ShoppingActivityAttributes>.activities {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
        currentActivity = nil
    }

    // MARK: - Private

    private func launchActivity(
        attributes: ShoppingActivityAttributes,
        state: ShoppingActivityAttributes.ContentState
    ) {
        let content = ActivityContent(
            state:     state,
            staleDate: Date().addingTimeInterval(4 * 3600)
        )
        do {
            currentActivity = try Activity.request(
                attributes: attributes,
                content:    content,
                pushType:   nil
            )
            Self.logger.info("Live Activity started for list \(attributes.listName, privacy: .public)")
        } catch {
            let reason = error.localizedDescription
            lastStartFailureReason = "Couldn't start the shopping banner: \(reason)"
            Self.logger.error("Activity.request failed: \(reason, privacy: .public)")
        }
    }
}

#else

// No-op stub for macOS (Designed for iPad) where ActivityKit is unavailable.
@MainActor
final class ShoppingActivityService {
    static let shared = ShoppingActivityService()
    private init() {}
    var lastStartFailureReason: String? { nil }
    func start(for list: ClearList, mode: String = "solo") {}
    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String) {}
    func startReceiptScan() {}
    func update(checkedCount: Int, currentAisle: String?, estimatedTotal: Double? = nil, aisleProgress: Int? = nil, totalAisles: Int? = nil, currentAisleItems: [Any]? = nil) {}
    func updateReceiptScan(itemsFound: Int, storeName: String?) {}
    func end(checkedCount: Int, total: Int) {}
    func endAll() {}
}

#endif
