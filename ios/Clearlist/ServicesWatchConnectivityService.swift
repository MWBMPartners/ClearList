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
        // The Watch shows names only.
        let lists = lists.map { var list = $0; for index in list.items.indices { list.items[index].drawing = nil }; return list }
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

    // MARK: Context v2 (docs/widgets/DESIGN.md W32)

    /// The context's `v`. A Watch app from before v2 ignores the keys it doesn't read, so a v2 context is still a valid
    /// v1 one: `lists`, `accountScope`, `groceryListID` and `timestamp` keep their meaning.
    static let contextVersion = 2
    /// The most Now and Next entries the context carries.
    static let maxNowNext = 4

    /// The next plans that haven't started, soonest first, at most `maxNowNext`.
    static func upcoming(_ entries: [NowNextEntry], now: Date) -> [NowNextEntry] {
        Array(entries.filter { $0.start > now }.sorted { $0.start < $1.start }.prefix(maxNowNext))
    }

    /// `nowNext` encoded. It goes first, and `lists` gets what is left of the budget.
    static func encodedNowNext(_ entries: [NowNextEntry]) -> Data? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return try? encoder.encode(Array(entries.prefix(maxNowNext)))
    }

    /// The application context for one `lists` candidate: nil when the lists don't fit what `nowNext` leaves of the
    /// budget. A key with nothing to say is left out, so an older Watch sees the same keys it always did.
    static func context(lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, style: String?,
                        nowNext: [NowNextEntry], timestamp: TimeInterval = Date().timeIntervalSince1970,
                        cooking: CookingGlance? = nil) -> [String: Any]? {
        let nowNextData = encodedNowNext(nowNext)
        let cookingData = cooking.flatMap { try? JSONEncoder().encode($0) }
        guard let data = encoded(lists, byteLimit: byteLimit - (nowNextData?.count ?? 0) - (cookingData?.count ?? 0))
        else { return nil }
        var context: [String: Any] = [
            "v": contextVersion,
            "lists": data,
            "accountScope": accountScope,
            "groceryListID": groceryListID,
            "timestamp": timestamp
        ]
        if let style { context["style"] = style }
        if let nowNextData { context["nowNext"] = nowNextData }
        if let cookingData { context["cooking"] = cookingData }
        return context
    }
}

// MARK: - Complication transfers (W32)

/// When the phone sends the context through `transferCurrentComplicationUserInfo`: a budgeted, waking transfer.
enum ComplicationTransferPolicy {
    /// At most one transfer in this long.
    static let minimumInterval: TimeInterval = 20 * 60
    /// The transfers left in today's budget must be more than this.
    static let reserve = 5

    /// What a complication shows from the context: the primary list's left count and the next plan.
    static func fingerprint(primary: WidgetListSnapshot?, nextPlanID: String?) -> String {
        "\(primary.map { ListWidgetModel.left($0) } ?? -1)|\(nextPlanID ?? "")"
    }

