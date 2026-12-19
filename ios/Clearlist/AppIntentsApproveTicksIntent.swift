//
//  AppIntentsApproveTicksIntent.swift
//  Clearlist
//
//  The Chores widget's Approve button (docs/widgets/DESIGN.md W17, W18). Compiled into the app AND the widget extension.
//  As a LiveActivityIntent it runs in the app process, which holds the only sign-in session: `CompanionReview` (the app
//  alone) sends the review. If iOS ever runs `perform()` in the extension, the app-only `CompanionReviewing` conformance
//  is missing, and the intent does what needs no credential: it queues the review in `clearlist.reviewQueue`, shows the
//  approval in the snapshot and tells the app. No extension ever holds a session.
//
//  Everything here is pure or touches only the App Group, so the extension can run it and the unit tests can too.
//

import AppIntents
import Foundation
import WidgetKit

struct ApproveTicksIntent: AppIntent {

    static let title: LocalizedStringResource = "Approve Ticks"
    /// Not discoverable via Siri or Shortcuts: only the Chores widget uses it.
    static let isDiscoverable = false

    @Parameter(title: "List ID") var listID: String
    /// A comma-separated string of lowercase item UUIDs, 1 to 50 of them (W17).
    @Parameter(title: "Item IDs") var itemIDs: String
    @Parameter(title: "Account") var accountScope: String

    init(listID: String, itemIDs: [String], accountScope: String) {
        self.listID = listID
        self.itemIDs = itemIDs.joined(separator: ",")
        self.accountScope = accountScope
    }

    // Required no-arg init for AppIntent protocol.
    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        // Don't throw: a thrown error on a widget tap shows nothing and reads as a dead tap. A request that names no
        // valid item does nothing.
        let ids = CompanionReviewSupport.parse(itemIDs)
        guard !ids.isEmpty, !listID.isEmpty, !accountScope.isEmpty else { return .result() }
        // Only the app target conforms (ServicesCompanionReview.swift); in the widget extension this cast fails.
        if let reviewing = self as Any as? any CompanionReviewing {
            await reviewing.review(listID: listID.lowercased(), itemIDs: ids, accountScope: accountScope)
        } else {
            CompanionReviewSupport.queueFromExtension(listID: listID.lowercased(), itemIDs: ids, accountScope: accountScope)
        }
        return .result()
    }
}

#if os(iOS)
extension ApproveTicksIntent: LiveActivityIntent {}
#endif

/// The app's half of an approval. The app target alone conforms `ApproveTicksIntent` to it.
protocol CompanionReviewing {
    @MainActor func review(listID: String, itemIDs: [String], accountScope: String) async
}

// MARK: - What both processes share

