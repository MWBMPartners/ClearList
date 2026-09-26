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
                  let isChecked = message["isChecked"] as? Bool
            else { return }
            let requestedAt = (message["requestedAt"] as? TimeInterval)
                .map(Date.init(timeIntervalSince1970:)) ?? .now

            Task { @MainActor in
                // Persisted through the same queue as widget taps so it survives
                // the app being suspended before SwiftData is updated.
                AppGroupService.enqueueToggle(ToggleQueueItem(
                    listID: listID,
                    itemID: itemID,
                    targetChecked: isChecked,
                    requestedAt: requestedAt
                ))

                var snapshots = AppGroupService.readWidgetData()
                if let li = snapshots.firstIndex(where: { $0.id == listID }),
                   let ii = snapshots[li].items.firstIndex(where: { $0.id == itemID }) {
                    snapshots[li].items[ii].isChecked = isChecked
                    AppGroupService.writeWidgetData(snapshots)
                }

                NotificationCenter.default.post(name: .watchToggleReceived, object: nil)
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
