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

/// An activity as the service sees it: its ID, what it was started with, and what it shows now.
struct ShoppingActivitySnapshot {
    let id: String
    let attributes: ShoppingActivityAttributes
    let state: ShoppingActivityAttributes.ContentState
    let staleDate: Date?
    /// Active or stale (not ended or dismissed).
    let isCurrent: Bool
}

enum ShoppingActivityDismissal: Equatable {
    case immediate
    case after(Date)
}

/// What the service needs from the account for push-updated activities (docs/widgets/DESIGN.md §6.5): whether
/// someone is signed in, this device's APNs token (lowercase hex), and the two registration calls. Both calls ignore
/// every failure: the activity still runs, without remote updates.
@MainActor
protocol LiveActivityRegistering {
    var isAuthenticated: Bool { get }
    var deviceToken: String? { get }
    func register(deviceToken: String, lists: [UUID], activityToken: String) async
    func end(deviceToken: String) async
}

@MainActor
struct LiveActivityRegistrar: LiveActivityRegistering {
    nonisolated init() {}
    var isAuthenticated: Bool { SupabaseManager.shared.isAuthenticated }
    var deviceToken: String? { ListAlerts.shared.deviceToken }
    func register(deviceToken: String, lists: [UUID], activityToken: String) async {
        try? await SupabaseManager.shared.registerLiveActivity(deviceToken: deviceToken, lists: lists, activityToken: activityToken)
    }
    func end(deviceToken: String) async {
        try? await SupabaseManager.shared.endLiveActivity(deviceToken: deviceToken)
    }
}

/// What the service needs from ActivityKit, so tests can stand in a fake centre.
@MainActor
protocol ShoppingActivityCentre {
    /// `ActivityAuthorizationInfo().areActivitiesEnabled`.
    var areActivitiesEnabled: Bool { get }
    func activities() -> [ShoppingActivitySnapshot]
    func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                 staleDate: Date) throws -> String
    /// As `request`, with `pushType: .token` when `usesPush` (a shared list's activity, §6.5).
    func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                 staleDate: Date, usesPush: Bool) throws -> String
    /// Reports each push token the system issues for the activity (lowercase hex), and once when the activity ends or
    /// is dismissed. A centre with no push does nothing.
    func observePush(_ id: String, onToken: @escaping @MainActor (String) -> Void,
                     onEnded: @escaping @MainActor () -> Void)
    func update(_ id: String, state: ShoppingActivityAttributes.ContentState, staleDate: Date?) async
    func end(_ ids: [String], finalState: ShoppingActivityAttributes.ContentState?,
             dismissal: ShoppingActivityDismissal) async
}

extension ShoppingActivityCentre {
    func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                 staleDate: Date, usesPush: Bool) throws -> String {
        try request(attributes: attributes, state: state, staleDate: staleDate)
    }
    func observePush(_ id: String, onToken: @escaping @MainActor (String) -> Void,
                     onEnded: @escaping @MainActor () -> Void) {}
}

@MainActor
struct SystemShoppingActivityCentre: ShoppingActivityCentre {
    var areActivitiesEnabled: Bool { ActivityAuthorizationInfo().areActivitiesEnabled }

    func activities() -> [ShoppingActivitySnapshot] {
        Activity<ShoppingActivityAttributes>.activities.map {
            ShoppingActivitySnapshot(id: $0.id, attributes: $0.attributes, state: $0.content.state,
                                     staleDate: $0.content.staleDate,
                                     isCurrent: $0.activityState == .active || $0.activityState == .stale)
        }
    }

    func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                 staleDate: Date) throws -> String {
        try request(attributes: attributes, state: state, staleDate: staleDate, usesPush: false)
    }

    func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                 staleDate: Date, usesPush: Bool) throws -> String {
        try Activity.request(attributes: attributes, content: ActivityContent(state: state, staleDate: staleDate),
                             pushType: usesPush ? .token : nil).id
    }

    func observePush(_ id: String, onToken: @escaping @MainActor (String) -> Void,
                     onEnded: @escaping @MainActor () -> Void) {
        guard let activity = Activity<ShoppingActivityAttributes>.activities.first(where: { $0.id == id }) else { return }
        Task { @MainActor in
            for await token in activity.pushTokenUpdates { onToken(ListAlerts.hex(token)) }
        }
        Task { @MainActor in
            for await state in activity.activityStateUpdates where state == .ended || state == .dismissed {
                onEnded()
                break
            }
        }
    }

    func update(_ id: String, state: ShoppingActivityAttributes.ContentState, staleDate: Date?) async {
        guard let activity = Activity<ShoppingActivityAttributes>.activities.first(where: { $0.id == id }) else { return }
        await activity.update(ActivityContent(state: state, staleDate: staleDate))
    }

    func end(_ ids: [String], finalState: ShoppingActivityAttributes.ContentState?,
             dismissal: ShoppingActivityDismissal) async {
        let policy: ActivityUIDismissalPolicy
        switch dismissal {
        case .immediate: policy = .immediate
        case .after(let date): policy = .after(date)
        }
        for activity in Activity<ShoppingActivityAttributes>.activities where ids.contains(activity.id) {
            await activity.end(finalState.map { ActivityContent(state: $0, staleDate: nil) }, dismissalPolicy: policy)
        }
    }
}

