//
//  WatchConnectivityManager.swift
//  ClearlistWatch
//
//  Watch-side WCSession delegate.
//  Receives list data from the iPhone and sends check-off actions back.
//

import Foundation
import WatchConnectivity
import WidgetKit
import Combine

@MainActor
final class WatchConnectivityManager: NSObject, ObservableObject {
    static let shared = WatchConnectivityManager()

    @Published var lists: [WidgetListSnapshot] = []
    @Published var groceryListID: String = ""
    /// The next plans, at most 4 (context v2); empty from an older phone.
    @Published var nowNext: [NowNextEntry] = []
    /// The cooking step in hand on the phone; nil when nothing is cooking, or from an older phone.
    @Published var cooking: CookingGlance?
    /// The phone's app style (`AppStyle` raw value); nil from an older phone, which reads as Native.
    @Published var appStyleRaw: String?
    @Published private(set) var isReadyForChanges = false
    @Published var syncError: String?
    /// Counts the phone's refusals of a queued operation, so a view can play `.error` (S54).
    @Published private(set) var rejections = 0
    /// How many adds and reviews wait for the phone.
    @Published private(set) var waitingCount = 0

    private var session: WCSession
    /// Toggles sent by message and not yet acknowledged; later flushes skip them
    /// until the phone may have missed them (reachability regained, rejection).
    private var inFlight: Set<UUID> = []
    /// The items a queued review changed, as they were, so a refusal can put them back.
    private var reviewUndo: [UUID: (listID: String, items: [WidgetItemSnapshot])] = [:]

    override init() {
        session = WCSession.default
        super.init()
        session.delegate = self
        session.activate()
        // Load cached data from App Group as initial state
        loadFromAppGroup()
    }

    private func loadFromAppGroup() {
        lists = AppGroupService.readWidgetData()
        groceryListID = AppGroupService.readGroceryListID() ?? ""
        nowNext = AppGroupService.readNowNext()
        cooking = AppGroupService.readCookingGlance()
        appStyleRaw = AppGroupService.readWidgetStyleRaw()
        refreshWaiting()
    }

    private func refreshWaiting() {
        guard let scope = try? AppGroupService.activeAccountScope() else { waitingCount = 0; return }
        waitingCount = WatchOutbox.waitingCount(scope: scope)
    }

    /// The primary grocery list, or first available list.
    var groceryList: WidgetListSnapshot? {
        WidgetListSnapshot.primary(in: lists, groceryID: groceryListID)
    }

    // MARK: - Send Toggle

    /// Checks or unchecks an item and syncs the change to the iPhone.
    func toggleItem(listID: String, itemID: String, currentlyChecked: Bool) {
        guard session.activationState == .activated else { return }
        do {
            guard let li = lists.firstIndex(where: { $0.id == listID }),
                  let ii = lists[li].items.firstIndex(where: { $0.id == itemID }),
                  let scope = lists[li].accountScope else { throw AppGroupInboxError.accountChanged }
            guard lists[li].allowsChanges else { throw AppGroupInboxError.readOnly }
            let newState = !currentlyChecked
            try AppGroupService.enqueueOrderedToggle(ToggleQueueItem(listID: listID, itemID: itemID,
                targetChecked: newState, requestedAt: .now), accountScope: scope)
            lists[li].items[ii] = WatchToggle.shown(lists[li].items[ii], targetChecked: newState)
            AppGroupService.writeWidgetData(lists, accountScope: scope)
            WidgetCenter.shared.reloadAllTimelines()
            flushOutbox()
        } catch { syncError = error.localizedDescription }
    }

    // MARK: - Standalone (W36)

    /// A standalone pull's lists, for the signed-in account `scope`: the same overlay of queued ticks and reviews as a phone
    /// context gets, and the same writes for complications.
    func applyStandalone(lists decoded: [WidgetListSnapshot], scope: String) {
        do {
            try AppGroupService.activateAccountScope(scope)
            try WatchOutbox.discard(exceptScope: scope)
            var shown = decoded
            for entry in try AppGroupService.readToggleQueue(accountScope: scope) {
                let toggle = entry.payload
                if let li = shown.firstIndex(where: { $0.id == toggle.listID }),
                   let ii = shown[li].items.firstIndex(where: { $0.id == toggle.itemID }) {
                    shown[li].items[ii] = WatchToggle.shown(shown[li].items[ii], targetChecked: toggle.targetChecked)
                }
            }
            shown = WatchReviewOverlay.apply(try AppGroupService.readWatchReviewQueue(accountScope: scope).map(\.payload), to: shown)
            lists = shown
            groceryListID = shown.first { $0.listType == "grocery" }?.id ?? ""
            var changed = AppGroupService.writeWidgetData(shown, accountScope: scope)
            changed = AppGroupService.writeGroceryListID(groceryListID, accountScope: scope) || changed
            if changed { WidgetCenter.shared.reloadAllTimelines() }
            isReadyForChanges = true
            refreshWaiting()
        } catch { syncError = error.localizedDescription }
    }

