//
//  ServicesShoppingActivityService.swift
//  Clearlist
//
//  Manages the Shopping Mode Live Activity lifecycle.
//  Starts on Shopping Mode entry, updates on item check/uncheck,
//  and ends on Done / dismiss (with a 5-second lingering window).
//  A receipt scan has its own activity, which scan updates and ends touch exclusively.
//

import Foundation

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@MainActor
final class ShoppingActivityService {

    static let shared = ShoppingActivityService()
    private init() {}

    /// Activity IDs, not `Activity` objects: each update or end looks its activity up
    /// where it runs, so a non-Sendable activity never leaves the main actor's state.
    private var shoppingActivityID: String?
    /// The receipt scan's activity and the token its scanner was given.
    private var receiptScan: (activityID: String, scanID: String)?

    // MARK: - Start (Solo)

    func start(for list: ClearList) {
        let attrs = ShoppingActivityAttributes(
            listID:         list.id.uuidString,
            listName:       list.name,
            listEmoji:      list.emoji,
            // Crossed-out items aren't part of the trip (as shopping mode's "c of t").
            totalItems:     list.countedCount,
            accentColorHex: list.accentColorHex,
            mode:           .solo
        )
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: list.checkedCount,
            currentAisle: nil
        )
        launchShopping(attributes: attrs, state: state)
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
        launchShopping(attributes: attrs, state: state)
    }

    // MARK: - Receipt Scan

    /// Starts the receipt-scan activity and returns this scan's token. Pass it to
    /// `updateReceiptScan` / `endReceiptScan` so a scan that finishes after a newer one
    /// started can't touch the newer scan's activity. A shopping trip's activity is left alone.
    @discardableResult
    func startReceiptScan() -> String {
        let scanID = UUID().uuidString
        // Any earlier scan's activity, including one an earlier process left, ends first.
        endActivities(Self.activityIDs { $0.mode == .receiptScan }, finalState: nil, policy: .immediate)
        receiptScan = nil
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return scanID }
        let attrs = ShoppingActivityAttributes(
            listID:         scanID,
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
        if let activityID = request(attributes: attrs, state: state) {
            receiptScan = (activityID, scanID)
        }
        return scanID
    }

    /// Shows scan progress on the receipt-scan activity only, never a shopping trip's;
    /// with `scanID`, only while that scan still owns the activity.
    func updateReceiptScan(itemsFound: Int, storeName: String?, scanID: String? = nil) {
        guard let scan = receiptScan, scanID == nil || scanID == scan.scanID else { return }
        push(ShoppingActivityAttributes.ContentState(
            checkedCount:  0,
            scanItemsFound: itemsFound,
            scanStoreName:  storeName
        ), to: scan.activityID, isReceiptScan: true)
    }

    /// Ends the receipt-scan activity — for the scanner instead of `endAll()`, which also
    /// ends a shopping trip's activity. With `scanID`, only that scan's activity.
    func endReceiptScan(scanID: String? = nil) {
        guard let scan = receiptScan, scanID == nil || scanID == scan.scanID else { return }
        receiptScan = nil
        endActivities([scan.activityID], finalState: nil, policy: .immediate)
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
        guard let shoppingActivityID else { return }
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount:      checkedCount,
            currentAisle:      currentAisle,
            estimatedTotal:    estimatedTotal,
            aisleProgress:     aisleProgress,
            totalAisles:       totalAisles,
            currentAisleItems: currentAisleItems?.prefix(5).map { $0 },
            totalItems: totalItems
        )
        push(state, to: shoppingActivityID, isReceiptScan: false)
    }

    // MARK: - End (with summary linger)

    /// Call when the user taps "Done Shopping". Activity lingers 5 s then auto-dismisses.
    func end(checkedCount: Int, total: Int) {
        guard let activityID = shoppingActivityID else { return }
        shoppingActivityID = nil
        let state = ShoppingActivityAttributes.ContentState(
            checkedCount: checkedCount,
            currentAisle: nil,
            totalItems: total
        )
        endActivities([activityID], finalState: state, policy: .after(Date().addingTimeInterval(5)))
    }

    // MARK: - End All (immediate cleanup)

    /// Call on xmark dismiss, at launch, or as an onDisappear safety net. Ends exactly the
    /// activities that exist now (receipt scan included): their IDs are captured before any
    /// await, so an activity a `start…` call requests right after this is never ended by it.
    func endAll() {
        let stale = Self.activityIDs { _ in true }
        shoppingActivityID = nil
        receiptScan = nil
        endActivities(stale, finalState: nil, policy: .immediate)
    }

    // MARK: - Live Activity taps without a shopping screen

    /// A Live Activity tap that relaunched the app in the background has no shopping
    /// screen to recompute the island, so the tapped activity reflects it directly. With a
    /// shopping trip running in this process, its screen refreshes the activity instead.
    func reflectTap(listID: String, itemID: String, checked: Bool) async {
        guard shoppingActivityID == nil else { return }
        await Self.reflect(listID: listID, itemID: itemID, checked: checked)
    }

    // MARK: - Private

    /// Every shopping start ends any other shopping activity (this process's or one an
    /// earlier process left); a receipt scan in progress keeps its own.
    private func launchShopping(
        attributes: ShoppingActivityAttributes,
        state: ShoppingActivityAttributes.ContentState
    ) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        let scanActivityID = receiptScan?.activityID
        endActivities(Self.activityIDs(excluding: scanActivityID), finalState: nil, policy: .immediate)
        shoppingActivityID = request(attributes: attributes, state: state)
    }

    /// Requests an activity for the active account and returns its ID.
    private func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState) -> String? {
        var attributes = attributes
        attributes.accountScope = try? AppGroupService.activeAccountScope()
        do {
            return try Activity.request(attributes: attributes, content: Self.content(state), pushType: nil).id
        } catch {
            print("[ShoppingActivityService] Failed to start Live Activity: \(error.localizedDescription)")
            return nil
        }
    }

    private func push(_ state: ShoppingActivityAttributes.ContentState, to activityID: String, isReceiptScan: Bool) {
        let content = Self.content(state)
        Task { await Self.update(activityID, with: content, isReceiptScan: isReceiptScan) }
    }

    private func endActivities(_ activityIDs: [String], finalState: ShoppingActivityAttributes.ContentState?,
                               policy: ActivityUIDismissalPolicy) {
        guard !activityIDs.isEmpty else { return }
        Task { await Self.end(activityIDs, finalState: finalState, policy: policy) }
    }

    /// Content goes stale after 4 h so an abandoned trip stops looking live.
    private nonisolated static func content(_ state: ShoppingActivityAttributes.ContentState) -> ActivityContent<ShoppingActivityAttributes.ContentState> {
        ActivityContent(state: state, staleDate: Date().addingTimeInterval(4 * 3600))
    }

    private nonisolated static func activityIDs(where include: (ShoppingActivityAttributes) -> Bool) -> [String] {
        Activity<ShoppingActivityAttributes>.activities.filter { include($0.attributes) }.map(\.id)
    }

    private nonisolated static func activityIDs(excluding activityID: String?) -> [String] {
        Activity<ShoppingActivityAttributes>.activities.map(\.id).filter { $0 != activityID }
    }

    /// Updates the activity only while it is still the kind the caller started, so scan
    /// progress never lands on a shopping trip's activity or the reverse.
    private nonisolated static func update(_ activityID: String,
                                           with content: ActivityContent<ShoppingActivityAttributes.ContentState>,
                                           isReceiptScan: Bool) async {
        guard let activity = Activity<ShoppingActivityAttributes>.activities.first(where: { $0.id == activityID }),
              (activity.attributes.mode == .receiptScan) == isReceiptScan else { return }
        await activity.update(content)
    }

    private nonisolated static func end(_ activityIDs: [String], finalState: ShoppingActivityAttributes.ContentState?,
                                        policy: ActivityUIDismissalPolicy) async {
        for activity in Activity<ShoppingActivityAttributes>.activities where activityIDs.contains(activity.id) {
            await activity.end(finalState.map { ActivityContent(state: $0, staleDate: nil) }, dismissalPolicy: policy)
        }
    }

    private nonisolated static func reflect(listID: String, itemID: String, checked: Bool) async {
        for activity in Activity<ShoppingActivityAttributes>.activities
        where activity.attributes.mode != .receiptScan
            && (activity.activityState == .active || activity.activityState == .stale) {
            let attributes = activity.attributes
            let content = activity.content
            guard let state = content.state.reflectingTap(
                itemID: itemID, listID: listID, checked: checked,
                total: content.state.totalItems ?? attributes.totalItems,
                countsUnshownItem: attributes.mode == .solo && attributes.listID == listID
            ) else { continue }
            await activity.update(ActivityContent(state: state, staleDate: content.staleDate))
        }
    }
}

/// Lets `ToggleItemIntent` (also compiled into the widget extension, which can't see this
/// service) reflect a Live Activity tap when it runs in the app process.
extension ToggleItemIntent: LiveActivityTapReflecting {
    @MainActor func reflectOnLiveActivity(listID: String, itemID: String, checked: Bool) async {
        await ShoppingActivityService.shared.reflectTap(listID: listID, itemID: itemID, checked: checked)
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
    @discardableResult func startReceiptScan() -> String { UUID().uuidString }
    func update(checkedCount: Int, currentAisle: String?, estimatedTotal: Double? = nil, aisleProgress: Int? = nil, totalAisles: Int? = nil, currentAisleItems: [Any]? = nil, totalItems: Int? = nil) {}
    func updateReceiptScan(itemsFound: Int, storeName: String?, scanID: String? = nil) {}
    func endReceiptScan(scanID: String? = nil) {}
    func end(checkedCount: Int, total: Int) {}
    func endAll() {}
}

#endif
