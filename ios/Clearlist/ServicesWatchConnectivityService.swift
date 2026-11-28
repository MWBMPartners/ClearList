//
//  ServicesWatchConnectivityService.swift
//  Clearlist
//
//  iPhone-side WatchConnectivity delegate.
//  Sends list data to the Apple Watch and receives check-off actions.
//

import Foundation
import os

extension Notification.Name {
    static let appGroupQueueFailure = Notification.Name("clearlist.appGroupQueueFailure")
}

// MARK: - Watch payload size

/// What fits in the Watch's application context. WatchConnectivity rejects a context
/// over its size limit (about 64 KB), which would leave a heavy user's Watch on stale
/// lists for good, so each larger payload has smaller fallbacks.
enum WatchPayload {
    /// Encoded-size budget under the documented limit, leaving room for the other keys.
    static let byteLimit = 60_000

    /// Ever-smaller versions of `lists`: everything; then unchecked items only (at most
    /// 100, then 25, per list); finally just the primary list's first 25 unchecked items.
    static func candidates(_ lists: [WidgetListSnapshot], groceryListID: String) -> [[WidgetListSnapshot]] {
        func unchecked(_ list: WidgetListSnapshot, limit: Int) -> WidgetListSnapshot {
            var trimmed = list
            trimmed.items = Array(list.items.lazy.filter { !$0.isChecked }.prefix(limit))
            return trimmed
        }
        var levels = [lists, lists.map { unchecked($0, limit: 100) }, lists.map { unchecked($0, limit: 25) }]
        if let primary = WidgetListSnapshot.primary(in: lists, groceryID: groceryListID) {
            levels.append([unchecked(primary, limit: 25)])
        }
        return levels
    }

    /// `lists` encoded for the context, or nil when that is over `byteLimit` (or can't be encoded).
    static func encoded(_ lists: [WidgetListSnapshot], byteLimit: Int = byteLimit) -> Data? {
        guard let data = try? JSONEncoder().encode(lists), data.count <= byteLimit else { return nil }
        return data
    }
}

#if canImport(WatchConnectivity)
import WatchConnectivity

@MainActor
final class WatchConnectivityService: NSObject {
    static let shared = WatchConnectivityService()

    private static let log = Logger(subsystem: "com.mwbm.Clearlist", category: "WatchConnectivity")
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
    /// WatchConnectivity drops a context identical to the last one. A payload too large
    /// for WatchConnectivity is resent trimmed (see `WatchPayload`).
    func sendListsToWatch(_ lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, force: Bool = false) {
        let content = WatchContent(lists: lists, accountScope: accountScope, groceryListID: groceryListID)
        guard let session, canReachWatchApp, force || content != lastSent else { return }
        for (level, candidate) in WatchPayload.candidates(lists, groceryListID: groceryListID).enumerated() {
            guard let data = WatchPayload.encoded(candidate) else { continue }
            let context: [String: Any] = [
                "lists": data,
                "accountScope": accountScope,
                "groceryListID": groceryListID,
                "timestamp": Date().timeIntervalSince1970
            ]
            do {
                try session.updateApplicationContext(context)
                lastSent = content
                if level > 0 {
                    Self.log.notice("Sent the Watch trimmed lists (level \(level)); the full lists are too large")
                }
                return
            } catch let error as WCError where error.code == .payloadTooLarge {
                continue
            } catch {
                Self.log.error("Couldn't update the Watch's lists: \(error.localizedDescription)")
                return
            }
        }
        Self.log.error("Watch lists exceed WatchConnectivity's limit even trimmed; not sent")
    }

    private var canReachWatchApp: Bool {
        guard let session else { return false }
        return session.activationState == .activated && session.isPaired && session.isWatchAppInstalled
    }

    /// Immediate while the Watch app is reachable, otherwise (or if that fails) queued.
    /// Only on an activated session (the fallback runs later, after a possible Watch switch).
    private func deliver(_ message: [String: Any]) {
        guard let session, session.activationState == .activated else { return }
        if session.isReachable {
            session.sendMessage(message, replyHandler: nil) { _ in
                if session.activationState == .activated { session.transferUserInfo(message) }
            }
        } else {
            session.transferUserInfo(message)
        }
    }

