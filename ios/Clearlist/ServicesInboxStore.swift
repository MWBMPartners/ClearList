//
//  ServicesInboxStore.swift
//  Clearlist
//
//  The Smart Inbox as the device sees it (S1-11; the UI, S1-12, binds to this). One store, per signed-in
//  account:
//
//  • POLL. `refresh()` calls `inbox_state` with the opaque cursor and calls again straight away while `more`
//    is true. Rows can repeat, so imports and actions are upserted by id. The cursor and the rows are cached
//    per account (`Library/Caches/inbox/<scope>.json`), so a relaunch starts from where it stopped.
//    Triggers: the app coming to the foreground (`foreground(scope:)`), after an upload (`afterUpload()`), and
//    on demand (`refresh()`).
//  • RECONCILE. Each outbox item that has an import (the id recorded at upload, else its `item_id`) takes that
//    import's status; an import that was dismissed, undone or merged as a duplicate drops its outbox item.
//  • APPLY. Approved actions go to `InboxApplier`; an undone one is compensated by fingerprint. Replies update
//    the held rows.
//  • DECIDE. `decide` sends the version the person saw. A `stale_version` refusal fetches the state again and
//    answers `.stale`; nothing is retried blind.
//  • ACCOUNT. Everything is keyed by the account scope. A reply that comes back after the account changed is
//    dropped, and another account's rows never reach the applier.
//
//  Logs hold no text bodies, names or URLs; only counts and codes.
//

import Foundation
import Observation

/// What a person decides about a proposed action.
nonisolated enum InboxDecision: Equatable, Sendable {
    case confirm
    case correct(InboxJSON)
    case dismiss
}

/// How a `decide` or `undo` ended.
@MainActor
enum InboxDecisionOutcome: Equatable {
    /// The server accepted it; the action as it now stands.
    case done(InboxActionRow)
    /// The action had moved (another device, the worker): the state was fetched again, so the rows are current.
    case stale
    /// Another device holds the apply lease (an undo meanwhile is refused until it finishes).
    case busy
    case failed(InboxAPIError)
}

/// One line of the inbox: a server import with its live actions, or an item still on this device.
nonisolated struct InboxRow: Identifiable, Equatable, Sendable {
    /// The import id, or the outbox item id for an item the server hasn't confirmed.
    let id: UUID
    var importID: UUID?
    /// The outbox item (`item_id`) behind this row on this device, if any.
    var outboxItemID: UUID?
    var kind: String?
    var channel: String?
    /// The server's status word (`ready`, `duplicate`, `dismissed`, `undone`... included).
    var serverStatus: String?
    /// The device status: nil for the server statuses with no row of their own (`ready`, `duplicate`,
    /// `dismissed`, `undone`). `ready` reads as being filed.
    var status: InboxStatus?
    var title: String?
    var url: String?
    var textPreview: String?
    var capturedAt: String?
    var lastError: String?
    /// `{attachment_id, mime, byte_size, page_count}` while the server still keeps the original document.
    var original: InboxJSON?
    /// The live (not superseded) actions, in order.
    var actions: [InboxActionRow]
    var isLocalOnly: Bool { importID == nil }
    /// Counts toward the toolbar number.
    var isUnresolved: Bool { status?.isUnresolved ?? false }
    /// Something here waits for the person (a proposal to confirm, correct or dismiss).
    /// (A typed draft held for later is never a proposal: nothing to confirm.)
    var hasProposal: Bool { actions.contains { $0.state == "proposed" && !InboxActionKind.isTypedDraft($0.kind) } }
}

@MainActor @Observable
final class InboxStore {
    static let shared = InboxStore()

    // MARK: What the UI reads

    /// The inbox, newest first. Includes items still on this device (`isLocalOnly`).
    private(set) var rows: [InboxRow] = []
    /// The toolbar number: what needs the person (the server's `unresolved`, plus items that failed before reaching it).
    private(set) var unresolvedCount = 0
    private(set) var isRefreshing = false
    private(set) var lastError: InboxAPIError?
    /// Records an undo kept because they were edited since ("You've changed this since; it was kept"), by action id.
    private(set) var keptByUndo: [UUID: [UUID]] = [:]
    /// Recipe suggestions as applied on this device, by action id: on a list or not.
    private(set) var suggestionsByAction: [UUID: [InboxSuggestedItem]] = [:]

    // MARK: Dependencies

