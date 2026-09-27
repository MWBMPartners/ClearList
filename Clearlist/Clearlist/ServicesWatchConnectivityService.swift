//
//  ServicesWatchConnectivityService.swift
//  Clearlist
//
//  iPhone-side WatchConnectivity delegate.
//  Sends list data to the Apple Watch and receives check-off actions.
//

import Foundation

extension Notification.Name {
    static let appGroupQueueFailure = Notification.Name("clearlist.appGroupQueueFailure")
}

#if canImport(WatchConnectivity)
import WatchConnectivity

@MainActor
final class WatchConnectivityService: NSObject {
    static let shared = WatchConnectivityService()

    private var session: WCSession?

    /// What the Watch last received, so an unchanged snapshot isn't sent again.
    private struct WatchContent: Equatable {
        let lists: [WidgetListSnapshot]
        let accountScope: String
        let groceryListID: String
    }
    private var lastSent: WatchContent?

    override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        session = WCSession.default
        session?.delegate = self
        session?.activate()
    }

    // MARK: - Send List Data to Watch

    /// Pushes the App Group snapshot (or its removal after sign-out) to the Watch.
    func sendListsToWatch(force: Bool = false) {
        guard canReachWatchApp else { return }
        sendListsToWatch(AppGroupService.readWidgetData(), groceryListID: AppGroupService.readGroceryListID() ?? "",
                         accountScope: (try? AppGroupService.activeAccountScope()) ?? "", force: force)
    }

    /// Updates the Watch's applicationContext when the content changed (or `force`,
    /// when the Watch asks). The timestamp only makes a forced resend deliverable:
    /// WatchConnectivity drops a context identical to the last one.
    func sendListsToWatch(_ lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, force: Bool = false) {
        let content = WatchContent(lists: lists, accountScope: accountScope, groceryListID: groceryListID)
        guard let session, canReachWatchApp, force || content != lastSent,
              let data = try? JSONEncoder().encode(lists) else { return }
        let context: [String: Any] = [
            "lists": data,
            "accountScope": accountScope,
            "groceryListID": groceryListID,
            "timestamp": Date().timeIntervalSince1970
        ]
        do {
            try session.updateApplicationContext(context)
            lastSent = content
        } catch {}
    }

    private var canReachWatchApp: Bool {
        guard let session else { return false }
        return session.activationState == .activated && session.isPaired && session.isWatchAppInstalled
    }

    /// Immediate while the Watch app is reachable, otherwise (or if that fails) queued.
    private func deliver(_ message: [String: Any]) {
        guard let session else { return }
        if session.isReachable {
            session.sendMessage(message, replyHandler: nil) { _ in session.transferUserInfo(message) }
        } else {
            session.transferUserInfo(message)
        }
    }
}

// MARK: - WCSessionDelegate

extension WatchConnectivityService: WCSessionDelegate {

    nonisolated func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        // A (re)activation can mean a different Watch: send it the next snapshot.
        Task { @MainActor in lastSent = nil }
    }

    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}

    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        // Re-activate for multi-watch support
        session.activate()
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
            let sourceID = message["sourceID"] as? String
            let sourceSequence = (message["sourceSequence"] as? NSNumber)?.int64Value

            Task { @MainActor in
                do {
                    let inserted = try AppGroupService.enqueueToggle(ToggleQueueItem(
                        listID: listID, itemID: itemID, targetChecked: isChecked, requestedAt: requestedAt,
                        sourceID: sourceID, sourceSequence: sourceSequence
                    ), accountScope: scope, operationID: operationID)
                    // Acknowledge once the phone has durably accepted it — a redelivery
                    // too, since the Watch keeps a toggle until it hears back.
                    self.deliver(["type": "queueAccepted", "operationID": operation, "accountScope": scope])
                    if inserted { NotificationCenter.default.post(name: .companionInboxChanged, object: nil) }
                } catch {
                    let rejected: [String: Any] = ["type": "queueRejected", "message": error.localizedDescription]
                    self.session?.transferUserInfo(rejected)
                    NotificationCenter.default.post(name: .appGroupQueueFailure, object: nil,
                                                    userInfo: ["message": error.localizedDescription])
                }
            }

        case "requestSync":
            Task { @MainActor in
                WatchConnectivityService.shared.sendListsToWatch(force: true)
            }

        default:
            break
        }
    }
}

#else

// MARK: - Stub for non-iOS platforms (macOS)

@MainActor
final class WatchConnectivityService: NSObject {
    static let shared = WatchConnectivityService()
    func sendListsToWatch(force: Bool = false) {}
    func sendListsToWatch(_ lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, force: Bool = false) {}
}

#endif