nonisolated enum CompanionReviewSupport {
    /// The most items one approval names (W17).
    static let maxItems = 50
    /// "Chores" notices (W18).
    static let noticeKind = "chores"
    /// How long a notice shows.
    static let noticeLife: TimeInterval = 3_600

    // OWNER REVIEW: the notices (docs/widgets/DESIGN.md W18). None of them promises anything.
    static let signInNotice = "Sign in to ClearList to approve."
    static let failedNotice = "Couldn't approve. Open ClearList to try again."
    static func notAdminNotice(list: String?) -> String { "You can't approve ticks on \(list ?? "this list") any more." }

    /// The item ids a comma-separated string names: valid UUIDs, lowercase, without repeats, at most 50.
    static func parse(_ csv: String) -> [String] {
        var seen = Set<String>()
        var ids: [String] = []
        for part in csv.split(separator: ",") {
            guard let id = UUID(uuidString: part.trimmingCharacters(in: .whitespaces))?.uuidString.lowercased(),
                  seen.insert(id).inserted else { continue }
            ids.append(id)
            if ids.count == maxItems { break }
        }
        return ids
    }

    // MARK: The snapshot

    /// The items an approval changes, as they were: kept to put back if the server says no.
    struct Saved: Equatable {
        let listID: String
        let items: [WidgetItemSnapshot]
    }

    /// Shows an approval at once (W18 step 2): each named item that is waiting becomes ticked, its pending fields clear and
    /// its `tick` becomes `allowed`. Returns what was there, or nil when nothing changed.
    @discardableResult
    static func showApproved(listID: String, itemIDs: [String], accountScope: String) -> Saved? {
        showReviewed(listID: listID, itemIDs: itemIDs, action: "confirm", accountScope: accountScope)
    }

    /// `showApproved` for either action: `confirm` ticks the waiting items, `reject` clears the wait and leaves them
    /// unticked (the Watch's Reject, W32).
    @discardableResult
    static func showReviewed(listID: String, itemIDs: [String], action: String, accountScope: String) -> Saved? {
        var lists = AppGroupService.readWidgetData()
        guard let index = lists.firstIndex(where: { $0.id.lowercased() == listID && $0.accountScope == accountScope }) else { return nil }
        let ids = Set(itemIDs)
        var before: [WidgetItemSnapshot] = []
        lists[index].items = lists[index].items.map { item in
            guard ids.contains(item.id.lowercased()), item.isPending == true else { return item }
            before.append(item)
            return action == "confirm" ? approved(item) : rejected(item)
        }
        guard !before.isEmpty else { return nil }
        guard AppGroupService.writeWidgetData(lists, accountScope: accountScope) else { return nil }
        return Saved(listID: lists[index].id, items: before)
    }

    /// One waiting item as a rejection leaves it: unticked, no longer waiting.
    static func rejected(_ item: WidgetItemSnapshot) -> WidgetItemSnapshot {
        var cleared = item
        cleared.isPending = nil; cleared.pendingMine = nil; cleared.pendingBy = nil; cleared.pendingAt = nil
        cleared.tick = "allowed"
        return cleared
    }

    /// Puts back what `showApproved` changed (the server said no). Only those items are touched.
    static func revert(_ saved: Saved, accountScope: String) {
        var lists = AppGroupService.readWidgetData()
        guard let index = lists.firstIndex(where: { $0.id == saved.listID && $0.accountScope == accountScope }) else { return }
        let originals = Dictionary(saved.items.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        lists[index].items = lists[index].items.map { originals[$0.id] ?? $0 }
        AppGroupService.writeWidgetData(lists, accountScope: accountScope)
    }

    /// One waiting item as an approval leaves it.
    static func approved(_ item: WidgetItemSnapshot) -> WidgetItemSnapshot {
        var item = item
        item.isChecked = true
        item.isPending = nil
        item.pendingMine = nil
        item.pendingBy = nil
        item.pendingAt = nil
        item.tick = "allowed"
        return item
    }

    /// The snapshot with every queued review shown, so a refresh from the app's own store doesn't undo an approval the
    /// server hasn't heard yet. `confirm` ticks the waiting items; `reject` clears the wait and leaves them unticked.
    static func overlay(_ lists: [WidgetListSnapshot], queue: [ReviewQueueItem]) -> [WidgetListSnapshot] {
        guard !queue.isEmpty else { return lists }
        var lists = lists
        for entry in queue {
            guard let index = lists.firstIndex(where: { $0.id.lowercased() == entry.listID.lowercased() }) else { continue }
            let ids = Set(entry.itemIDs.map { $0.lowercased() })
            lists[index].items = lists[index].items.map { item in
                guard ids.contains(item.id.lowercased()), item.isPending == true else { return item }
                return entry.action == "confirm" ? approved(item) : rejected(item)
            }
        }
        return lists
    }

    // MARK: Notices

    /// The text of the newest notice of `kind` that hasn't run out.
    static func liveNotice(kind: String = noticeKind, at now: Date, in notices: [WidgetNotice]) -> String? {
        notices.last(where: { $0.kind == kind && $0.until > now })?.text
    }

    static func writeNotice(_ text: String, accountScope: String, now: Date = .now) {
        var notices = AppGroupService.readWidgetNotices().filter { $0.until > now }
        notices.append(WidgetNotice(kind: noticeKind, text: text, until: now.addingTimeInterval(noticeLife)))
        AppGroupService.writeWidgetNotices(notices, accountScope: accountScope)
    }

    /// A later success clears the notices of the same kind.
    static func clearNotices(accountScope: String, now: Date = .now) {
        let all = AppGroupService.readWidgetNotices()
        let kept = all.filter { $0.kind != noticeKind && $0.until > now }
        if kept.count != all.count { AppGroupService.writeWidgetNotices(kept, accountScope: accountScope) }
    }

    // MARK: The extension's fallback

    /// W17: without the app's conformance there is no session, so queue the review, show it, and tell the app.
    static func queueFromExtension(listID: String, itemIDs: [String], accountScope: String, now: Date = .now) {
        guard let list = AppGroupService.readWidgetData().first(where: { $0.id.lowercased() == listID && $0.accountScope == accountScope }),
              list.isAdmin == true else { return }
        do {
            try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: itemIDs, action: "confirm", requestedAt: now),
                                              accountScope: accountScope)
        } catch { return }
        let changed = showApproved(listID: listID, itemIDs: itemIDs, accountScope: accountScope) != nil
        CompanionInbox.didEnqueue(snapshotChanged: changed)
    }
}