    /// Sign Out on a standalone Watch: nothing of the account stays on screen.
    func clearForSignOut() {
        try? AppGroupService.deactivateAccountScope()
        lists = []; groceryListID = ""; nowNext = []; cooking = nil; isReadyForChanges = false; waitingCount = 0
        WidgetCenter.shared.reloadAllTimelines()
    }

    /// The standalone outbox sent what it could.
    func operationsSettled() { refreshWaiting() }

    // MARK: - Add and review

    /// Queues the names in `text` for the phone to add to `listID` (S53), one `add` per name. The phone checks the
    /// List Rules again; the Watch only offers the button where `canAdd` allows it. Returns how many it queued.
    @discardableResult
    func add(listID: String, text: String) -> Int {
        do {
            guard let list = lists.first(where: { $0.id == listID }), let scope = list.accountScope else { throw AppGroupInboxError.accountChanged }
            guard WatchTick.canAdd(list) else { throw AppGroupInboxError.readOnly }
            let names = WatchAdd.names(in: text)
            for name in names {
                try AppGroupService.enqueueWatchAdd(WatchAddQueueItem(listID: listID, text: name, requestedAt: .now), accountScope: scope)
            }
            refreshWaiting()
            flushOutbox()
            return names.count
        } catch { syncError = error.localizedDescription; return 0 }
    }

    /// Queues an approval or rejection (W33). The rows leave at once; a refusal puts them back.
    func review(listID: String, itemIDs: [String], action: String) {
        do {
            guard let li = lists.firstIndex(where: { $0.id == listID }), let scope = lists[li].accountScope else { throw AppGroupInboxError.accountChanged }
            guard lists[li].isAdmin == true else { throw AppGroupInboxError.readOnly }
            let ids = Set(itemIDs.map { $0.lowercased() })
            let waiting = lists[li].items.filter { ids.contains($0.id.lowercased()) && $0.isPending == true }
            guard !waiting.isEmpty else { return }
            let id = UUID()
            let item = ReviewQueueItem(listID: listID.lowercased(), itemIDs: Array(ids.prefix(50)).sorted(), action: action, requestedAt: .now)
            try AppGroupService.enqueueWatchReview(item, accountScope: scope, operationID: id)
            reviewUndo[id] = (listID, waiting)
            lists = WatchReviewOverlay.apply([item], to: lists)
            AppGroupService.writeWidgetData(lists, accountScope: scope)
            WidgetCenter.shared.reloadAllTimelines()
            refreshWaiting()
            flushOutbox()
        } catch { syncError = error.localizedDescription }
    }

    // MARK: - Outbox

    /// Sends each queued operation (a toggle, an add, a review) the phone hasn't got in flight, once per flush. A live
    /// message while the phone is reachable, else a durable transfer. Anything sent while it is out of reach waits in
    /// the queue (S57).
    func flushOutbox() {
        // A standalone Watch sends its own queue (W36); the paired one goes through WatchConnectivity.
        if WatchStandaloneController.shared.isStandalone {
            Task { await WatchStandaloneController.shared.flush() }
            return
        }
        guard session.activationState == .activated else { return }
        do {
            let scope = try AppGroupService.activeAccountScope()
            let transferring = Set(session.outstandingUserInfoTransfers.compactMap { $0.userInfo["operationID"] as? String })
            for message in try WatchOutbox.messages(scope: scope)
            where !inFlight.contains(message.id) && !transferring.contains(message.id.uuidString) {
                let payload = message.payload
                if session.isReachable {
                    inFlight.insert(message.id)
                    let id = message.id
                    session.sendMessage(payload, replyHandler: nil) { [weak self, session] _ in
                        // Live message failed: fall back to a durable transfer (which the
                        // `transferring` set then dedupes) and release the in-flight hold so
                        // this operation isn't skipped on the next flush.
                        session.transferUserInfo(payload)
                        Task { @MainActor in self?.inFlight.remove(id) }
                    }
                } else {
                    session.transferUserInfo(payload)
                }
            }
        } catch { syncError = error.localizedDescription }
    }

