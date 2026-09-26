//
//  ServicesWatchConnectivityService.swift
//  Clearlist
//
//  iPhone-side WatchConnectivity delegate.
//  Sends list data to the Apple Watch and receives check-off actions.
//

import Foundation
import Combine

extension Notification.Name {
    static let appGroupQueueFailure = Notification.Name("clearlist.appGroupQueueFailure")
    static let watchToggleReceived = Notification.Name("clearlist.watchToggleReceived")
}

#if canImport(WatchConnectivity)
import WatchConnectivity

@MainActor
final class WatchConnectivityService: NSObject, ObservableObject {
    static let shared = WatchConnectivityService()

    @Published var isWatchReachable = false

    private var session: WCSession?

    override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        session = WCSession.default
        session?.delegate = self
        session?.activate()
    }

    // MARK: - Send List Data to Watch

    /// Pushes the current list snapshot data to the Watch via applicationContext.
    /// Called after syncListsToAppGroup() so the Watch stays in sync.
    func sendListsToWatch() {
        guard let session, session.activationState == .activated else { return }

        let snapshots = AppGroupService.readWidgetData()
        guard let data = try? JSONEncoder().encode(snapshots) else { return }

        let context: [String: Any] = [
            "lists": data,
            "accountScope": (try? AppGroupService.activeAccountScope()) ?? "",
            "groceryListID": AppGroupService.readGroceryListID() ?? "",
            "timestamp": Date().timeIntervalSince1970
        ]

        try? session.updateApplicationContext(context)
    }
}

// MARK: - WCSessionDelegate

extension WatchConnectivityService: WCSessionDelegate {

    nonisolated func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        Task { @MainActor in
            isWatchReachable = session.isReachable
        }
    }

    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}

    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        // Re-activate for multi-watch support
        session.activate()
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        Task { @MainActor in
            isWatchReachable = session.isReachable
        }
    }

    /// Receives toggle and sync-request messages from the Watch.
    nonisolated func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any]
    ) {
        handle(message)
    }

    /// Toggles made while the phone was unreachable arrive here once it is.
    nonisolated func session(
        _ session: WCSession,
        didReceiveUserInfo userInfo: [String: Any]
    ) {
        handle(userInfo)
    }

    private nonisolated func handle(_ message: [String: Any]) {
        guard let type = message["type"] as? String else { return }

        switch type {
        case "toggle":
            guard let listID = message["listID"] as? String,
                  let itemID = message["itemID"] as? String,
                  let isChecked = message["isChecked"] as? Bool,
                  let scope = message["accountScope"] as? String,
                  let operation = message["operationID"] as? String, let operationID = UUID(uuidString: operation)
            else { return }
            let requestedAt = (message["requestedAt"] as? TimeInterval)
                .map(Date.init(timeIntervalSince1970:)) ?? .now

            Task { @MainActor in
                do {
                    try AppGroupService.enqueueToggle(ToggleQueueItem(
                        listID: listID, itemID: itemID, targetChecked: isChecked, requestedAt: requestedAt,
                        sourceID: message["sourceID"] as? String,
                        sourceSequence: (message["sourceSequence"] as? NSNumber)?.int64Value
                    ), accountScope: scope, operationID: operationID)
                    // Acknowledge only once the phone has durably accepted it.
                    let ack: [String: Any] = ["type": "queueAccepted", "operationID": operation, "accountScope": scope]
                    self.session?.transferUserInfo(ack)
                    if self.session?.isReachable == true { self.session?.sendMessage(ack, replyHandler: nil) }
                    NotificationCenter.default.post(name: .watchToggleReceived, object: nil)
                } catch {
                    let rejected: [String: Any] = ["type": "queueRejected", "message": error.localizedDescription]
                    self.session?.transferUserInfo(rejected)
                    NotificationCenter.default.post(name: .appGroupQueueFailure, object: nil,
                                                    userInfo: ["message": error.localizedDescription])
                }
            }

        case "requestSync":
            Task { @MainActor in
                WatchConnectivityService.shared.sendListsToWatch()
            }

        default:
            break
        }
    }
}

#else

// MARK: - Stub for non-iOS platforms (macOS)

@MainActor
final class WatchConnectivityService: NSObject, ObservableObject {
    static let shared = WatchConnectivityService()
    func sendListsToWatch() {}
}

#endif