    @ObservationIgnored let api: InboxAPI
    @ObservationIgnored let applier: InboxApplier
    @ObservationIgnored private let outbox: () -> InboxOutbox?
    @ObservationIgnored private let scopeProvider: () -> String
    @ObservationIgnored private let cacheDirectory: URL
    @ObservationIgnored private let keys: InboxCaptureKeyManager?
    @ObservationIgnored private let drainOutbox: (String) async -> Void
    @ObservationIgnored private let waitForUploads: () async -> Void
    @ObservationIgnored private let cancelUploads: (String) async -> Void
    @ObservationIgnored private let pageSize: Int

    @ObservationIgnored private var scope = "guest"
    @ObservationIgnored private var cursor: String?
    @ObservationIgnored private var imports: [UUID: InboxImportRow] = [:]
    @ObservationIgnored private var actions: [UUID: InboxActionRow] = [:]
    @ObservationIgnored private var serverUnresolved = 0
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    @ObservationIgnored private var refreshAgain = false
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    /// Most pages one refresh will read (a runaway `more` can't loop forever).
    static let maxPages = 50

    private convenience init() {
        #if DEBUG
        // UI tests only (`-clearlist.uiTestSeedInbox YES`): a fake server and its own account, nothing real.
        if UITestInboxSeed.isActive {
            self.init(api: InboxAPI(transport: UITestInboxSeed.server), scope: { UITestInboxSeed.scope },
                      cacheDirectory: UITestInboxSeed.cacheDirectory)
            return
        }
        #endif
        let supabase = SupabaseManager.shared
        let api = InboxAPI(transport: SupabaseInboxTransport(supabase: supabase))
        self.init(api: api, scope: { supabase.accountScope }, outbox: { InboxOutbox.appGroup() },
                  keys: InboxCaptureKeyManager(api: api))
    }

    /// Everything but `api` and `scope` has a production default; tests pass their own.
    init(api: InboxAPI, scope: @escaping () -> String, applier: InboxApplier? = nil, outbox: @escaping () -> InboxOutbox? = { nil },
         cacheDirectory: URL? = nil, keys: InboxCaptureKeyManager? = nil, pageSize: Int = 100,
         drain: @escaping (String) async -> Void = { scope in _ = await InboxUploader.app?.drain(scope: scope) },
         waitForUploads: @escaping () async -> Void = { await InboxUploader.app?.waitUntilIdle() },
         cancelUploads: @escaping (String) async -> Void = { scope in await InboxUploader.app?.cancelAll(scope: scope) }) {
        self.api = api
        self.cancelUploads = cancelUploads
        self.scopeProvider = scope
        self.applier = applier ?? InboxApplier(api: api, scope: scope)
        self.outbox = outbox
        self.cacheDirectory = cacheDirectory ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("inbox", isDirectory: true)
        self.keys = keys
        self.drainOutbox = drain
        self.waitForUploads = waitForUploads
        self.pageSize = pageSize
    }

    // MARK: Lifecycle

    /// Listens for the uploader's rejected-key notice, so a 401 registers a new key without waiting for the
    /// next foreground. Call once at launch.
    func start() {
        guard observers.isEmpty else { return }
        observers.append(NotificationCenter.default.addObserver(forName: .inboxCaptureKeyRejected, object: nil, queue: .main) { [weak self] note in
            let rejected = note.userInfo?["scope"] as? String
            Task { @MainActor in
                guard let self, let rejected, rejected == self.scopeProvider() else { return }
                await self.keys?.ensureRegistered(scope: rejected)
            }
        })
    }

    /// The app is in front: register a key if none is stored or the server refused it, send what the outbox
    /// holds, and read the state. Then, once the uploads settle, read it again (they may have been received).
    func foreground(scope: String? = nil) async {
        let account = scope ?? scopeProvider()
        guard account != "guest" else { activate("guest"); return }
        activate(account)
        await keys?.ensureRegistered(scope: account)
        await refresh()
        await drainOutbox(account)
        let wait = waitForUploads
        Task { [weak self] in
            await wait()
            await self?.afterUpload()
        }
    }

    /// Reads the state after an upload finished.
    func afterUpload() async { await refresh() }

    /// Before sign-out, while the session is still valid: revokes this device's capture key and drops the
    /// account's cached rows and pending acknowledgements. Local records the inbox created stay (they are the
    /// person's own).
    func willSignOut() async {
        let account = scope == "guest" ? scopeProvider() : scope
        await keys?.revoke(scope: account)
        forget(scope: account)
    }

