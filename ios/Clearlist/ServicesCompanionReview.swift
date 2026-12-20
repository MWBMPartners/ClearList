//
//  ServicesCompanionReview.swift
//  Clearlist
//
//  The app's half of a Chores-widget approval (docs/widgets/DESIGN.md W17 to W19). `CompanionReview.perform` checks the
//  snapshot, shows the approval at once, then calls `clearlist_review_ticks` with the app's own session; a network
//  failure queues the review in `clearlist.reviewQueue`, and `drain` sends the queue when the app is online (on a
//  companion change, on foreground, on reconnect and after sign-in). Nothing here runs in an extension.
//

import Foundation
import WidgetKit

/// What `CompanionReview` needs from the server. The app uses `SupabaseReviewBackend`; the tests use a fake.
@MainActor
protocol ReviewBackend {
    var hasSession: Bool { get }
    func review(listID: UUID, items: [UUID], action: GroupWire.ReviewAction) async throws -> GroupWire.ReviewReply
    /// After a success: bring the list's items up to date and tell the people who ticked (P6).
    func didReview(listID: UUID, handled: Int) async
}

@MainActor
struct SupabaseReviewBackend: ReviewBackend {
    nonisolated init() {}

    var hasSession: Bool { SupabaseManager.shared.isAuthenticated }

    func review(listID: UUID, items: [UUID], action: GroupWire.ReviewAction) async throws -> GroupWire.ReviewReply {
        try await SupabaseManager.shared.reviewTicks(listID: listID, items: items, action: action)
    }

    func didReview(listID: UUID, handled: Int) async {
        await SharedListSyncEngine.shared.refreshItemsAfterCompanionReview(listID: listID, handled: handled)
    }
}

/// How a failed call reads (W18).
nonisolated enum CompanionReviewFailure: Equatable {
    /// No connection, or no answer within the 10 seconds: queue it.
    case network
    /// 401, or no session.
    case signedOut
    /// 400, 403 or 42501: the server refuses, and will every time.
    case refused
    case other

    static func classify(_ error: Error) -> CompanionReviewFailure {
        if error is CompanionReview.Timeout { return .network }
        if let url = error as? URLError {
            return url.code == .userAuthenticationRequired ? .signedOut : .network
        }
        if let supabase = error as? SupabaseError {
            switch supabase {
            case .notAuthenticated: return .signedOut
            case .httpError(let status, _): return classify(status: status)
            default: return .other
            }
        }
        if let group = error as? GroupError {
            switch group.refusal {
            case .notAdmin, .forbidden, .ownerOnly: return .refused
            case .other(let status): return classify(status: status)
            default: return .other
            }
        }
        return .other
    }

    private static func classify(status: Int) -> CompanionReviewFailure {
        switch status {
        case 401: return .signedOut
        case 400, 403: return .refused
        case 408, 429, 500...599: return .network
        default: return .other
        }
    }
}

@MainActor
enum CompanionReview {
    struct Timeout: Error {}

    /// What `perform` did.
    enum Outcome: Equatable {
        /// The server approved them.
        case approved
        /// It couldn't be reached: queued, and shown as approved until the app sends it.
        case queued
        /// Nothing was sent; the notice says why.
        case refused(notice: String)
    }

    /// How long a call waits before it is queued (W18).
    nonisolated static let timeout: Duration = .seconds(10)

    private static var isDraining = false

    /// W18. `listID` and `itemIDs` are lowercase.
    @discardableResult
    static func perform(listID: String, itemIDs: [String], accountScope: String, action: GroupWire.ReviewAction = .confirm,
                        backend: ReviewBackend = SupabaseReviewBackend(),
                        timeout: Duration = CompanionReview.timeout, now: Date = .now) async -> Outcome {
        let actionName = action == .reject ? "reject" : "confirm"
        // 1. The snapshot must show this person approving on the list.
        let lists = AppGroupService.readWidgetData()
        let list = lists.first { $0.id.lowercased() == listID && $0.accountScope == accountScope }
        guard let list, list.isAdmin == true, let listUUID = UUID(uuidString: listID) else {
            let text = CompanionReviewSupport.notAdminNotice(list: list?.name)
            return stop(text, accountScope: accountScope, now: now)
        }
        let items = itemIDs.compactMap(UUID.init(uuidString:))
        guard !items.isEmpty else { return .refused(notice: "") }

        // 2. Show the approval at once.
        let saved = CompanionReviewSupport.showReviewed(listID: listID, itemIDs: itemIDs, action: actionName, accountScope: accountScope)
        WidgetReloads.reloadSnapshotKinds()

        // 3. Send it.
        guard backend.hasSession else {
            revert(saved, accountScope: accountScope)
            return stop(CompanionReviewSupport.signInNotice, accountScope: accountScope, now: now)
        }
        do {
            let reply = try await withTimeout(timeout) { try await backend.review(listID: listUUID, items: items, action: action) }
            await backend.didReview(listID: listUUID, handled: reply.handled)
            CompanionReviewSupport.clearNotices(accountScope: accountScope, now: now)
            NotificationCenter.default.post(name: .companionInboxChanged, object: nil)
            WidgetReloads.reloadSnapshotKinds()
            return .approved
        } catch {
            switch CompanionReviewFailure.classify(error) {
            case .network:
                let queued = (try? AppGroupService.enqueueReview(
                    ReviewQueueItem(listID: listID, itemIDs: itemIDs, action: actionName, requestedAt: now),
                    accountScope: accountScope)) != nil
                if queued {
                    NotificationCenter.default.post(name: .companionInboxChanged, object: nil)
                    return .queued
                }
                revert(saved, accountScope: accountScope)
                return stop(CompanionReviewSupport.failedNotice, accountScope: accountScope, now: now)
            case .signedOut:
                revert(saved, accountScope: accountScope)
                return stop(CompanionReviewSupport.signInNotice, accountScope: accountScope, now: now)
            case .refused:
                revert(saved, accountScope: accountScope)
                return stop(CompanionReviewSupport.notAdminNotice(list: list.name), accountScope: accountScope, now: now)
            case .other:
                revert(saved, accountScope: accountScope)
                return stop(CompanionReviewSupport.failedNotice, accountScope: accountScope, now: now)
            }
        }
    }

