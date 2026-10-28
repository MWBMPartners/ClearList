//
//  WatchConnectivityManager.swift
//  ClearlistWatch
//
//  Watch-side WCSession delegate.
//  Receives list data from the iPhone and sends check-off actions back.
//

import Foundation
import WatchConnectivity
import Combine

@MainActor
final class WatchConnectivityManager: NSObject, ObservableObject {
    static let shared = WatchConnectivityManager()

    @Published var lists: [WidgetListSnapshot] = []
    @Published var groceryListID: String = ""
    @Published private(set) var isReadyForChanges = false
    @Published var syncError: String?

    private var session: WCSession
    /// Toggles sent by message and not yet acknowledged; later flushes skip them
    /// until the phone may have missed them (reachability regained, rejection).
    private var inFlight: Set<UUID> = []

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
            lists[li].items[ii].isChecked = newState
            AppGroupService.writeWidgetData(lists, accountScope: scope)
            flushPendingToggles()
        } catch { syncError = error.localizedDescription }
    }

    /// Sends each pending toggle the phone hasn't got in flight — once per flush.
    private func flushPendingToggles() {
        guard session.activationState == .activated else { return }
        do {
            let scope = try AppGroupService.activeAccountScope()
            let transferring = Set(session.outstandingUserInfoTransfers.compactMap { $0.userInfo["operationID"] as? String })
            for entry in try AppGroupService.readOrderedToggleQueue(accountScope: scope)
            where !inFlight.contains(entry.id) && !transferring.contains(entry.id.uuidString) {
                let toggle = entry.payload
                guard let source = toggle.sourceID, let sequence = toggle.sourceSequence else { throw AppGroupInboxError.corrupt }
                let payload: [String: Any] = ["type": "toggle", "listID": toggle.listID,
                    "itemID": toggle.itemID, "isChecked": toggle.targetChecked,
                    "requestedAt": toggle.requestedAt.timeIntervalSince1970,
                    "accountScope": scope, "operationID": entry.id.uuidString,
                    "sourceID": source, "sourceSequence": sequence]
                if session.isReachable {
                    inFlight.insert(entry.id)
                    let id = entry.id
                    session.sendMessage(payload, replyHandler: nil) { [weak self, session] _ in
                        // Live message failed: fall back to a durable transfer (which the
                        // `transferring` set then dedupes) and release the in-flight hold so
                        // this toggle isn't skipped on the next flush.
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

    init?(_ context: [String: Any]) {
        guard let scope = context["accountScope"] as? String else { return nil }
        accountScope = scope
        lists = context["lists"] as? Data
        groceryListID = context["groceryListID"] as? String ?? ""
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
                flushPendingToggles()
            }
        }
    }

    // Required on iOS but not watchOS
    #if os(iOS)
    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}
    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        session.activate()
    }
    #endif

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        guard session.isReachable else { return }
        Task { @MainActor in
            inFlight = []
            requestSync()
            flushPendingToggles()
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
                lists = []; groceryListID = ""; isReadyForChanges = false
                return
            }
            guard let data = context.lists,
                  let decoded = try? JSONDecoder().decode([WidgetListSnapshot].self, from: data),
                  decoded.allSatisfy({ $0.accountScope == scope }) else { return }
            try AppGroupService.activateAccountScope(scope)
            // The phone moved to this account: toggles queued for any other one can
            // never be accepted, and would otherwise sit in the outbox for good.
            try AppGroupService.discardToggles(exceptScope: scope)
            lists = decoded
            // Retain optimistic offline edits until the phone accepts them.
            for entry in try AppGroupService.readToggleQueue(accountScope: scope) {
                let toggle = entry.payload
                if let li = lists.firstIndex(where: { $0.id == toggle.listID }),
                   let ii = lists[li].items.firstIndex(where: { $0.id == toggle.itemID }) {
                    lists[li].items[ii].isChecked = toggle.targetChecked
                }
            }
            AppGroupService.writeWidgetData(lists, accountScope: scope)
            groceryListID = context.groceryListID
            AppGroupService.writeGroceryListID(groceryListID, accountScope: scope)
            isReadyForChanges = session.activationState == .activated
            flushPendingToggles()
        } catch { syncError = error.localizedDescription }
    }

    nonisolated func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any]) {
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
            do { try AppGroupService.clearToggleQueue(processedIDs: [id], accountScope: scope) }
            catch { syncError = error.localizedDescription }
            return
        }
        syncError = receipt.message
        // Older phones name no toggle: let every in-flight one be sent again.
        guard let id = receipt.operationID else { inFlight = []; return }
        inFlight.remove(id)
        // A rejected toggle for an account the Watch no longer uses can never be accepted:
        // drop it with every other one for an inactive account. (When the phone switches
        // accounts first, its next context does the same in `applyApplicationContext`.)
        guard let rejectedScope = receipt.accountScope,
              let watchScope = try? AppGroupService.activeAccountScope(),
              rejectedScope != watchScope else { return }
        do { try AppGroupService.discardToggles(exceptScope: watchScope) }
        catch { syncError = error.localizedDescription }
    }

    /// Acknowledgments sent while the Watch app is reachable.
    nonisolated func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any]
    ) {
        handleReceipt(message)
    }
}