    /// Sign-out (normal or forced), account deletion or an account switch: nothing of `scope` stays in memory, in
    /// the cache, in the outbox (shared documents waiting to send) or in the Keychain (the capture key). Local
    /// only, no network, safe to call twice. The records the inbox filed stay: they are the person's own.
    /// The device's smart-filing switch belongs to the App Group, not to an account, so it is turned off too: the
    /// next account's shares never upload until its own settings (`adopt`) or its own toggle turn it on (S2-18,
    /// P1-M2). `keepSwitch` is for an account that stays signed in (its data deleted, its settings kept).
    func forget(scope: String, keepSwitch: Bool = false) {
        if !keepSwitch { InboxSmartFiling.setEnabled(false) }
        // A send already in flight must not land after this (P1-L3): stop this account's tasks and their body files.
        let stop = cancelUploads
        Task { await stop(scope) }
        try? FileManager.default.removeItem(at: cacheURL(scope))
        InboxPendingAcks.removeAll(scope: scope, defaults: .standard)
        InboxReconcileReports.removeAll(scope: scope, defaults: .standard)
        InboxAppliedLedger.removeAll(scope: scope, defaults: .standard)
        try? outbox()?.removeAccountData(scope: scope)
        if let keys {
            keys.keychain.delete(scope: scope)
            keys.flag.clear(scope: scope)
        }
        if self.scope == scope { activate("guest") }
    }

    /// Before "Delete Smart Inbox Data" calls the server: stops the signed-in account's sends in flight, so none lands after
    /// the delete and recreates what it removed (P1-L3).
    func stopCurrentUploads() async {
        let account = scope == "guest" ? scopeProvider() : scope
        guard account != "guest" else { return }
        await cancelUploads(account)
    }

    /// After "Delete Smart Inbox Data" succeeded on the server: forgets the signed-in account's inbox data on this
    /// device (S2-14). Local only; nothing happens for a guest.
    func forgetCurrentAccount() {
        let account = scope == "guest" ? scopeProvider() : scope
        guard account != "guest" else { return }
        forget(scope: account, keepSwitch: true)
    }

    /// Makes `account` the one the store shows; the previous account's rows leave memory.
    private func activate(_ account: String) {
        guard account != scope else { return }
        scope = account
        cursor = nil
        imports = [:]
        actions = [:]
        serverUnresolved = 0
        keptByUndo = [:]
        suggestionsByAction = [:]
        lastError = nil
        if account != "guest" { loadCache() }
        rebuild()
    }

    // MARK: Refresh