@MainActor
final class ShoppingActivityService {

    static let shared = ShoppingActivityService(centre: SystemShoppingActivityCentre())

    private let centre: ShoppingActivityCentre
    private let accountScope: @MainActor () -> String?
    private let registrar: LiveActivityRegistering
    init(centre: ShoppingActivityCentre,
         accountScope: @escaping @MainActor () -> String? = { try? AppGroupService.activeAccountScope() },
         registrar: LiveActivityRegistering = LiveActivityRegistrar()) {
        self.centre = centre
        self.accountScope = accountScope
        self.registrar = registrar
    }

    /// Activity IDs, not `Activity` objects: each update or end looks its activity up
    /// where it runs, so a non-Sendable activity never leaves the main actor's state.
    private var shoppingActivityID: String?
    /// The receipt scan's activity and the token its scanner was given.
    private var receiptScan: (activityID: String, scanID: String)?
    /// The activity requested with `pushType: .token`, and the device token its registration was made under.
    private var pushed: (activityID: String, deviceToken: String)?
    /// The registration calls, one after another: an end can't overtake the register that follows it.
    private var registrationTail: Task<Void, Never>?

    /// The most shared lists one registration holds (API_CONTRACT §3.4a).
    static let maxRegisteredLists = 20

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
        launchShopping(attributes: attrs, state: state, sharedListIDs: list.isSharedRemotely ? [list.id] : [])
    }

    // MARK: - Start (Combined Session)

    /// `sharedListIDs` are the session's lists that are shared (empty for personal lists): with any, and a signed-in
    /// account with a registered push device, the activity takes counts from other members' ticks (§6.5).
    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String,
                       sharedListIDs: [UUID] = []) {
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
        launchShopping(attributes: attrs, state: state, sharedListIDs: sharedListIDs)
    }

    // MARK: - Receipt Scan

    /// Starts the receipt-scan activity and returns this scan's token. Pass it to
    /// `updateReceiptScan` / `endReceiptScan` so a scan that finishes after a newer one
    /// started can't touch the newer scan's activity. A shopping trip's activity is left alone.
    @discardableResult
    func startReceiptScan() -> String {
        let scanID = UUID().uuidString
        // Any earlier scan's activity, including one an earlier process left, ends first.
        endActivities(centre.activities().filter { $0.attributes.mode == .receiptScan }.map(\.id), finalState: nil, dismissal: .immediate)
        receiptScan = nil
        guard centre.areActivitiesEnabled else { return scanID }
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
        endActivities([scan.activityID], finalState: nil, dismissal: .immediate)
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
        endActivities([activityID], finalState: state, dismissal: .after(Date().addingTimeInterval(5)))
    }

    // MARK: - End All (immediate cleanup)

    /// Call on xmark dismiss, at launch, or as an onDisappear safety net. Ends exactly the
    /// activities that exist now (receipt scan included): their IDs are captured before any
    /// await, so an activity a `start…` call requests right after this is never ended by it.
    func endAll() {
        let running = centre.activities()
        let stale = running.map(\.id)
        shoppingActivityID = nil
        receiptScan = nil
        // An activity an earlier process left may still hold a registration: end it too (the 12 h expiry is the backstop).
        if pushed != nil || running.contains(where: { $0.attributes.mode != .receiptScan }) { endRegistration(force: true) }
        endActivities(stale, finalState: nil, dismissal: .immediate)
    }

    // MARK: - Style

    /// The style changed (`StyleStore`): each running shopping activity is updated with its own content, so the
    /// extension draws it again in the new look (W2).
    func restyle() {
        let centre = centre
        let staleDate = Self.staleDate()
        let running = centre.activities().filter { $0.isCurrent && $0.attributes.mode != .receiptScan }
        Task {
            for activity in running { await centre.update(activity.id, state: activity.state, staleDate: activity.staleDate ?? staleDate) }
        }
    }

    // MARK: - Live Activity taps without a shopping screen

    /// A Live Activity tap that relaunched the app in the background has no shopping
    /// screen to recompute the island, so the tapped activity reflects it directly. With a
    /// shopping trip running in this process, its screen refreshes the activity instead.
    func reflectTap(listID: String, itemID: String, checked: Bool) async {
        guard shoppingActivityID == nil else { return }
        for activity in centre.activities() where activity.attributes.mode != .receiptScan && activity.isCurrent {
            guard let state = activity.state.reflectingTap(
                itemID: itemID, listID: listID, checked: checked,
                total: activity.state.totalItems ?? activity.attributes.totalItems,
                countsUnshownItem: activity.attributes.mode == .solo && activity.attributes.listID == listID
            ) else { continue }
            await centre.update(activity.id, state: state, staleDate: activity.staleDate)
        }
    }

    // MARK: - Private

    /// Every shopping start ends any other shopping activity (this process's or one an
    /// earlier process left); a receipt scan in progress keeps its own.
    private func launchShopping(
        attributes: ShoppingActivityAttributes,
        state: ShoppingActivityAttributes.ContentState,
        sharedListIDs: [UUID] = []
    ) {
        guard centre.areActivitiesEnabled else { return }
        let scanActivityID = receiptScan?.activityID
        endActivities(centre.activities().map(\.id).filter { $0 != scanActivityID }, finalState: nil, dismissal: .immediate)
        // §6.5: a push-updated activity needs a shared list, a signed-in account and a registered push device.
        var lists: [UUID] = []
        for id in sharedListIDs where !lists.contains(id) && lists.count < Self.maxRegisteredLists { lists.append(id) }
        let device = registrar.isAuthenticated ? registrar.deviceToken : nil
        let usesPush = !lists.isEmpty && device != nil
        shoppingActivityID = request(attributes: attributes, state: state, usesPush: usesPush)
        if usesPush, let activityID = shoppingActivityID, let device {
            trackPush(activityID: activityID, deviceToken: device, lists: lists)
        }
    }

    /// Registers each token the system issues for the activity, and ends the registration when it ends.
    private func trackPush(activityID: String, deviceToken: String, lists: [UUID]) {
        pushed = (activityID, deviceToken)
        centre.observePush(activityID, onToken: { [weak self] hex in
            guard let self, self.pushed?.activityID == activityID else { return }
            self.enqueue { [registrar = self.registrar] in
                await registrar.register(deviceToken: deviceToken, lists: lists, activityToken: hex)
            }
        }, onEnded: { [weak self] in
            guard let self, self.pushed?.activityID == activityID else { return }
            self.endRegistration(force: false)
        })
    }

    /// Ends the server's row for this device's shopping activity (failures are ignored).
    private func endRegistration(force: Bool) {
        let device = pushed?.deviceToken ?? (force && registrar.isAuthenticated ? registrar.deviceToken : nil)
        pushed = nil
        guard let device else { return }
        enqueue { [registrar] in await registrar.end(deviceToken: device) }
    }

    private func enqueue(_ work: @escaping @MainActor () async -> Void) {
        let previous = registrationTail
        registrationTail = Task { @MainActor in
            await previous?.value
            await work()
        }
    }

    /// Requests an activity for the active account and returns its ID.
    private func request(attributes: ShoppingActivityAttributes, state: ShoppingActivityAttributes.ContentState,
                         usesPush: Bool = false) -> String? {
        var attributes = attributes
        attributes.accountScope = accountScope()
        do {
            return try centre.request(attributes: attributes, state: state, staleDate: Self.staleDate(), usesPush: usesPush)
        } catch {
            print("[ShoppingActivityService] Failed to start Live Activity: \(error.localizedDescription)")
            return nil
        }
    }

    /// Updates the activity only while it is still the kind the caller started, so scan
    /// progress never lands on a shopping trip's activity or the reverse.
    private func push(_ state: ShoppingActivityAttributes.ContentState, to activityID: String, isReceiptScan: Bool) {
        let staleDate = Self.staleDate()
        let centre = centre
        Task {
            guard let activity = centre.activities().first(where: { $0.id == activityID }),
                  (activity.attributes.mode == .receiptScan) == isReceiptScan else { return }
            await centre.update(activityID, state: state, staleDate: staleDate)
        }
    }

    private func endActivities(_ activityIDs: [String], finalState: ShoppingActivityAttributes.ContentState?,
                               dismissal: ShoppingActivityDismissal) {
        guard !activityIDs.isEmpty else { return }
        if let pushed, activityIDs.contains(pushed.activityID) { endRegistration(force: false) }
        let centre = centre
        Task { await centre.end(activityIDs, finalState: finalState, dismissal: dismissal) }
    }

    /// Content goes stale after 4 h so an abandoned trip stops looking live.
    private static func staleDate() -> Date { Date().addingTimeInterval(4 * 3600) }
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
    func startCombined(name: String, emoji: String, totalItems: Int, checkedCount: Int, accentColorHex: String,
                       sharedListIDs: [UUID] = []) {}
    @discardableResult func startReceiptScan() -> String { UUID().uuidString }
    func update(checkedCount: Int, currentAisle: String?, estimatedTotal: Double? = nil, aisleProgress: Int? = nil, totalAisles: Int? = nil, currentAisleItems: [Any]? = nil, totalItems: Int? = nil) {}
    func updateReceiptScan(itemsFound: Int, storeName: String?, scanID: String? = nil) {}
    func endReceiptScan(scanID: String? = nil) {}
    func end(checkedCount: Int, total: Int) {}
    func endAll() {}
    func restyle() {}
}

#endif
