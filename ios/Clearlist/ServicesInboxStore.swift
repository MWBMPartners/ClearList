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
//    answers `.stale`; nothing is retried blind. `dismiss` clears a whole capture that has nothing to decide.
//  • ACCOUNT. Everything is keyed by the account scope. A reply that comes back after the account changed is
//    dropped, and another account's rows never reach the applier.
//
//  Logs hold no text bodies, names or URLs; only counts and codes.
//

import Foundation
import SwiftData
import Observation

/// What a person decides about a proposed action.
nonisolated enum InboxDecision: Equatable, Sendable {
    case confirm
    case correct(InboxJSON)
    case dismiss
    /// A booking's changes were gone through one at a time, and the accepted ones are made: closed, not turned down.
    case reviewed
}

/// How a `decide` or `undo` ended.
@MainActor
enum InboxDecisionOutcome: Equatable {
    /// The server accepted it; the action as it now stands.
    case done(InboxActionRow)
    /// A whole capture was dismissed (`dismiss(_:)`): it had no action, so there is none to answer with.
    case dismissed
    /// The action had moved (another device, the worker): the state was fetched again, so the rows are current.
    case stale
    /// Another device holds the apply lease (an undo meanwhile is refused until it finishes).
    case busy
    case failed(InboxAPIError)
}