    /// Reads every page of the state, reconciles the outbox, applies what is approved, and rebuilds the rows.
    /// Calls that arrive while one is running are folded into one more pass.
    func refresh() async {
        if let task = refreshTask {
            refreshAgain = true
            await task.value
            return
        }
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            repeat {
                self.refreshAgain = false
                await self.refreshOnce()
            } while self.refreshAgain
        }
        refreshTask = task
        isRefreshing = true
        await task.value
        refreshTask = nil
        isRefreshing = false
    }

    private func refreshOnce() async {
        let account = scopeProvider()
        activate(account)
        guard account != "guest" else { return }
        var applyNeeded = false
        for _ in 0..<Self.maxPages {
            let reply: InboxStateReply
            do { reply = try await api.state(since: cursor, limit: pageSize) }
            catch {
                if scopeProvider() == account { lastError = InboxAPIError.from(thrown: error) }
                break
            }
            guard scopeProvider() == account, scope == account else { return }
            lastError = nil
            merge(reply, scope: account)
            applyNeeded = true
            if !reply.more { break }
        }
        guard scopeProvider() == account else { return }
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        if applyNeeded { await applyApproved(scope: account) }
    }

    private func merge(_ reply: InboxStateReply, scope account: String) {
        for row in reply.imports { imports[row.id] = row }
        for var row in reply.actions {
            row.accountScope = account
            actions[row.id] = row
        }
        cursor = reply.cursor ?? cursor
        serverUnresolved = reply.unresolved
    }

    // MARK: Apply

    private func applyApproved(scope account: String) async {
        let todo = actions.values.filter { $0.accountScope == account }
        let results = await applier.process(Array(todo))
        guard scopeProvider() == account, scope == account else { return }
        var changed = false
        for result in results {
            if let reply = result.reply { absorb(reply, scope: account); changed = true }
            if case .applied(_, _, _, let suggestions) = result.outcome, !suggestions.isEmpty {
                suggestionsByAction[result.actionID] = suggestions
            }
        }
        // `process` compensated the undone actions this device had applied; what it kept is the person's to see.
        for (id, report) in applier.undoReports where !report.kept.isEmpty { keptByUndo[id] = report.kept; changed = true }
        if changed { saveCache(); rebuild() }
    }

    /// Keeps a writer's answer: the action, its import and the account's unresolved count.
    private func absorb(_ reply: InboxActionReply, scope account: String) {
        var action = reply.action
        action.accountScope = account
        actions[action.id] = action
        if let row = reply.import { imports[row.id] = row }
        if let unresolved = reply.unresolved { serverUnresolved = unresolved }
    }

    // MARK: Decide and undo

    /// Confirms, corrects or dismisses a proposal with the version the person saw.
    @discardableResult
    func decide(_ action: InboxActionRow, _ decision: InboxDecision) async -> InboxDecisionOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account else { return .failed(.unauthorized) }
        let result: InboxActionReply
        do {
            switch decision {
            case .confirm: result = try await api.decide(action: action.id, .confirm, version: action.version)
            case .correct(let payload): result = try await api.decide(action: action.id, .correct, payload: payload, version: action.version)
            case .dismiss: result = try await api.decide(action: action.id, .dismiss, version: action.version)
            }
        } catch {
            return await failure(InboxAPIError.from(thrown: error))
        }
        guard scopeProvider() == account else { return .failed(.cancelled) }
        absorb(result, scope: account)
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        // An approved action is applied now, without waiting for the next poll.
        if result.action.state == "approved" { await applyApproved(scope: account) }
        return .done(actions[action.id] ?? result.action)
    }

    /// Undoes an applied action: the server records the intent, then this device removes what it inserted and
    /// the person hasn't edited. `keptByUndo[action.id]` lists what was kept.
    @discardableResult
    func undo(_ action: InboxActionRow) async -> InboxDecisionOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account else { return .failed(.unauthorized) }
        let result: InboxActionReply
        do { result = try await api.undo(action: action.id, version: action.version) }
        catch { return await failure(InboxAPIError.from(thrown: error)) }
        guard scopeProvider() == account else { return .failed(.cancelled) }
        absorb(result, scope: account)
        _ = applier.compensate(actions[action.id] ?? result.action)
        if let report = applier.undoReports[action.id], !report.kept.isEmpty { keptByUndo[action.id] = report.kept }
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        return .done(actions[action.id] ?? result.action)
    }

    private func failure(_ error: InboxAPIError) async -> InboxDecisionOutcome {
        switch error {
        case .refused(.staleVersion, _), .refused(.notFound, _), .refused(.invalidState, _):
            await refresh()
            return .stale
        case .refused(.claimed, _):
            await refresh()
            return .busy
        default:
            return .failed(error)
        }
    }

    // MARK: Outbox

    /// Gives each outbox item the status of its import.
    private func reconcileOutbox(scope account: String) {
        guard let box = outbox(), let items = try? box.items(scope: account), !items.isEmpty else { return }
        let byItem = Dictionary(imports.values.compactMap { row in row.itemID.map { ($0, row) } }, uniquingKeysWith: { first, _ in first })
        for item in items {
            guard let row = item.importID.flatMap({ imports[$0] }) ?? byItem[item.id] else { continue }
            switch row.status {
            case "duplicate", "dismissed", "undone":
                // Resolved without a filing: nothing more for this device to keep.
                _ = try? box.remove(id: item.id, scope: account)
            default:
                let target = InboxStatus(serverStatus: row.status) ?? (row.status == "ready" ? .processing : nil)
                guard let target, target != item.status, item.status.canMove(to: target) else {
                    if item.importID == nil, item.status.isConfirmedByServer { _ = try? box.move(id: item.id, scope: account, to: item.status, error: item.lastError, importID: row.id) }
                    continue
                }
                _ = try? box.move(id: item.id, scope: account, to: target, error: row.lastError, importID: row.id)
            }
        }
        _ = try? box.sweepFiled()
    }

    // MARK: Rows

    private func rebuild() {
        guard scope != "guest" else {
            rows = []
            unresolvedCount = 0
            publishWidgetSnapshot()
            return
        }
        let live = Dictionary(grouping: actions.values.filter { $0.isLive && $0.accountScope == scope }, by: \.importID)
            .mapValues { $0.sorted { ($0.ordinal ?? 0, $0.createdAt ?? "") < ($1.ordinal ?? 0, $1.createdAt ?? "") } }
        let items = (try? outbox()?.items(scope: scope)) ?? []
        var itemsByImport: [UUID: InboxOutboxItem] = [:]
        for item in items {
            if let importID = item.importID ?? imports.values.first(where: { $0.itemID == item.id })?.id { itemsByImport[importID] = item }
        }
        var built: [(sort: String, row: InboxRow)] = []
        for row in imports.values {
            let item = itemsByImport[row.id]
            let status = InboxStatus(serverStatus: row.status) ?? (row.status == "ready" ? .processing : nil)
            built.append((row.capturedAt ?? row.createdAt ?? "", InboxRow(
                id: row.id, importID: row.id, outboxItemID: item?.id ?? row.itemID, kind: row.kind, channel: row.channel,
                serverStatus: row.status, status: status,
                title: row.source?["title"]?.string ?? item?.title ?? item?.fileName,
                url: row.url ?? row.source?["url"]?.string, textPreview: row.textPreview,
                capturedAt: row.capturedAt, lastError: row.lastError, original: Self.keptOriginal(row.original),
                actions: live[row.id] ?? [])))
        }
        let known = Set(itemsByImport.values.map(\.id))
        var localUnresolved = 0
        for item in items where !known.contains(item.id) {
            if item.status.isUnresolved { localUnresolved += 1 }
            let stamp = ISO8601DateFormatter().string(from: item.createdAt)
            built.append((stamp, InboxRow(id: item.id, importID: nil, outboxItemID: item.id, kind: item.kind.rawValue,
                                          channel: item.channel, serverStatus: nil, status: item.status,
                                          title: item.title ?? item.fileName, url: item.url, textPreview: nil,
                                          capturedAt: stamp, lastError: item.lastError, original: nil, actions: [])))
        }
        rows = built.sorted { $0.sort > $1.sort }.map(\.row)
        unresolvedCount = serverUnresolved + localUnresolved
        publishWidgetSnapshot()
    }

    /// The count the Smart Inbox widget shows, and nothing else (docs/widgets/DESIGN.md W26): the number on the Home
    /// toolbar badge, and whether that button shows. Written under the active account; a change reloads the widget.
    func publishWidgetSnapshot() {
        let defaults = UserDefaults(suiteName: AppGroup.identifier)
        let enabled = InboxSheetModel.showsToolbarButton(smartFilingEnabled: InboxSmartFiling.isEnabled(in: defaults), rowCount: rows.count)
        if AppGroupService.writeWidgetInbox(WidgetInboxSnapshot(count: unresolvedCount, enabled: enabled)) {
            WidgetReloads.reload([WidgetKinds.inbox])
        }
    }

    /// The original, or nil for `null` (purged, or never kept).
    private static func keptOriginal(_ json: InboxJSON?) -> InboxJSON? {
        if case .object = json { return json }
        return nil
    }

    // MARK: Cache

    private struct Cache: Codable {
        var version = 1
        var cursor: String?
        var unresolved: Int
        var imports: [InboxImportRow]
        var actions: [InboxActionRow]
    }

    private func cacheURL(_ account: String) -> URL {
        let safe = String(account.unicodeScalars.map { $0.properties.isAlphabetic || ("0"..."9").contains($0) || $0 == "-" ? Character($0) : "_" })
        return cacheDirectory.appendingPathComponent("\(safe).json")
    }

    private func loadCache() {
        guard let data = try? Data(contentsOf: cacheURL(scope)), let cache = try? JSONDecoder().decode(Cache.self, from: data),
              cache.version == 1 else { return }
        cursor = cache.cursor
        serverUnresolved = cache.unresolved
        imports = Dictionary(cache.imports.map { ($0.id, $0) }, uniquingKeysWith: { _, new in new })
        for var row in cache.actions {
            row.accountScope = scope
            actions[row.id] = row
        }
    }

    private func saveCache() {
        guard scope != "guest" else { return }
        let cache = Cache(cursor: cursor, unresolved: serverUnresolved, imports: Array(imports.values), actions: Array(actions.values))
        guard let data = try? JSONEncoder().encode(cache) else { return }
        try? FileManager.default.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
        try? data.write(to: cacheURL(scope), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