    /// Ask the iPhone to push fresh data.
    func requestSync() {
        guard session.isReachable else { return }
        session.sendMessage(["type": "requestSync"], replyHandler: nil)
    }
}

// MARK: - Received payloads

/// The plain values the Watch reads from a phone application context, copied out on
/// WatchConnectivity's queue so only Sendable values cross to the main actor.
nonisolated struct PhoneListsContext: Sendable {
    let accountScope: String
    let lists: Data?
    let groceryListID: String
    /// The context's `v`: 1 from a phone from before v2 (no key).
    let version: Int
    /// The phone's `AppStyle` raw value; nil from an older phone.
    let style: String?
    /// An encoded `[NowNextEntry]`; nil from an older phone.
    let nowNext: Data?
    /// An encoded `CookingGlance`; nil when nothing is cooking.
    let cooking: Data?

    init?(_ context: [String: Any]) {
        guard let scope = context["accountScope"] as? String else { return nil }
        accountScope = scope
        lists = context["lists"] as? Data
        groceryListID = context["groceryListID"] as? String ?? ""
        version = context["v"] as? Int ?? 1
        style = (context["style"] as? String).flatMap { AppStyle(rawValue: $0) != nil ? $0 : nil }
        nowNext = context["nowNext"] as? Data
        cooking = context["cooking"] as? Data
    }

    func cookingGlance() -> CookingGlance? {
        cooking.flatMap { try? JSONDecoder().decode(CookingGlance.self, from: $0) }
    }

    /// The most next-plan entries a context is allowed to carry; more are cut.
    static let maxNowNext = 4

    /// The entries in `nowNext`, at most `maxNowNext`; empty when the key is missing or can't be read.
    func nowNextEntries() -> [NowNextEntry] {
        guard let nowNext, let entries = try? JSONDecoder().decode([NowNextEntry].self, from: nowNext) else { return [] }
        return Array(entries.prefix(Self.maxNowNext))
    }
}

/// The phone's answer to one queued toggle.
nonisolated struct PhoneToggleReceipt: Sendable {
    let accepted: Bool
    let operationID: UUID?
    let accountScope: String?
    let message: String?

    init?(_ message: [String: Any]) {
        switch message["type"] as? String {
        case "queueAccepted": accepted = true
        case "queueRejected": accepted = false
        default: return nil
        }
        operationID = (message["operationID"] as? String).flatMap(UUID.init(uuidString:))
        accountScope = message["accountScope"] as? String
        self.message = message["message"] as? String
    }
}

// MARK: - WCSessionDelegate

extension WatchConnectivityManager: WCSessionDelegate {