    /// W19. Sends each queued review in order. A success or a definite refusal acknowledges it (a refusal also writes a
    /// notice); a network error or a missing session keeps it, and stops: the rest would fail the same way.
    static func drain(accountScope: String, backend: ReviewBackend = SupabaseReviewBackend(),
                      timeout: Duration = CompanionReview.timeout, now: Date = .now) async {
        guard !isDraining, backend.hasSession,
              let entries = try? AppGroupService.readReviewQueue(accountScope: accountScope), !entries.isEmpty else { return }
        isDraining = true
        defer { isDraining = false }
        var processed = Set<UUID>()
        var refusedNotice: String?
        for entry in entries {
            let request = entry.payload
            guard let listID = UUID(uuidString: request.listID) else { processed.insert(entry.id); continue }
            let items = request.itemIDs.compactMap(UUID.init(uuidString:))
            guard !items.isEmpty else { processed.insert(entry.id); continue }
            let action: GroupWire.ReviewAction = request.action == "reject" ? .reject : .confirm
            do {
                let reply = try await withTimeout(timeout) { try await backend.review(listID: listID, items: items, action: action) }
                await backend.didReview(listID: listID, handled: reply.handled)
                processed.insert(entry.id)
            } catch {
                switch CompanionReviewFailure.classify(error) {
                case .refused:
                    processed.insert(entry.id)
                    let name = AppGroupService.readWidgetData().first { $0.id.lowercased() == request.listID.lowercased() }?.name
                    refusedNotice = CompanionReviewSupport.notAdminNotice(list: name)
                case .network, .signedOut:
                    break
                case .other:
                    // Not a refusal and not the network: it won't change by waiting. Drop it with a notice.
                    processed.insert(entry.id)
                    refusedNotice = CompanionReviewSupport.failedNotice
                }
                if CompanionReviewFailure.classify(error) == .network || CompanionReviewFailure.classify(error) == .signedOut { break }
            }
        }
        guard !processed.isEmpty else { return }
        try? AppGroupService.clearReviewQueue(processedIDs: processed, accountScope: accountScope)
        if let refusedNotice {
            CompanionReviewSupport.writeNotice(refusedNotice, accountScope: accountScope, now: now)
        } else {
            CompanionReviewSupport.clearNotices(accountScope: accountScope, now: now)
        }
        // The app writes the snapshot from its own store again: what the server did is in it now, and a refusal puts the
        // item back.
        NotificationCenter.default.post(name: .companionInboxChanged, object: nil)
        WidgetReloads.reloadSnapshotKinds()
    }

    // MARK: Pieces

    private static func stop(_ notice: String, accountScope: String, now: Date) -> Outcome {
        CompanionReviewSupport.writeNotice(notice, accountScope: accountScope, now: now)
        WidgetReloads.reloadSnapshotKinds()
        return .refused(notice: notice)
    }

    private static func revert(_ saved: CompanionReviewSupport.Saved?, accountScope: String) {
        if let saved { CompanionReviewSupport.revert(saved, accountScope: accountScope) }
    }

    /// Runs `operation`, giving up with `Timeout` when it takes longer than `limit`.
    private static func withTimeout<T: Sendable>(_ limit: Duration, _ operation: @escaping @MainActor () async throws -> T) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask { @MainActor in try await operation() }
            group.addTask { try await Task.sleep(for: limit); throw Timeout() }
            defer { group.cancelAll() }
            guard let first = try await group.next() else { throw Timeout() }
            return first
        }
    }
}

/// The app's conformance (W17): the extension can't see it, so there `perform()` queues instead.
extension ApproveTicksIntent: CompanionReviewing {
    @MainActor func review(listID: String, itemIDs: [String], accountScope: String) async {
        await CompanionReview.perform(listID: listID, itemIDs: itemIDs, accountScope: accountScope)
    }
}
