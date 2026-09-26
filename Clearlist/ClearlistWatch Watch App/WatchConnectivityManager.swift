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
        let newState = !currentlyChecked

        // Optimistic local update
        if let li = lists.firstIndex(where: { $0.id == listID }),
           let ii = lists[li].items.firstIndex(where: { $0.id == itemID }) {
            lists[li].items[ii].isChecked = newState
        }

        let payload: [String: Any] = [
            "type": "toggle",
            "listID": listID,
            "itemID": itemID,
            "isChecked": newState,
            "requestedAt": Date().timeIntervalSince1970
        ]

        // The Watch's App Group is a separate container the iPhone can't read,
        // so offline toggles go through WatchConnectivity's durable queue.
        guard session.activationState == .activated else { return }
        if session.isReachable {
            session.sendMessage(payload, replyHandler: nil) { [session] _ in
                session.transferUserInfo(payload)
            }
        } else {
            session.transferUserInfo(payload)
        }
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
            }
        }
    }

    /// Receives full list data pushed from the iPhone via applicationContext.
    nonisolated func session(
        _ session: WCSession,
        didReceiveApplicationContext applicationContext: [String: Any]
    ) {
        Task { @MainActor in
            if let data = applicationContext["lists"] as? Data,
               let decoded = try? JSONDecoder().decode([WidgetListSnapshot].self, from: data) {
                lists = decoded
            }
            if let id = applicationContext["groceryListID"] as? String {
                groceryListID = id
            }
            lastSyncDate = .now
        }
    }

    /// Receives individual messages from the iPhone (e.g. toggle confirmations).
    nonisolated func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any]
    ) {
        guard let type = message["type"] as? String else { return }

        switch type {
        case "toggleConfirm":
            guard let listID = message["listID"] as? String,
                  let itemID = message["itemID"] as? String,
                  let isChecked = message["isChecked"] as? Bool
            else { return }

            Task { @MainActor in
                if let li = lists.firstIndex(where: { $0.id == listID }),
                   let ii = lists[li].items.firstIndex(where: { $0.id == itemID }) {
                    lists[li].items[ii].isChecked = isChecked
                }
            }

        default:
            break
        }
    }
}