    nonisolated func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        let activated = activationState == .activated
        let received = activated ? PhoneListsContext(session.receivedApplicationContext) : nil
        Task { @MainActor in
            isReadyForChanges = activated
            if activated {
                inFlight = []
                // A cached optimistic toggle may be newer than the phone's
                // last context. Keep it until the phone sends a fresh update.
                if lists.isEmpty, let received { applyApplicationContext(received) }
                requestSync()
                flushOutbox()
            }
        }
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        guard session.isReachable else { return }
        Task { @MainActor in
            inFlight = []
            requestSync()
            flushOutbox()
        }
    }

    /// Receives full list data pushed from the iPhone via applicationContext.
    nonisolated func session(
        _ session: WCSession,
        didReceiveApplicationContext applicationContext: [String: Any]
    ) {
        guard let context = PhoneListsContext(applicationContext) else { return }
        Task { @MainActor in
            applyApplicationContext(context)
        }
    }

    private func applyApplicationContext(_ context: PhoneListsContext) {
        let scope = context.accountScope
        do {
            if scope.isEmpty {
                try AppGroupService.deactivateAccountScope()
                lists = []; groceryListID = ""; nowNext = []; cooking = nil; isReadyForChanges = false; waitingCount = 0
                WidgetCenter.shared.reloadAllTimelines()
                return
            }
            guard let data = context.lists,
                  let decoded = try? JSONDecoder().decode([WidgetListSnapshot].self, from: data),
                  decoded.allSatisfy({ $0.accountScope == scope }) else { return }
            try AppGroupService.activateAccountScope(scope)
            // The phone moved to this account: operations queued for any other one can
            // never be accepted, and would otherwise sit in the outbox for good.
            try WatchOutbox.discard(exceptScope: scope)
            var shown = decoded
            // Retain optimistic offline edits until the phone accepts them.
            for entry in try AppGroupService.readToggleQueue(accountScope: scope) {
                let toggle = entry.payload
                if let li = shown.firstIndex(where: { $0.id == toggle.listID }),
                   let ii = shown[li].items.firstIndex(where: { $0.id == toggle.itemID }) {
                    shown[li].items[ii] = WatchToggle.shown(shown[li].items[ii], targetChecked: toggle.targetChecked)
                }
            }
            shown = WatchReviewOverlay.apply(try AppGroupService.readWatchReviewQueue(accountScope: scope).map(\.payload), to: shown)
            lists = shown
            var changed = AppGroupService.writeWidgetData(shown, accountScope: scope)
            groceryListID = context.groceryListID
            changed = AppGroupService.writeGroceryListID(groceryListID, accountScope: scope) || changed
            // Context v2 (W32): the style and the next plans. An older phone sends neither, and nothing changes.
            if let style = context.style {
                appStyleRaw = style
                changed = AppGroupService.writeWidgetStyle(style) || changed
            }
            if context.version >= 2 {
                nowNext = context.nowNextEntries()
                changed = AppGroupService.writeNowNext(nowNext, accountScope: scope) || changed
                cooking = context.cookingGlance()
                AppGroupService.writeCookingGlance(cooking, accountScope: scope)
            }
            if changed { WidgetCenter.shared.reloadAllTimelines() }
            isReadyForChanges = session.activationState == .activated
            refreshWaiting()
            flushOutbox()
        } catch { syncError = error.localizedDescription }
    }

    nonisolated func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any]) {
        // The phone's complication transfer carries the whole context (W32), and wakes the app to apply it.
        if userInfo["type"] as? String == "context" {
            guard let context = PhoneListsContext(userInfo) else { return }
            Task { @MainActor in applyApplicationContext(context) }
            return
        }
        handleReceipt(userInfo)
    }

    private nonisolated func handleReceipt(_ message: [String: Any]) {
        guard let receipt = PhoneToggleReceipt(message) else { return }
        Task { @MainActor in
            apply(receipt)
        }
    }

    private func apply(_ receipt: PhoneToggleReceipt) {
        if receipt.accepted {
            guard let id = receipt.operationID, let scope = receipt.accountScope else { return }
            inFlight.remove(id)
            reviewUndo[id] = nil
            do { try WatchOutbox.clear([id], scope: scope) }
            catch { syncError = error.localizedDescription }
            refreshWaiting()
            return
        }
        syncError = receipt.message
        rejections += 1
        // Older phones name no toggle: let every in-flight one be sent again.
        guard let id = receipt.operationID else { inFlight = []; return }
        inFlight.remove(id)
        // A rejected toggle for an account the Watch no longer uses can never be accepted:
        // drop it with every other one for an inactive account. (When the phone switches
        // accounts first, its next context does the same in `applyApplicationContext`.)
        if let rejectedScope = receipt.accountScope,
           let watchScope = try? AppGroupService.activeAccountScope(), rejectedScope != watchScope {
            do { try WatchOutbox.discard(exceptScope: watchScope) }
            catch { syncError = error.localizedDescription }
            return
        }
        // An add or review the phone refuses (the rules, a closed list, a sign-out) would be refused every time: drop it,
        // and put a review's rows back (W33). A toggle stays queued as it always has.
        guard let scope = receipt.accountScope, let kind = WatchOutbox.kind(of: id, scope: scope), kind != .toggle else { return }
        try? WatchOutbox.clear([id], scope: scope)
        if kind == .review, let undo = reviewUndo.removeValue(forKey: id), let li = lists.firstIndex(where: { $0.id == undo.listID }) {
            let originals = Dictionary(undo.items.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            lists[li].items = lists[li].items.map { originals[$0.id] ?? $0 }
            AppGroupService.writeWidgetData(lists, accountScope: scope)
            WidgetCenter.shared.reloadAllTimelines()
        }
        refreshWaiting()
    }

    /// Acknowledgments sent while the Watch app is reachable.
    nonisolated func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any]
    ) {
        handleReceipt(message)
    }
}
