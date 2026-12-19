//
//  WatchOutbox.swift
//  ClearlistWatch
//
//  The Watch's durable outbox (docs/widgets/DESIGN.md W32): the three kinds of operation it queues for the phone,
//  and the messages built from them. The queues live in the Watch's `AppGroupInbox`, so an operation made while the
//  phone is out of reach waits there (the offline tick queue, S57) and survives a relaunch.
//

import Foundation

/// One queued operation as the message the phone reads.
struct WatchOutboxMessage {
    enum Kind: Equatable { case toggle, add, review }
    let id: UUID
    let kind: Kind
    let payload: [String: Any]
}

enum WatchOutbox {
    /// Every queued operation for `scope`: toggles in order, then adds, then reviews, each in the order it was queued.
    static func messages(scope: String) throws -> [WatchOutboxMessage] {
        var messages: [WatchOutboxMessage] = []
        for entry in try AppGroupService.readOrderedToggleQueue(accountScope: scope) {
            let toggle = entry.payload
            guard let source = toggle.sourceID, let sequence = toggle.sourceSequence else { throw AppGroupInboxError.corrupt }
            messages.append(WatchOutboxMessage(id: entry.id, kind: .toggle, payload: [
                "type": "toggle", "listID": toggle.listID, "itemID": toggle.itemID, "isChecked": toggle.targetChecked,
                "requestedAt": toggle.requestedAt.timeIntervalSince1970, "accountScope": scope,
                "operationID": entry.id.uuidString, "sourceID": source, "sourceSequence": sequence]))
        }
        for entry in try AppGroupService.readWatchAddQueue(accountScope: scope) {
            let add = entry.payload
            messages.append(WatchOutboxMessage(id: entry.id, kind: .add, payload: [
                "type": "add", "listID": add.listID, "text": add.text, "requestedAt": add.requestedAt.timeIntervalSince1970,
                "accountScope": scope, "operationID": entry.id.uuidString]))
        }
        for entry in try AppGroupService.readWatchReviewQueue(accountScope: scope) {
            let review = entry.payload
            messages.append(WatchOutboxMessage(id: entry.id, kind: .review, payload: [
                "type": "review", "listID": review.listID, "itemIDs": review.itemIDs, "action": review.action,
                "requestedAt": review.requestedAt.timeIntervalSince1970, "accountScope": scope,
                "operationID": entry.id.uuidString]))
        }
        return messages
    }

    /// What kind of operation `id` is, or nil when it isn't queued.
    static func kind(of id: UUID, scope: String) -> WatchOutboxMessage.Kind? {
        if (try? AppGroupService.readToggleQueue(accountScope: scope))?.contains(where: { $0.id == id }) == true { return .toggle }
        if (try? AppGroupService.readWatchAddQueue(accountScope: scope))?.contains(where: { $0.id == id }) == true { return .add }
        if (try? AppGroupService.readWatchReviewQueue(accountScope: scope))?.contains(where: { $0.id == id }) == true { return .review }
        return nil
    }

    /// The phone has the operations (or will never take them): forget them, whichever kind they are.
    static func clear(_ ids: Set<UUID>, scope: String) throws {
        try AppGroupService.clearToggleQueue(processedIDs: ids, accountScope: scope)
        try AppGroupService.clearWatchAddQueue(processedIDs: ids, accountScope: scope)
        try AppGroupService.clearWatchReviewQueue(processedIDs: ids, accountScope: scope)
    }

    /// Forgets every kind queued for an account other than `scope`: the phone moved on, so those can never be accepted.
    static func discard(exceptScope scope: String) throws {
        try AppGroupService.discardToggles(exceptScope: scope)
        try AppGroupService.discardWatchOutbox(exceptScope: scope)
    }

    /// How many adds and reviews wait to be sent (the list's "waiting to send" line).
    static func waitingCount(scope: String) -> Int {
        ((try? AppGroupService.readWatchAddQueue(accountScope: scope))?.count ?? 0)
            + ((try? AppGroupService.readWatchReviewQueue(accountScope: scope))?.count ?? 0)
    }
}

/// The queued reviews laid over the lists, so an approval the phone hasn't acknowledged stays shown when the next
/// context (which still lists the item as waiting) arrives. `confirm` ticks the waiting items; `reject` clears the wait.
enum WatchReviewOverlay {
    static func apply(_ queue: [ReviewQueueItem], to lists: [WidgetListSnapshot]) -> [WidgetListSnapshot] {
        guard !queue.isEmpty else { return lists }
        var lists = lists
        for entry in queue {
            guard let index = lists.firstIndex(where: { $0.id.lowercased() == entry.listID.lowercased() }) else { continue }
            let ids = Set(entry.itemIDs.map { $0.lowercased() })
            lists[index].items = lists[index].items.map { item in
                guard ids.contains(item.id.lowercased()), item.isPending == true else { return item }
                return reviewed(item, action: entry.action)
            }
        }
        return lists
    }

    /// One waiting item as the review leaves it.
    static func reviewed(_ item: WidgetItemSnapshot, action: String) -> WidgetItemSnapshot {
        var item = item
        if action == "confirm" { item.isChecked = true }
        item.isPending = nil; item.pendingMine = nil; item.pendingBy = nil; item.pendingAt = nil
        item.tick = "allowed"
        return item
    }
}
