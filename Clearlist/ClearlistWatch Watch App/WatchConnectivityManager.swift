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
    @Published var isPhoneReachable = false
    @Published private(set) var isReadyForChanges = false
    @Published var syncError: String?
    @Published var lastSyncDate: Date?

    private var session: WCSession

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
        lists.first(where: { $0.id == groceryListID })
            ?? lists.first(where: { $0.isPinned })
            ?? lists.first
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

    private func flushPendingToggles() {
        guard session.activationState == .activated else { return }
        do {
            let scope = try AppGroupService.activeAccountScope()
            for entry in try AppGroupService.readOrderedToggleQueue(accountScope: scope) {
                let toggle = entry.payload
                guard let source = toggle.sourceID, let sequence = toggle.sourceSequence else { throw AppGroupInboxError.corrupt }
                let payload: [String: Any] = ["type": "toggle", "listID": toggle.listID,
                    "itemID": toggle.itemID, "isChecked": toggle.targetChecked,
                    "requestedAt": toggle.requestedAt.timeIntervalSince1970,
                    "accountScope": scope, "operationID": entry.id.uuidString,
                    "sourceID": source, "sourceSequence": sequence]
                if session.isReachable {
                    session.sendMessage(payload, replyHandler: nil) { [session] _ in session.transferUserInfo(payload) }
                } else if !session.outstandingUserInfoTransfers.contains(where: { $0.userInfo["operationID"] as? String == entry.id.uuidString }) {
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

// MARK: - WCSessionDelegate

extension WatchConnectivityManager: WCSessionDelegate {

    nonisolated func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        Task { @MainActor in
            isPhoneReachable = session.isReachable
            isReadyForChanges = activationState == .activated
            if activationState == .activated {
                // A cached optimistic toggle may be newer than the phone's
                // last context. Keep it until the phone sends a fresh update.
                if lists.isEmpty { applyApplicationContext(session.receivedApplicationContext) }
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
        Task { @MainActor in
            isPhoneReachable = session.isReachable
            if session.isReachable {
                requestSync()
                flushPendingToggles()
            }
        }
    }

    /// Receives full list data pushed from the iPhone via applicationContext.
    nonisolated func session(
        _ session: WCSession,
        didReceiveApplicationContext applicationContext: [String: Any]
    ) {
        Task { @MainActor in
            applyApplicationContext(applicationContext)
        }
    }

    private func applyApplicationContext(_ applicationContext: [String: Any]) {
        guard let scope = applicationContext["accountScope"] as? String else { return }
        do {
            if scope.isEmpty {
                try AppGroupService.deactivateAccountScope()
                lists = []; groceryListID = ""; isReadyForChanges = false
                return
            }
            guard let data = applicationContext["lists"] as? Data,
                  let decoded = try? JSONDecoder().decode([WidgetListSnapshot].self, from: data),
                  decoded.allSatisfy({ $0.accountScope == scope }) else { return }
            try AppGroupService.activateAccountScope(scope)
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
            groceryListID = applicationContext["groceryListID"] as? String ?? ""
            AppGroupService.writeGroceryListID(groceryListID, accountScope: scope)
            isReadyForChanges = session.activationState == .activated
            lastSyncDate = (applicationContext["timestamp"] as? TimeInterval).map(Date.init(timeIntervalSince1970:)) ?? .now
            flushPendingToggles()
        } catch { syncError = error.localizedDescription }
    }

    nonisolated func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any]) {
        handleReceipt(userInfo)
    }

    private nonisolated func handleReceipt(_ message: [String: Any]) {
        Task { @MainActor in
            if message["type"] as? String == "queueRejected" {
                syncError = message["message"] as? String
            } else if message["type"] as? String == "queueAccepted",
                      let scope = message["accountScope"] as? String,
                      let raw = message["operationID"] as? String, let id = UUID(uuidString: raw) {
                do { try AppGroupService.clearToggleQueue(processedIDs: [id], accountScope: scope) }
                catch { syncError = error.localizedDescription }
            }
        }
    }

    /// Receives individual messages from the iPhone (e.g. toggle confirmations).
    nonisolated func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any]
    ) {
        handleReceipt(message)
        guard let type = message["type"] as? String else { return }

        switch type {
        case "toggleConfirm":
            guard let scope = message["accountScope"] as? String,
                  let listID = message["listID"] as? String,
                  let itemID = message["itemID"] as? String,
                  let isChecked = message["isChecked"] as? Bool
            else { return }

            Task { @MainActor in
                if scope == (try? AppGroupService.activeAccountScope()),
                   let li = lists.firstIndex(where: { $0.id == listID }),
                   let ii = lists[li].items.firstIndex(where: { $0.id == itemID }) {
                    lists[li].items[ii].isChecked = isChecked
                    AppGroupService.writeWidgetData(lists)
                }
            }

        default:
            break
        }
    }
}