    static func shouldSend(fingerprint: String, last: String?, lastSentAt: Date?, now: Date,
                           remaining: Int, isComplicationEnabled: Bool) -> Bool {
        guard isComplicationEnabled, remaining > reserve, fingerprint != last else { return false }
        if let lastSentAt, now.timeIntervalSince(lastSentAt) < minimumInterval { return false }
        return true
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
        let style: String?
        let nowNext: [NowNextEntry]
        let cooking: CookingGlance?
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
    /// for WatchConnectivity is resent trimmed (see `WatchPayload`). The context also carries the app style and the
    /// next plans (v2, W32); `style` and `nowNext` are read from the App Group unless given.
    func sendListsToWatch(_ lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, force: Bool = false,
                          style: String? = AppGroupService.readWidgetStyleRaw(),
                          nowNext: [NowNextEntry]? = nil, now: Date = .now) {
        let upcoming = WatchPayload.upcoming(nowNext ?? AppGroupService.readNowNext(), now: now)
        let cooking = AppGroupService.readCookingGlance()
        let content = WatchContent(lists: lists, accountScope: accountScope, groceryListID: groceryListID,
                                   style: style, nowNext: upcoming, cooking: cooking)
        guard let session, canReachWatchApp, force || content != lastSent else { return }
        for (level, candidate) in WatchPayload.candidates(lists, groceryListID: groceryListID).enumerated() {
            guard let context = WatchPayload.context(lists: candidate, groceryListID: groceryListID, accountScope: accountScope,
                                                     style: style, nowNext: upcoming, cooking: cooking) else { continue }
            do {
                try session.updateApplicationContext(context)
                lastSent = content
                if level > 0 {
                    Self.log.notice("Sent the Watch trimmed lists (level \(level)); the full lists are too large")
                }
                sendComplicationContextIfNeeded(context, lists: lists, groceryListID: groceryListID, nextPlanID: upcoming.first?.planID, now: now)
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

    /// W32: a Watch face with a ClearList complication gets the context through `transferCurrentComplicationUserInfo`,
    /// which wakes the Watch app, when the primary list's left count or the next plan changed: at most once every
    /// 20 minutes and only while more than 5 of the day's transfers remain. The application context was updated
    /// as well, so the Watch holds the same data either way.
    private func sendComplicationContextIfNeeded(_ context: [String: Any], lists: [WidgetListSnapshot], groceryListID: String,
                                                 nextPlanID: String?, now: Date) {
        guard let session else { return }
        let defaults = UserDefaults.standard
        let fingerprint = ComplicationTransferPolicy.fingerprint(
            primary: WidgetListSnapshot.primary(in: lists, groceryID: groceryListID), nextPlanID: nextPlanID)
        guard ComplicationTransferPolicy.shouldSend(
            fingerprint: fingerprint, last: defaults.string(forKey: Self.complicationFingerprintKey),
            lastSentAt: defaults.object(forKey: Self.complicationSentAtKey) as? Date, now: now,
            remaining: session.remainingComplicationUserInfoTransfers, isComplicationEnabled: session.isComplicationEnabled)
        else { return }
        var message = context
        message["type"] = "context"
        _ = session.transferCurrentComplicationUserInfo(message)
        defaults.set(fingerprint, forKey: Self.complicationFingerprintKey)
        defaults.set(now, forKey: Self.complicationSentAtKey)
    }

    static let complicationFingerprintKey = "clearlist.watch.complicationFingerprint"
    static let complicationSentAtKey = "clearlist.watch.complicationSentAt"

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

    /// Queues a Watch add durably for the app and acknowledges it (W32). A repeat of the same operation is accepted
    /// with no change. The Watch hides "Add Item" where the rules refuse it, and this checks again, so a stale Watch
    /// can't add to a list the phone's snapshot says is closed to it.
    private func receiveAdd(_ add: WatchAddQueueItem, operation: String, operationID: UUID, scope: String) {
        let outcome = Self.acceptAdd(add, operation: operation, operationID: operationID, scope: scope)
        deliver(outcome.reply)
        if let failure = outcome.failure {
            NotificationCenter.default.post(name: .appGroupQueueFailure, object: nil, userInfo: ["message": failure])
        }
    }

    /// The most items and the longest name one Watch add takes.
    nonisolated static let maxAddNames = 20
    nonisolated static let maxAddNameLength = 200

    /// `receiveAdd`'s queueing and the reply the Watch gets. Internal for tests.
    static func acceptAdd(_ add: WatchAddQueueItem, operation: String, operationID: UUID, scope: String,
                          lists: [WidgetListSnapshot] = AppGroupService.readWidgetData()) -> (reply: [String: Any], failure: String?) {
        func rejected(_ message: String, showing: Bool = true) -> (reply: [String: Any], failure: String?) {
            (["type": "queueRejected", "message": message, "operationID": operation, "accountScope": scope], showing ? message : nil)
        }
        let list = lists.first { $0.id.lowercased() == add.listID.lowercased() && $0.accountScope == scope }
        guard let list, list.allowsChanges, list.canAdd != false else { return rejected(ItemRules.addRefusal) }
        let names = ItemNameSplitting.names(in: add.text).prefix(maxAddNames).map { String($0.prefix(maxAddNameLength)) }
        guard !names.isEmpty else { return rejected("There was nothing to add.", showing: false) }
        do {
            let inserted = try AppGroupService.enqueue(
                ImportQueueItem(listID: list.id, items: names.map { ImportItem(name: $0) }, recipeSource: nil, addedAt: add.requestedAt),
                accountScope: scope, operationID: operationID)
            if inserted { CompanionInbox.didEnqueue() }
            return (["type": "queueAccepted", "operationID": operation, "accountScope": scope], nil)
        } catch {
            return rejected(error.localizedDescription)
        }
    }

    /// Runs the Watch's approval or rejection with the phone's own session (W33), then answers. A review that couldn't
    /// reach the server counts as accepted: it is queued, and `CompanionReview.drain` sends it.
    private func receiveReview(_ review: ReviewQueueItem, operation: String, scope: String) async {
        let outcome = await CompanionReview.perform(listID: review.listID, itemIDs: review.itemIDs, accountScope: scope,
                                                    action: review.action == "reject" ? .reject : .confirm)
        deliver(Self.reviewReply(outcome, operation: operation, scope: scope))
    }

    /// The Watch's answer to a review: accepted for an approval or a queued one, rejected with the notice otherwise.
    nonisolated static func reviewReply(_ outcome: CompanionReview.Outcome, operation: String, scope: String) -> [String: Any] {
        switch outcome {
        case .approved, .queued:
            return ["type": "queueAccepted", "operationID": operation, "accountScope": scope]
        case .refused(let notice):
            return ["type": "queueRejected", "message": notice, "operationID": operation, "accountScope": scope]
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

        case "add":
            guard let parsed = Self.add(in: message) else { return }
            Task { @MainActor in
                self.receiveAdd(parsed.add, operation: parsed.operation, operationID: parsed.operationID, scope: parsed.scope)
            }

        case "review":
            guard let parsed = Self.review(in: message) else { return }
            Task { @MainActor in
                await self.receiveReview(parsed.review, operation: parsed.operation, scope: parsed.scope)
            }

        case "requestSync":
            Task { @MainActor in
                WatchConnectivityService.shared.sendListsToWatch(force: true)
            }

        default:
            break
        }
    }

    /// A Watch "add" message: the list, the text and the account. Nil when a field is missing or the id isn't a UUID.
    nonisolated static func add(in message: [String: Any])
        -> (add: WatchAddQueueItem, operation: String, operationID: UUID, scope: String)? {
        guard let listID = message["listID"] as? String, let text = message["text"] as? String,
              let scope = message["accountScope"] as? String,
              let operation = message["operationID"] as? String, let operationID = UUID(uuidString: operation)
        else { return nil }
        let requestedAt = (message["requestedAt"] as? TimeInterval).flatMap { $0.isFinite ? Date(timeIntervalSince1970: $0) : nil } ?? .now
        return (WatchAddQueueItem(listID: listID, text: text, requestedAt: requestedAt), operation, operationID, scope)
    }

    /// A Watch "review" message: the list, the items and "confirm" or "reject". Nil when a field is missing, the action
    /// is neither, the id isn't a UUID, or no item id is one (lowercased, at most 50, as `CompanionReviewSupport.parse`).
    nonisolated static func review(in message: [String: Any])
        -> (review: ReviewQueueItem, operation: String, scope: String)? {
        guard let listID = message["listID"] as? String, let action = message["action"] as? String,
              action == "confirm" || action == "reject", let scope = message["accountScope"] as? String,
              let operation = message["operationID"] as? String, UUID(uuidString: operation) != nil,
              let ids = message["itemIDs"] as? [String] else { return nil }
        let itemIDs = CompanionReviewSupport.parse(ids.joined(separator: ","))
        guard !itemIDs.isEmpty, UUID(uuidString: listID) != nil else { return nil }
        return (ReviewQueueItem(listID: listID.lowercased(), itemIDs: itemIDs, action: action, requestedAt: .now), operation, scope)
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
    func sendListsToWatch(_ lists: [WidgetListSnapshot], groceryListID: String, accountScope: String, force: Bool = false,
                          style: String? = nil, nowNext: [NowNextEntry]? = nil, now: Date = .now) {}
}

#endif