/// Something just filed, and where.
nonisolated struct InboxFiledNotice: Equatable, Sendable {
    var action: UUID
    var place: String
    /// Goes up with each new thing to say.
    var serial: Int
    /// What became of Undo.
    var note: String?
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
    /// What `inbox_state_v2` said about the item (§15.1).
    var details: InboxJSON? = nil
    /// When everything in it had been decided.
    var resolvedAt: String? = nil
    var isLocalOnly: Bool { importID == nil }
    /// Counts toward the toolbar number.
    var isUnresolved: Bool { status?.isUnresolved ?? false }
    /// Something here waits for the person (a proposal to confirm, correct or dismiss).
    /// (A typed draft held for later is never a proposal: nothing to confirm.)
    var hasProposal: Bool { actions.contains { $0.state == "proposed" && !InboxActionKind.isTypedDraft($0.kind) } }
    /// It waits for the person and has no open action to decide or undo, so the capture itself is what they dismiss. By status
    /// and action state only, never by why nothing was proposed. The states are the ones `inbox_dismiss_import` refuses.
    var canDismiss: Bool { isUnresolved && !actions.contains { ["proposed", "approved", "applying", "applied"].contains($0.state) } }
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
    /// Whether this person can choose where items are saved now: ClearList V2 is on here and the server says so (§15).
    private(set) var canChoose = false
    /// §19.4 `universal`, as last heard: kept with the cache, so a capture made offline still says where it was started.
    private(set) var universal = false
    /// The level set for each item type (§15.5); empty until read, or where choosing is off.
    private(set) var levels: [String: String] = [:]
    /// Moves whenever what was learned changes, so a suggestion or card already on screen is worked out again.
    private(set) var learningRevision = 0
    /// What ClearList could file by itself, once the person's own filing has shown it (`FilingPatterns`).
    private(set) var offer: FilingOffer?
    /// ClearList V2: what was just filed, for "Added to … · Undo" on whichever screen the person is on.
    private(set) var filed: InboxFiledNotice?
    /// The inbox sheet covers the app, so it shows the notice itself and the app's copy waits.
    var isSheetOpen = false
    /// What Undo did with a calendar entry ClearList added (A9), by action id.
    var calendarNotes: [UUID: String] = [:]
    /// An entry changed since it was added: Undo asks before removing it.
    var calendarAsk: InboxCalendarAsk?
    /// Moves when what the calendar lines rest on may have changed.
    var calendarRevision = 0

    // MARK: Dependencies

    @ObservationIgnored let api: InboxAPI
    @ObservationIgnored let applier: InboxApplier
    @ObservationIgnored let phoneCalendar: InboxCalendarKeeper
    /// The calendar lines that have been on screen, and as they were at the last tap on Add to Calendar.
    @ObservationIgnored var calendarSeen: [InboxCalendarNotice] = []
    @ObservationIgnored var calendarSeenAtTap: [InboxCalendarNotice] = []
    @ObservationIgnored private let outbox: () -> InboxOutbox?
    @ObservationIgnored private let scopeProvider: () -> String
    @ObservationIgnored private let cacheDirectory: URL
    @ObservationIgnored private let keys: InboxCaptureKeyManager?
    @ObservationIgnored private let drainOutbox: (String) async -> Void
    @ObservationIgnored private let waitForUploads: () async -> Void
    @ObservationIgnored private let cancelUploads: (String) async -> Void
    @ObservationIgnored private let pageSize: Int
    @ObservationIgnored let destinationsOn: () -> Bool
    /// The server has no `inbox_state_v2`: the older calls until the account changes or the app is next launched.
    @ObservationIgnored private var v2Missing = false
    /// The call the cached rows and cursor came from: 1 or 2.
    @ObservationIgnored private var contract = 1
    /// Choices being made or filed now, so a second tap or a refresh leaves them alone.
    @ObservationIgnored private var inFlight: Set<UUID> = []

    @ObservationIgnored private var scope = "guest"
    @ObservationIgnored private var cursor: String?
    @ObservationIgnored private var imports: [UUID: InboxImportRow] = [:]
    @ObservationIgnored private var actions: [UUID: InboxActionRow] = [:]
    @ObservationIgnored private var serverUnresolved = 0
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    @ObservationIgnored private var refreshAgain = false
    /// Set in what a refresh runs: a refresh asked for from there would wait for itself.
    @TaskLocal private static var isInRefresh = false
    /// What a refresh saved by itself, or tried to: not tried again until the app is next launched.
    @ObservationIgnored private var selfTried: Set<UUID> = []
    /// What `offer` was worked out from: it takes a moment, so only again when this changes.
    @ObservationIgnored private var offeredFrom: [String]?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    /// Most pages one refresh will read (a runaway `more` can't loop forever).
    static let maxPages = 50

    private convenience init() {
        #if DEBUG
        // UI tests only (`-clearlist.uiTestSeedInbox YES`): a fake server and its own account, nothing real.
        if UITestInboxSeed.isActive {
            if UITestInboxSeed.choosing { UITestInboxSeed.seedPlaces(ClearlistApp.sharedModelContainer.mainContext) }
            self.init(api: InboxAPI(transport: UITestInboxSeed.server), scope: { UITestInboxSeed.scope },
                      cacheDirectory: UITestInboxSeed.cacheDirectory, phoneCalendar: UITestInboxSeed.calendar)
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
         cancelUploads: @escaping (String) async -> Void = { scope in await InboxUploader.app?.cancelAll(scope: scope) },
         destinations: @escaping () -> Bool = { V2Flags.shell() }, phoneCalendar: (any InboxPhoneCalendar)? = nil) {
        self.destinationsOn = destinations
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
        self.phoneCalendar = InboxCalendarKeeper(calendar: phoneCalendar ?? SystemPhoneCalendar(), defaults: self.applier.defaults)
        self.applier.bookingStamp = { [weak self] id in self?.bookingStamp(planID: id) }
        self.applier.keepsSameReference = { [weak self] action in self?.isNarrowed(action) ?? false }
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
        if !keepSwitch { InboxSmartFiling.setEnabled(false); InboxOCR.inBlocks = false }
        // A send already in flight must not land after this (P1-L3): stop this account's tasks and their body files.
        let stop = cancelUploads
        Task { await stop(scope) }
        try? FileManager.default.removeItem(at: cacheURL(scope))
        InboxPendingAcks.removeAll(scope: scope, defaults: .standard)
        InboxReconcileReports.removeAll(scope: scope, defaults: .standard)
        InboxAppliedLedger.removeAll(scope: scope, defaults: applier.defaults)
        InboxChoiceJournal.removeAll(scope: scope, defaults: applier.defaults)
        let filing = FilingMemoryStore(defaults: applier.defaults, scope: scope)
        let offOnPhone = keepSwitch && filing.memory.offOnPhone == true
        InboxLearningStore.removeAll(scope: scope, defaults: applier.defaults)
        // Like that switch, this one stays as the person has it: what was deleted isn't made again by itself.
        if offOnPhone { filing.change { $0.offOnPhone = true } }
        InboxBookingAnswers.removeAll(scope: scope, defaults: applier.defaults)
        InboxDetailJournal.removeAll(scope: scope, defaults: applier.defaults)
        InboxCalendarKept.removeAll(scope: scope, defaults: applier.defaults)
        CaptureLocationStore.forget(scope: scope, defaults: applier.defaults)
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
        calendarNotes = [:]
        calendarAsk = nil
        calendarSeen = []
        calendarSeenAtTap = []
        suggestionsByAction = [:]
        lastError = nil
        canChoose = false
        heard(universal: false)
        levels = [:]
        filed = nil
        v2Missing = false
        contract = 1
        inFlight = []
        selfTried = []
        (offer, offeredFrom) = (nil, nil)
        if account != "guest" { loadCache() }
        rebuild()
    }

    // MARK: Refresh

    /// Reads every page of the state, reconciles the outbox, applies what is approved, and rebuilds the rows.
    /// Calls that arrive while one is running are folded into one more pass.
    func refresh() async {
        if Self.isInRefresh { return }
        if let task = refreshTask {
            refreshAgain = true
            await task.value
            return
        }
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            repeat {
                self.refreshAgain = false
                await Self.$isInRefresh.withValue(true) { await self.refreshOnce() }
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
            do { reply = try await statePage(scope: account) }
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
        if applyNeeded {
            await applyApproved(scope: account)
            await resumeChoices(scope: account)
            if await readLevels(scope: account) {
                await fileOwnPlaces(scope: account)
                notePlaced(scope: account)
                await fileLearned(scope: account)
                await workOutOffer(scope: account)
            }
        }
    }

    /// Receipts and recipes go to their own place without being asked about (`InboxSelfFiling`). One that can't be saved waits, as
    /// does everything while there is no connection.
    private func fileOwnPlaces(scope account: String) async {
        let ready = actions.values.filter { $0.accountScope == account && !selfTried.contains($0.id) && InboxSelfFiling.files($0, levels: levels) }
        for action in ready.sorted(by: { ($0.createdAt ?? "") < ($1.createdAt ?? "") }) {
            selfTried.insert(action.id)
            let outcome = await decide(action, .confirm)
            guard scopeProvider() == account, scope == account else { return }
            switch outcome {
            case .done(let now) where now.state != "proposed": filingMemory.change { $0.filedItself(action.id) }
            case .done, .dismissed: break
            // Not said yet, or said elsewhere: the next refresh knows.
            case .failed, .stale, .busy: selfTried.remove(action.id)
            }
        }
        rebuild()
    }

    // MARK: Filing by itself, once agreed

    /// What the person put, moved or took back since the last look (`FilingMemory.look`). Where a thing is now counts, however it
    /// got there: "Kept for later" and trips say nothing of where things like it go.
    private func notePlaced(scope account: String) {
        guard canChoose else { return }
        let mine = actions.values.filter {
            $0.accountScope == account && InboxSelfFiling.placed.contains($0.kind) && ["applied", "undone"].contains($0.state)
                && $0.chosen?.calendar == false && ["list", "project", "group", "keep"].contains($0.chosen?.kind)
        }
        guard !mine.isEmpty else { return }
        let lists = Dictionary(places(scope: account).lists.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let kept = InboxKeptList.id(for: account)
        func record(_ action: InboxActionRow) -> UUID? {
            let ids = action.plansPayload["new_ids"]
            return (ids?["item"] ?? ids?["items"]?.array?.first ?? ids?["plans"]?.array?.first)?.string.flatMap(UUID.init(uuidString:))
        }
        let wanted = mine.compactMap(record)
        let items = (try? applier.contextProvider().fetch(FetchDescriptor<ListItem>(predicate: #Predicate { wanted.contains($0.id) }))) ?? []
        let holding = Dictionary(items.compactMap { item in item.list.map { (item.id, $0) } }, uniquingKeysWith: { first, _ in first })
        /// Nil where it is nowhere that says anything. An item that is gone was where it was put.
        func place(_ action: InboxActionRow) -> String? {
            guard let list = record(action).flatMap({ holding[$0] }).map({ lists[$0.treeRootID] ?? $0 })
                ?? action.chosen?.id.flatMap(UUID.init(uuidString:)).flatMap({ lists[$0] }), list.id != kept else { return nil }
            let kind = InboxPlaces.kind(of: list)
            return kind == "list" || kind == "project" ? Destination(calendar: false, kind: kind, id: list.id.uuidString.lowercased()).place : nil
        }
        let standings = mine.compactMap { action -> FilingMemory.Standing? in
            let place = action.state == "applied" ? place(action) : nil
            guard place != nil || action.state == "undone" else { return nil }
            return FilingMemory.Standing(id: action.id, place: place, at: action.updatedAt ?? action.createdAt ?? "")
        }.sorted { ($0.at, $0.id.uuidString) < ($1.at, $1.id.uuidString) }
        let before = filingMemory.memory
        var memory = before
        memory.look(at: standings) { id in
            let action = actions[id]!
            return InboxSelfFiling.thing(action, imports[action.importID], kinds: .library)
        }
        guard memory != before else { return }
        filingMemory.change { $0 = memory }
        learningRevision += 1
    }

    /// Puts what waits where the patterns the person agreed to say. A list others have joined since is asked about, and so is
    /// something started in another list.
    private func fileLearned(scope account: String) async {
        let memory = filingMemory.memory, agreed = memory.agreed ?? []
        guard canChoose, !agreed.isEmpty else { return }
        let waiting = actions.values.filter { action in
            action.accountScope == account && !selfTried.contains(action.id) && !InboxSelfFiling.asks(levels[itemType(of: action)])
                && InboxSelfFiling.mayPlace(action, beside: actions.values.filter { $0.importID == action.importID })
                && [nil, "item"].contains(imports[action.importID]?.origin?["kind"]?.string)
        }
        for action in waiting.sorted(by: { ($0.createdAt ?? "") < ($1.createdAt ?? "") }) {
            let thing = InboxSelfFiling.thing(action, imports[action.importID], kinds: .library)
            guard let rule = FilingPatterns.place(for: thing, agreed: agreed, placed: memory.placed ?? []), let place = Destination(place: rule.place),
                  case .list(let list) = places(scope: account).target(place), rule.shared || !list.isSharedRemotely else { continue }
            selfTried.insert(action.id)
            _ = await choose(action, place, rule: rule)
            guard scopeProvider() == account, scope == account else { return }
            // Not said yet: the next refresh tries again.
            if actions[action.id]?.state == "proposed", actions[action.id]?.handedBack == nil { selfTried.remove(action.id) }
        }
    }

    /// Where the last things like it went, for the first suggestion. For a thing with a reading only where who makes it or whom it
    /// is for says so: the rest `DestinationSuggest` weighs itself.
    func usual(for action: InboxActionRow) -> FilingPatterns.Found? {
        guard canChoose, let placed = filingMemory.memory.placed, !placed.isEmpty,
              let found = FilingPatterns.found(for: InboxSelfFiling.thing(action, imports[action.importID], kinds: .library), in: placed,
                                               needed: FilingPatterns.hint) else { return nil }
        return action.kind != "item.save" || found.pattern.by != nil || found.pattern.who != nil ? found : nil
    }

    private func workOutOffer(scope account: String) async {
        let memory = filingMemory.memory
        let quiet = Set((memory.placed ?? []).suffix(8).map(\.id).filter { id in
            UUID(uuidString: id).flatMap { actions[$0] }.map { InboxSelfFiling.asks(levels[itemType(of: $0)]) } ?? false
        })
        let from = (memory.placed ?? []).map { "\($0.id) \($0.place)" } + (memory.agreed ?? []).map(\.id)
            + (memory.declined ?? []).map { "\($0)" } + quiet.sorted()
        guard canChoose, from != offeredFrom else { return }
        let found = await Task.detached(priority: .utility) { memory.offer { quiet.contains($0) } }.value
        guard scopeProvider() == account, scope == account else { return }
        offeredFrom = from
        offer = found.flatMap { found in
            guard let place = Destination(place: found.place), case .list(let list) = places(scope: account).target(place) else { return nil }
            return FilingOffer(found: found, about: found.pattern.words(.library), list: list.name, shared: list.isSharedRemotely)
        }
    }

    /// The pattern something in the row was filed by, in words.
    func filedAbout(_ row: InboxRow) -> String? {
        filingMemory.memory.itself?.first { one in one.rule != nil && row.actions.contains { $0.id == one.id } }?.about
    }

    /// "Yes, File Them": from now on, and what waits already goes there too. "Not Now" asks again after more of them.
    func answer(_ said: FilingOffer, yes: Bool) async {
        filingMemory.change { yes ? $0.agree(said.found, shared: said.shared) : $0.decline(said.found) }
        offer = nil
        learningRevision += 1
        if yes { await refresh() } else { await workOutOffer(scope: scopeProvider()) }
    }

    /// One page of the state: `inbox_state_v2` while ClearList V2 is on and the server has it, else `inbox_state`.
    private func statePage(scope account: String) async throws -> InboxStateReply {
        let wantsChoosing = destinationsOn() && !v2Missing
        // Rows that haven't changed aren't sent again, so the other call starts from the beginning.
        if (contract == 2) != wantsChoosing {
            contract = wantsChoosing ? 2 : 1
            cursor = nil
        }
        if wantsChoosing {
            if let reply = try await api.stateV2(since: cursor, limit: pageSize) {
                if scopeProvider() == account { canChoose = reply.destinations; heard(universal: reply.universal) }
                return reply
            }
            guard scopeProvider() == account else { throw InboxAPIError.cancelled }
            v2Missing = true
            contract = 1
            cursor = nil
        }
        canChoose = false
        heard(universal: false)
        return try await api.state(since: cursor, limit: pageSize)
    }

    /// The capture code reads it too, in the share extension as well.
    private func heard(universal on: Bool) {
        universal = on
        InboxOCR.inBlocks = on
    }

    /// The levels settings shows; nothing is asked for where choosing is off.
    func levelRows() async -> [InboxAutonomy] {
        guard canChoose else { return [] }
        return (try? await api.autonomy()) ?? []
    }

    /// False where choosing is off, and while the person's levels aren't known: then nothing is saved by itself.
    private func readLevels(scope account: String) async -> Bool {
        guard canChoose else { levels = [:]; return false }
        guard let read = try? await api.autonomy(), scopeProvider() == account, scope == account else { return false }
        levels = Dictionary(read.compactMap { row in row.level.map { (row.type, $0) } }, uniquingKeysWith: { first, _ in first })
        return true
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
            if case .applied(let created, _, _, let suggestions) = result.outcome {
                if !suggestions.isEmpty { suggestionsByAction[result.actionID] = suggestions }
                if created > 0 { noteFiled(result.actionID) }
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
        // The older writers don't send what `inbox_state_v2` adds: keep what is held.
        if action.apply == nil, let old = actions[action.id] {
            action.apply = old.apply
            action.destination = old.destination
            action.askedAgain = old.askedAgain
            action.undo = old.undo
        }
        actions[action.id] = action
        if var row = reply.import {
            if row.details == nil { row.details = imports[row.id]?.details }
            if row.booking == nil { row.booking = imports[row.id]?.booking }
            if row.understanding == nil { row.understanding = imports[row.id]?.understanding }
            if row.origin == nil { row.origin = imports[row.id]?.origin }
            imports[row.id] = row
        }
        if let unresolved = reply.unresolved { serverUnresolved = unresolved }
    }

    // MARK: Decide and undo

    /// Confirms, corrects or dismisses a proposal with the version the person saw.
    @discardableResult
    func decide(_ action: InboxActionRow, _ decision: InboxDecision) async -> InboxDecisionOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account else { return .failed(.unauthorized) }
        // Closing an action after something in it was accepted records it as reviewed, not dismissed.
        var decision = decision
        if case .dismiss = decision, InboxBooking.dismissal(bookingAnswers().answers(for: action.id)) == "reviewed" { decision = .reviewed }
        // Where some of the message's bookings are on a trip already, only the others are added.
        let add = newPlansOnly(action)
        if !add.isEmpty {
            switch decision {
            case .confirm: decision = .correct(InboxBooking.narrowed(action.payload, to: add))
            case .correct(let payload): decision = .correct(InboxBooking.narrowed(payload, to: add))
            case .dismiss, .reviewed: break
            }
        }
        let result: InboxActionReply
        do {
            switch decision {
            case .confirm: result = try await api.decide(action: action.id, .confirm, version: action.version)
            case .correct(let payload): result = try await api.decide(action: action.id, .correct, payload: payload, version: action.version)
            case .dismiss: result = try await api.decide(action: action.id, .dismiss, version: action.version)
            case .reviewed:
                if let closed = try await api.markReviewed(action: action.id, version: action.version) { result = closed }
                else { result = try await api.decide(action: action.id, .dismiss, version: action.version) }
            }
        } catch {
            return await failure(InboxAPIError.from(thrown: error))
        }
        guard scopeProvider() == account else { return .failed(.cancelled) }
        switch decision {
        case .dismiss, .reviewed: bookingAnswers().clear(action.id)
        case .confirm, .correct: break
        }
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
        let entryStays = action.calendarOutcome != nil && action.calendarStays
        let result: InboxActionReply
        do { result = try await api.undo(action: action.id, version: action.version) }
        catch { return await failure(InboxAPIError.from(thrown: error)) }
        guard scopeProvider() == account else { return .failed(.cancelled) }
        absorb(result, scope: account)
        if !filingMemory.memory.isSelfFiled(action.id) { forgetChoice(of: actions[action.id] ?? result.action, scope: account) }
        notePlaced(scope: account)
        _ = applier.compensate(actions[action.id] ?? result.action)
        if let report = applier.undoReports[action.id], !report.kept.isEmpty { keptByUndo[action.id] = report.kept }
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        await removeFromCalendar(action.id, scope: account, entryStays: entryStays)
        return .done(actions[action.id] ?? result.action)
    }

    /// Dismisses a capture that waits with nothing to decide (`InboxRow.canDismiss`). One that never reached the server exists
    /// only in the outbox, so it is removed there, online or not.
    @discardableResult
    func dismiss(_ row: InboxRow) async -> InboxDecisionOutcome {
        let account = scopeProvider()
        guard account != "guest", scope == account else { return .failed(.unauthorized) }
        guard let importID = row.importID else {
            do { _ = try outbox()?.remove(id: row.id, scope: account) } catch { return .failed(.malformed) }
            rebuild()
            return .dismissed
        }
        do {
            let reply = try await api.dismissImport(importID)
            guard scopeProvider() == account, scope == account else { return .failed(.cancelled) }
            imports[reply.import.id] = reply.import
            if let unresolved = reply.unresolved { serverUnresolved = unresolved }
        } catch {
            let refused = InboxAPIError.from(thrown: error)
            let outcome = await failure(refused)
            guard scopeProvider() == account, scope == account else { return .failed(.cancelled) }
            // Fetched again and nothing moved: the server refuses it (one that can't dismiss these yet), so say that and not
            // that it changed.
            guard outcome == .stale, rows.contains(where: { $0.id == row.id && $0.canDismiss }) else { return outcome }
            guard case .refused(.notFound, _) = refused else { return .failed(refused) }
            // The server no longer has it, and the state never names a deleted import: only this device's copy is left.
            imports[importID] = nil
            actions = actions.filter { $0.value.importID != importID }
        }
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        return .dismissed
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

    // MARK: Choosing a destination (§15)

    /// How a choice ended: filed (with the calendar entries still to be shown to the person), or why not.
    enum ChoiceOutcome: Equatable {
        case done(calendar: [CalendarDraft])
        case refused(String)
    }

    /// The person saved `action`, as they read it, to `destination`. `inGroup` is the list picked inside a chosen
    /// group; `payload` carries their corrections. The choice is online only; only its acknowledgement waits. `rule`: the
    /// pattern they agreed to, where ClearList does this by itself.
    func choose(_ action: InboxActionRow, _ destination: Destination, inGroup: UUID? = nil,
                payload: InboxJSON? = nil, rule: AgreedPattern? = nil) async -> ChoiceOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account else { return .refused(Self.sentence(.unauthorized)) }
        // A second tap does nothing, whether the first is still under way or already done.
        if let now = actions[action.id], now.state != "proposed" || now.version != action.version { return .done(calendar: []) }
        guard inFlight.insert(action.id).inserted else { return .done(calendar: []) }
        defer { inFlight.remove(action.id) }
        // Said first, so a filing finished after a kill still teaches nothing.
        if rule != nil || filingMemory.memory.isSelfFiled(action.id) {
            filingMemory.change {
                if let rule { $0.filedItself(action.id, by: rule, about: rule.pattern.words(.library)) }
                else { $0.itself?.removeAll { $0.id == action.id } }
            }
        }
        let add = newPlansOnly(action)
        let payload = add.isEmpty ? payload : InboxBooking.narrowed(payload ?? action.applyPayload, to: add)
        // The device's own targets are checked first, so nothing is claimed for one that can't take the item.
        if destination.kind != nil, !["newTrip", "keep", "item"].contains(destination.kind),
           case .unavailable(let reason) = places(scope: account).target(destination, inGroup: inGroup) {
            return .refused(InboxDestinationText.askedAgain(reason))
        }
        var picked = inGroup
        if destination.kind == "group", picked == nil, case .list(let list) = places(scope: account).target(destination) { picked = list.id }
        let journal = InboxChoiceJournal(defaults: applier.defaults, scope: account)
        journal.update(action.id) { $0.list = picked }
        let reply: InboxActionReply
        do {
            reply = try await api.choose(action: action.id, version: action.version, device: applier.deviceID(),
                                         destination: destination, payload: payload)
        } catch {
            let problem = InboxAPIError.from(thrown: error)
            if scopeProvider() == account {
                // Offline, the choice may still have landed: the entry stays, and the next refresh sorts it out.
                if case .refused = problem { journal.clear(action.id); await refresh() }
            }
            if case .refused(.destinationUnavailable, _) = problem, let reason = problem.detailsObject?["reason"]?.string {
                return .refused(InboxDestinationText.askedAgain(reason))
            }
            return .refused(Self.sentence(problem))
        }
        guard scopeProvider() == account else { return .refused(Self.sentence(.cancelled)) }
        absorb(reply, scope: account)
        let outcome = await file(action.id, scope: account)
        if rule == nil, scopeProvider() == account, scope == account {
            notePlaced(scope: account)
            await workOutOffer(scope: account)
        }
        return outcome
    }

    /// Files a choice this device holds the claim for, and answers the calendar entries it still wants.
    private func file(_ id: UUID, scope account: String) async -> ChoiceOutcome {
        guard let row = actions[id], let destination = row.chosen else { return finishChoice(scope: account, .done(calendar: [])) }
        if destination.kind != nil {
            let result = await applier.fileChoice(row)
            guard scopeProvider() == account, scope == account else { return .refused(Self.sentence(.cancelled)) }
            if let reply = result.reply { absorb(reply, scope: account) }
            switch result.outcome {
            case .sentToReview:
                return finishChoice(scope: account, .refused(InboxDestinationText.askedAgain(actions[id]?.handedBack?.reason ?? "failed")))
            case .failed(let error):
                return finishChoice(scope: account, .refused(Self.sentence(error)))
            default:
                break
            }
            if case .applied(let created, let skipped, _, _) = result.outcome {
                if created > 0 { noteFiled(id) }
                if row.kind == "item.set_details", skipped > 0 {
                    filed = InboxFiledNotice(action: id, place: "", serial: (filed?.serial ?? 0) + 1,
                                             note: String(localized: "Some values had changed, so they were left as they were."))   // OWNER REVIEW
                }
            }
            // What fits nowhere teaches nothing, an item's details say nothing about where things go, and what ClearList put there
            // by itself is not the person's word.
            if filingMemory.memory.isSelfFiled(id) {}
            else if row.kind == "item.save" { learnItem(row, destination, scope: account) }
            else if !destination.calendar && !row.kind.hasPrefix("item.") { learn(row, destination, scope: account) }
        }
        let drafts = destination.calendar ? calendarDrafts(for: actions[id] ?? row) : []
        return finishChoice(scope: account, .done(calendar: drafts))
    }

    private func finishChoice(scope account: String, _ outcome: ChoiceOutcome) -> ChoiceOutcome {
        guard scopeProvider() == account, scope == account else { return outcome }
        saveCache()
        reconcileOutbox(scope: account)
        rebuild()
        return outcome
    }

    /// The calendar entries for an action, filled from what the item printed.
    func calendarDrafts(for action: InboxActionRow) -> [CalendarDraft] {
        guard action.isDatedItem else { return [] }
        return InboxCalendarEntries.drafts(action, details: InboxDetails(imports[action.importID]?.details),
                                           deviceZone: .autoupdatingCurrent)
    }

    /// What the calendar editor reported. It is written down first, then sent; offline it is sent later.
    func calendarFinished(_ id: UUID, saved: Bool) async {
        let account = scopeProvider()
        guard account != "guest", let action = actions[id], action.accountScope == account, let destination = action.chosen
        else { return }
        let journal = InboxChoiceJournal(defaults: applier.defaults, scope: account)
        let applied = InboxAppliedLedger(defaults: applier.defaults, scope: account).recorded(for: id)
        journal.update(id) {
            // Only ever surer (§15.4).
            if $0.calendar != "saved" { $0.calendar = saved ? "saved" : "cancelled" }
            if destination.kind != nil { $0.applied = $0.applied ?? applied }
            $0.unsent = true
        }
        // Counted once: an entry added after a first cancel is the same choice.
        if action.calendarOutcome != "cancelled", saved { learn(action, destination, scope: account) }
        else if action.calendarOutcome != "cancelled", destination.kind != nil { learn(action, Destination(calendar: false, kind: destination.kind, id: destination.id), scope: account) }
        if let reply = await applier.sendAck(id), scopeProvider() == account, scope == account {
            absorb(reply, scope: account)
            _ = finishChoice(scope: account, .done(calendar: []))
        }
    }

    /// "Not Now" on a calendar-only choice that was never saved: the item is asked again.
    func giveUp(_ action: InboxActionRow) async -> ChoiceOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account, inFlight.insert(action.id).inserted else { return .done(calendar: []) }
        defer { inFlight.remove(action.id) }
        let result = await applier.release(action, reason: "cancelled")
        guard scopeProvider() == account, scope == account else { return .refused(Self.sentence(.cancelled)) }
        if let reply = result.reply { absorb(reply, scope: account) }
        if case .failed(let error) = result.outcome { return .refused(Self.sentence(error)) }
        return finishChoice(scope: account, .done(calendar: []))
    }

    /// Takes over a choice left unfinished, here or (once its claim has run out) on another device: the target is
    /// checked again, then filed.
    func resume(_ action: InboxActionRow) async -> ChoiceOutcome {
        let account = scopeProvider()
        guard account != "guest", action.accountScope == account, inFlight.insert(action.id).inserted else { return .done(calendar: []) }
        defer { inFlight.remove(action.id) }
        let reply: InboxActionReply
        do { reply = try await api.resume(action: action.id, device: applier.deviceID()) }
        catch {
            let problem = InboxAPIError.from(thrown: error)
            if case .refused = problem, scopeProvider() == account { await refresh() }
            return .refused(Self.sentence(problem))
        }
        guard scopeProvider() == account, scope == account else { return .refused(Self.sentence(.cancelled)) }
        absorb(reply, scope: account)
        if let reason = actions[action.id]?.handedBack?.reason {
            InboxChoiceJournal(defaults: applier.defaults, scope: account).clear(action.id)
            return finishChoice(scope: account, .refused(InboxDestinationText.askedAgain(reason)))
        }
        return await file(action.id, scope: account)
    }

    /// After a refresh: sends what is still owed, finishes choices this device claimed but never filed (a kill in
    /// between), and drops the journal entries that are done. A calendar editor is never opened by itself.
    private func resumeChoices(scope account: String) async {
        let journal = InboxChoiceJournal(defaults: applier.defaults, scope: account)
        let device = applier.deviceID()
        let mine = actions.values.filter {
            $0.accountScope == account && $0.state == "applying" && $0.claimDevice == device && !inFlight.contains($0.id)
                && ($0.chosen != nil ? $0.chosen?.kind != nil : journal.entry($0.id) != nil)
        }
        for action in mine {
            if applier.hasMarker(action.id, scope: account) {
                journal.update(action.id) {
                    $0.applied = InboxAppliedLedger(defaults: applier.defaults, scope: account).recorded(for: action.id) ?? [:]
                    $0.unsent = true
                }
            } else {
                _ = await resume(action)
            }
            guard scopeProvider() == account, scope == account else { return }
        }
        var changed = false
        for id in journal.actionIDs where !inFlight.contains(id) {
            if let reply = await applier.sendAck(id) {
                guard scopeProvider() == account, scope == account else { return }
                absorb(reply, scope: account)
                changed = true
            }
            // Done with: filed or handed back, and nothing left to say.
            if let state = actions[id]?.state, state != "applying", state != "approved", journal.entry(id)?.unsent == false {
                journal.clear(id)
            }
        }
        if changed { _ = finishChoice(scope: account, .done(calendar: [])) }
    }

    /// The places the review screen offers, read now.
    func places(scope account: String? = nil) -> InboxPlaces {
        InboxPlaces.load(applier.contextProvider(), scope: account ?? scopeProvider(), canAdd: applier.canAdd)
    }

    /// A list to save something to, made before the choice is sent. Its kind and colour follow its name, as New List's do.
    func makeList(named name: String, isGrocery: Bool) -> UUID {
        // A trip is an itinerary, not a list to keep things on.
        let suggested = ListKind.suggested(forName: name).flatMap { $0.id == "trip" ? nil : $0 }
        let kind = isGrocery ? ListKind.standard(for: .grocery) : suggested ?? ListKind.standard(for: .general)
        let list = ClearList(name: ServerBounds.text(name, limit: ServerBounds.nameLength), emoji: kind.emoji, listType: kind.type,
                             accentColorHex: kind.colorHex)
        AccountDataMigration.bindNewPersonalList(list)
        let context = applier.contextProvider()
        context.insert(list)
        try? context.save()
        return list.id
    }

    /// What the person usually chooses, on this device.
    var learning: InboxLearningStore { InboxLearningStore(defaults: applier.defaults, scope: scopeProvider()) }

    /// Who an item is from, as the learner remembers it: the provider, else the site it was shared from.
    func sender(of action: InboxActionRow) -> String? {
        if let provider = InboxDetails(imports[action.importID]?.details)?.provider { return provider }
        let row = imports[action.importID]
        return (row?.url ?? row?.source?["url"]?.string).flatMap { URL(string: $0)?.host }
    }

    func itemType(of action: InboxActionRow) -> String {
        if let type = InboxDetails(imports[action.importID]?.details)?.type, type != "notSure" { return type }
        switch action.kind {
        case "list.add_link": return "link"
        case "list.add_items": return "shopping"
        default: return "notSure"
        }
    }

    private func learn(_ action: InboxActionRow, _ choice: Destination, scope account: String) {
        defer { learningRevision += 1 }
        let journal = InboxChoiceJournal(defaults: applier.defaults, scope: account)
        guard journal.entry(action.id)?.learned != true else { return }
        let store = InboxLearningStore(defaults: applier.defaults, scope: account)
        store.save(DestinationLearning.record(store.state, type: itemType(of: action), sender: sender(of: action),
                                              choice: choice, today: InboxLearningStore.today()))
        journal.update(action.id) { $0.learned = true }
    }

    /// What this device remembers about things of any kind.
    var filingMemory: FilingMemoryStore { FilingMemoryStore(defaults: applier.defaults, scope: scopeProvider()) }

    /// A thing of any kind the person placed themselves: what it means and where it went. "Kept for later" says
    /// nothing about where things go; what the item would be kept under is held for when they move it to a list.
    private func learnItem(_ action: InboxActionRow, _ choice: Destination, scope account: String) {
        defer { learningRevision += 1 }
        let journal = InboxChoiceJournal(defaults: applier.defaults, scope: account)
        guard journal.entry(action.id)?.learned != true, let (item, meaning) = Self.meaning(of: action) else { return }
        let belongs = importRow(action.importID)?.subject(of: action)?["belongs"]?.array?.compactMap(\.string) ?? []
        let store = FilingMemoryStore(defaults: applier.defaults, scope: account)
        guard choice.kind != "keep" else { return store.change { $0.hold(item, belongs: belongs) } }
        store.change {
            $0.record(meaning, account: account, item: item, choice: choice, today: InboxLearningStore.today(), belongs: belongs)
        }
        journal.update(action.id) { $0.learned = true }
    }

    private static func meaning(of action: InboxActionRow) -> (UUID, CaptureMeaning)? {
        guard let payload = try? InboxPayloads.itemSave(action.applyPayload) else { return nil }
        return (payload.itemID, CaptureMeaning(InboxFacts.read(payload.facts), title: payload.title))
    }

    /// An undone save stops counting.
    private func forgetChoice(of action: InboxActionRow, scope account: String) {
        defer { learningRevision += 1 }
        guard let choice = action.chosen else { return }
        if action.kind == "item.save", let (item, meaning) = Self.meaning(of: action) {
            FilingMemoryStore(defaults: applier.defaults, scope: account).change {
                $0.forget(meaning, account: account, item: item, choice: choice)
            }
        }
        if action.kind.hasPrefix("item.") { return }
        let store = InboxLearningStore(defaults: applier.defaults, scope: account)
        var state = DestinationLearning.undo(store.state, type: itemType(of: action), sender: sender(of: action), choice: choice)
        if choice.calendar {
            state = DestinationLearning.undo(state, type: itemType(of: action), sender: sender(of: action),
                                             choice: Destination(calendar: false, kind: choice.kind, id: choice.id))
        }
        store.save(state)
    }

    /// Forgets one place and the choices behind it.
    func resetLearned(_ key: String) {
        let store = learning
        store.save(DestinationLearning.reset(store.state, key: key))
        learningRevision += 1
    }

    /// Settings ▸ Smart Inbox ▸ Forget What You've Learned.
    func forgetLearning() {
        defer { learningRevision += 1 }
        // A rule the person wrote isn't something learned: it stays until they remove it.
        InboxLearningStore.removeOwn(scope: scopeProvider(), defaults: applier.defaults)
        filingMemory.forgetLearned()
        offer = nil
    }

    private static func sentence(_ error: InboxAPIError) -> String {
        switch error {
        case .refused(.unavailable, _): return "Choosing where to save isn't available just now."
        case .refused(.claimed, _): return InboxSheetModel.message(for: .busy) ?? ""
        case .refused(.staleVersion, _), .refused(.invalidState, _), .refused(.notChosen, _), .refused(.notFound, _):
            return InboxSheetModel.message(for: .stale) ?? ""
        default: return InboxSheetModel.message(for: .failed(error)) ?? "ClearList couldn't do that. Try again."
        }
    }

    // MARK: Just filed (V2 G8)

    private static let addingKinds: Set<String> = ["trip.add_plans", "receipt.create", "recipe.create", "list.add_link",
                                                  "list.add_items", "expense.create", "bill.draft_split",
                                                  "item.save", "item.set_details"]

    /// The person chose to replace these of an item's own values, as they saw them (`InboxDetailJournal`).
    func allowReplacing(_ action: UUID, _ seen: [String: String]) {
        InboxDetailJournal(defaults: applier.defaults, scope: scopeProvider()).setSeen(seen.isEmpty ? nil : seen, for: action)
    }

    /// The row an action came with.
    func importRow(_ id: UUID) -> InboxImportRow? { imports[id] }
    /// The signed-in account, as the store was given it.
    var currentAccount: String { scopeProvider() }

    /// Says where an item went, once its records are here. Only with ClearList V2 on.

    private func noteFiled(_ id: UUID) {
        guard destinationsOn(), var action = actions[id], Self.addingKinds.contains(action.kind) else { return }
        // Filed here even while the server hasn't heard yet.
        action.state = "applied"
        let context = applier.contextProvider()
        let place: String?
        switch InboxDestination.resolve(action, in: context) {
        case .list(let list):
            place = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == list })))?.first?.name
        case .receipt: place = "Receipts"
        case .recipe: place = "Recipes"
        case nil: place = ["expense.create", "bill.draft_split"].contains(action.kind) ? "Bills" : nil
        }
        guard let place else { return }
        filed = InboxFiledNotice(action: id, place: place, serial: (filed?.serial ?? 0) + 1)
        if action.kind == "trip.add_plans" {
            Task { await NotificationService.shared.refreshDueReminders(in: context) }
        }
    }

    /// Undo from the notice is offered only while the server would take it.
    var canUndoFiled: Bool { filed.flatMap { actions[$0.action] }.map(InboxSheetModel.canUndo) ?? false }

    func dismissFiled() { filed = nil }

    /// An undone row leaves the sheet, so what Undo did with the calendar is said where the notice shows.
    func sayUndone(_ id: UUID) {
        guard let line = calendarNotes[id] else { return }
        filed = InboxFiledNotice(action: id, place: "", serial: (filed?.serial ?? 0) + 1,
                                 note: "Undone. \(line)")
    }

    func undoFiled() async {
        guard var notice = filed, let action = actions[notice.action] else { return }
        let outcome = await undo(action)
        notice.serial += 1
        if let message = InboxSheetModel.message(for: outcome) { notice.note = message }
        else if let kept = keptByUndo[action.id], !kept.isEmpty { notice.note = InboxSheetModel.keptNote(count: kept.count) }
        else { notice.note = "Undone" }
        if let calendar = calendarNotes[action.id] {
            let said = notice.note ?? ""
            notice.note = said == "Undone" ? "Undone. \(calendar)" : "\(said) \(calendar)"
        }
        filed = notice
    }

    // MARK: Bookings (V2 G1)

    private func bookingStamp(planID: UUID) -> InboxBooking.Stamp? {
        guard destinationsOn() else { return nil }
        let id = planID.uuidString.lowercased()
        for action in actions.values where action.kind == "trip.add_plans" {
            let ids = action.plansPayload["new_ids"]?["plans"]?.array?.map { $0.string?.lowercased() } ?? []
            guard let index = ids.firstIndex(of: id), let details = InboxDetails(imports[action.importID]?.details) else { continue }
            // The first plan of the message, which a narrowed action may no longer add.
            let first = details.facts.first?.plan.map { $0.lowercased() == id } ?? (index == 0)
            return InboxBooking.stamp(planID: id, isFirst: first, facts: details.facts, cancelBy: details.cancelBy,
                                      zoneAssumed: details.cancelByZoneAssumed, sentAt: details.sentAt)
        }
        return nil
    }

    func bookingAnswers() -> InboxBookingAnswers { InboxBookingAnswers(defaults: applier.defaults, scope: scope) }

    /// Whether the person was left with only the new plans of this action.
    private func isNarrowed(_ id: UUID) -> Bool {
        guard let action = actions[id], action.kind == "trip.add_plans",
              let details = InboxDetails(imports[action.importID]?.details) else { return false }
        return InboxBooking.isNarrowed(planIDs: Self.planIDs(action), described: details.facts.compactMap(\.plan))
    }

    /// The only plans confirming `action` may add; empty when it adds what it says.
    private func newPlansOnly(_ action: InboxActionRow) -> [String] {
        action.kind == "trip.add_plans" ? bookingReview(for: action)?.review.add ?? [] : []
    }

    private static func planIDs(_ action: InboxActionRow) -> [String] {
        action.plansPayload["new_ids"]?["plans"]?.array?.compactMap { $0.string?.lowercased() } ?? []
    }

    /// The Booking Changes sheet for the next part still to answer; nil when there is nothing to ask.
    func bookingRequest(for action: InboxActionRow) -> BookingChangeRequest? { bookingReview(for: action)?.request }

    /// Where a proposed confirmation about a booking already on a trip stands. Nothing is written by asking.
    func bookingReview(for action: InboxActionRow) -> (review: InboxBooking.Review, request: BookingChangeRequest?)? {
        guard destinationsOn(), action.state == "proposed",
              ["trip.add_plans", "trip.update_plans", "trip.cancel_plans"].contains(action.kind),
              let row = imports[action.importID], let details = InboxDetails(row.details) else { return nil }
        let lists = (try? applier.contextProvider().fetch(FetchDescriptor<ClearList>())) ?? []
        // Plans on a trip this account sees.
        let plans = lists.filter { list in
            !list.isDeleted && list.isVisible(in: action.accountScope)
                && lists.first { $0.id == list.treeRootID }?.isItinerary == true
        }.flatMap(TripPlanEdits.plans(of:))

        let booking = row.booking
        let saidAt = (booking?["sent_at"]?.string ?? booking?["captured_at"]?.string).flatMap(InboxPayloads.timestamp).map(TripTime.epoch)
        var candidates: [(item: ListItem, said: BookingSaid?)] = (booking?["plans"]?.array ?? []).compactMap { leg in
            guard let item = plans.first(where: { $0.id.uuidString.lowercased() == leg["plan"]?.string?.lowercased() }),
                  let data = try? JSONEncoder().encode(leg["said"] ?? .null),
                  let facts = try? JSONDecoder().decode(BookingFacts.self, from: data) else { return nil }
            // What this device was last shown, when that is newer than what the server holds.
            let newer = item.bookingSaid.map { ($0.sentAt ?? 0) > (saidAt ?? 0) } ?? false
            return (item, newer ? nil : BookingSaid(facts: facts, sentAt: saidAt))
        }
        if candidates.isEmpty {
            // Booked another way: the same reference.
            let refs = Set(details.facts.compactMap { BookingChange.key($0.facts.reference) })
            candidates = plans.filter { BookingChange.key($0.bookingRef).map(refs.contains) ?? false }.map { ($0, nil) }
        }

        let cancels = details.cancels || action.kind == "trip.cancel_plans"
        var requests: [BookingChangeRequest] = []
        var pairs: [InboxBooking.Pair] = []
        for candidate in candidates {
            let item = TripBookingEdits.checkIn(for: candidate.item, in: lists)
            guard let stop = item.list else { continue }
            var messages = details.facts.map { (plan: $0.plan?.lowercased(), facts: $0.facts) }
            // A cancellation may print no more than the booking it cancels.
            if messages.isEmpty, cancels, let said = candidate.said ?? item.bookingSaid { messages = [(nil, said.facts)] }
            for (index, message) in messages.enumerated() {
                var facts = message.facts
                if index == 0 { facts.cancelBy = facts.cancelBy ?? CancelBy(details.cancelBy)?.text }
                let request = BookingChangeRequest(rootID: stop.treeRootID, itemID: item.id, captured: facts, sentAt: details.sentAt,
                                                   said: candidate.said, cancels: cancels,
                                                   zoneAssumed: details.cancelByZoneAssumed, action: action.id)
                requests.append(request)
                pairs.append(InboxBooking.Pair(message: message.plan, plan: item.id.uuidString.lowercased(), input:
                    TripBookingEdits.input(item, captured: facts, sentAt: details.sentAt, said: candidate.said,
                                           cancels: cancels, zoneAssumed: details.cancelByZoneAssumed, in: lists)))
            }
        }
        let review = InboxBooking.review(adds: action.kind == "trip.add_plans", cancels: cancels, messages: Self.planIDs(action),
                                         pairs: pairs, answers: bookingAnswers().answers(for: action.id))
        return (review, review.next.map { requests[$0] })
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

    /// What the reading called the capture: its first subject's title, else the first proposal's, and how many more there
    /// are. It names a row before the file's own name does ("IMG_2752.PNG" says nothing). Android: `readTitle`, InboxSaving.kt.
    nonisolated static func readTitle(understanding: InboxJSON?, actions: [InboxActionRow]) -> String? {
        func clean(_ text: String?) -> String? {
            guard let text = text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
            return text
        }
        var titles = (understanding?["subjects"]?.array ?? []).compactMap { clean($0["title"]?.string) }
        if titles.isEmpty { titles = actions.compactMap { clean($0.payload["title"]?.string) } }
        guard let first = titles.first else { return nil }
        return titles.count == 1 ? first : "\(first) and \(titles.count - 1) more"
    }

    private func rebuild() {
        guard scope != "guest" else {
            rows = []
            unresolvedCount = 0
            publishWidgetSnapshot()
            return
        }
        let itself = Set((filingMemory.memory.itself ?? []).map(\.id))
        let live = Dictionary(grouping: actions.values.filter { $0.isLive && $0.accountScope == scope }.map { action in
            guard itself.contains(action.id), action.state == "applied" else { return action }
            var filed = action
            filed.policy = .string("auto")
            return filed
        }, by: \.importID)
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
                title: row.source?["title"]?.string ?? item?.title
                    ?? Self.readTitle(understanding: row.understanding, actions: live[row.id] ?? []) ?? item?.fileName,
                url: row.url ?? row.source?["url"]?.string, textPreview: row.textPreview,
                capturedAt: row.capturedAt, lastError: row.lastError, original: Self.keptOriginal(row.original),
                actions: live[row.id] ?? [], details: row.details, resolvedAt: row.resolvedAt)))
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
        let defaults = AppGroup.defaults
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
        var contract: Int?
        var universal: Bool?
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
        contract = cache.contract ?? 1
        heard(universal: cache.universal ?? false)
        serverUnresolved = cache.unresolved
        imports = Dictionary(cache.imports.map { ($0.id, $0) }, uniquingKeysWith: { _, new in new })
        for var row in cache.actions {
            row.accountScope = scope
            actions[row.id] = row
        }
    }

    private func saveCache() {
        guard scope != "guest" else { return }
        let cache = Cache(cursor: cursor, contract: contract, universal: universal, unresolved: serverUnresolved, imports: Array(imports.values), actions: Array(actions.values))
        guard let data = try? JSONEncoder().encode(cache) else { return }
        try? FileManager.default.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
        try? data.write(to: cacheURL(scope), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