    /// Queues a Watch toggle durably, acknowledges it, and — when it is new — mirrors it
    /// in the widget snapshot and reloads the widget. The mirror matters when the phone
    /// app was launched in the background just to receive it: nothing applies the queue
    /// until the app is opened, and the Watch's resync must not undo its own tick.
    private func receiveToggle(_ toggle: ToggleQueueItem, operation: String, operationID: UUID, scope: String) {
        let outcome = Self.accept(toggle, operation: operation, operationID: operationID, scope: scope)
        deliver(outcome.reply)
        if let failure = outcome.failure {
            NotificationCenter.default.post(name: .appGroupQueueFailure, object: nil, userInfo: ["message": failure])
        }
    }

    /// `receiveToggle`'s queueing and mirroring, and the reply the Watch gets; `failure` is the refusal's text,
    /// which the phone also shows. Internal for tests (`Round2CompanionTests`), which have no Watch session.
    static func accept(_ toggle: ToggleQueueItem, operation: String, operationID: UUID,
                       scope: String) -> (reply: [String: Any], failure: String?) {
        do {
            let inserted = try AppGroupService.enqueueToggle(toggle, accountScope: scope, operationID: operationID)
            // Mirrored before the acknowledgement, so the resync the Watch asks for
            // next can only read a snapshot that already shows it.
            if inserted {
                let changed = CompanionInbox.mirrorToggle(listID: toggle.listID, itemID: toggle.itemID,
                                                          checked: toggle.targetChecked, accountScope: scope)
                CompanionInbox.didEnqueue(snapshotChanged: changed)
            }
            // Acknowledge once the phone has durably accepted it — a redelivery
            // too, since the Watch keeps a toggle until it hears back.
            return (["type": "queueAccepted", "operationID": operation, "accountScope": scope], nil)
        } catch {
            // The Watch matches the rejection to its toggle, and drops one for an
            // account it no longer uses: that can never be accepted.
            return (["type": "queueRejected", "message": error.localizedDescription,
                     "operationID": operation, "accountScope": scope], error.localizedDescription)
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
        // A (re)activation can mean a different Watch: send it the current snapshot now
        // rather than waiting for the next list change.
        let activated = activationState == .activated
        Task { @MainActor in
            lastSent = nil
            if activated { sendListsToWatch() }
        }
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

    /// Reads plain values out of the message here, so only those cross to the main actor.
    private nonisolated func handle(_ message: [String: Any]) {
        guard let type = message["type"] as? String else { return }

        switch type {
        case "toggle":
            guard let parsed = Self.toggle(in: message) else { return }
            Task { @MainActor in
                self.receiveToggle(parsed.toggle, operation: parsed.operation, operationID: parsed.operationID,
                                   scope: parsed.scope)
            }

        case "requestSync":
            Task { @MainActor in
                WatchConnectivityService.shared.sendListsToWatch(force: true)
            }

        default:
            break
        }
    }

    /// A Watch "toggle" message's toggle, its operation id (as sent, and parsed) and account; nil when a field is
    /// missing or the id isn't a UUID. A missing or non-finite request time is now. Internal for tests.
    nonisolated static func toggle(in message: [String: Any])
        -> (toggle: ToggleQueueItem, operation: String, operationID: UUID, scope: String)? {
        guard let listID = message["listID"] as? String,
              let itemID = message["itemID"] as? String,
              let isChecked = message["isChecked"] as? Bool,
              let scope = message["accountScope"] as? String,
              let operation = message["operationID"] as? String, let operationID = UUID(uuidString: operation)
        else { return nil }
        let requestedAt = (message["requestedAt"] as? TimeInterval)
            .flatMap { $0.isFinite ? Date(timeIntervalSince1970: $0) : nil } ?? .now
        let toggle = ToggleQueueItem(listID: listID, itemID: itemID, targetChecked: isChecked, requestedAt: requestedAt,
                                     sourceID: message["sourceID"] as? String,
                                     sourceSequence: (message["sourceSequence"] as? NSNumber)?.int64Value)
        return (toggle, operation, operationID, scope)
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
