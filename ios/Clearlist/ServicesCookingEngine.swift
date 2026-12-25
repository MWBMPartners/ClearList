//
//  ServicesCookingEngine.swift
//  Clearlist
//
//  The one cooking session on this device (ClearList V2; docs/clearlist-v2/ARCHITECTURE.md A6): the screens, the intents
//  and the notifications all go through it. Alone, it never leaves the phone. Together, it sends taps with
//  `clearlist_cook_sync` (android/docs/API_CONTRACT.md §16.6) and keeps what couldn't be sent. What it holds is written
//  to disk at every change, so a session survives the app being closed.
//

import Foundation
import Observation
import UserNotifications

// MARK: - Where it is kept

/// One file per account, so one account never opens another's session.
nonisolated struct CookingStore: Sendable {
    let directory: URL

    static var standard: CookingStore {
        CookingStore(directory: URL.applicationSupportDirectory.appending(path: "Cooking", directoryHint: .isDirectory))
    }

    private func file(_ scope: String) -> URL {
        let name = String(scope.map { $0.isLetter || $0.isNumber || $0 == "-" ? $0 : "_" })
        return directory.appending(path: name + ".json")
    }

    func load(_ scope: String) -> CookSessionState? {
        guard let data = try? Data(contentsOf: file(scope)) else { return nil }
        return try? JSONDecoder().decode(CookSessionState.self, from: data)
    }

    func save(_ state: CookSessionState, scope: String) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(state) else { return }
        // Readable after the first unlock: a Siri request or a relaunch can come while the phone is locked.
        try? data.write(to: file(scope), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func delete(_ scope: String) { try? FileManager.default.removeItem(at: file(scope)) }

    /// Signing out, or deleting the account, takes its session with it: only this account's and the guest's are kept.
    func deleteAll(except scopes: [String]) {
        let keep = Set(scopes.map { file($0).lastPathComponent })
        for url in (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        where !keep.contains(url.lastPathComponent) {
            try? FileManager.default.removeItem(at: url)
        }
    }
}

// MARK: - The server

@MainActor
protocol CookingTransport {
    func start(project: UUID, plan: String, cooks: [String]) async throws(CookRefusal) -> CookReply
    /// `session` nil: the project's live one, with no taps.
    func sync(project: UUID, session: String?, after: Int, events: [[String: Any]]) async throws(CookRefusal) -> CookReply
    func end(project: UUID, session: String) async throws(CookRefusal)
}

struct SupabaseCookingTransport: CookingTransport {
    static let startPath = "/rest/v1/rpc/clearlist_cook_start"
    static let syncPath = "/rest/v1/rpc/clearlist_cook_sync"
    static let endPath = "/rest/v1/rpc/clearlist_cook_end"

    static func startBody(project: UUID, plan: String, cooks: [String]) -> [String: Any] {
        ["p_project": project.uuidString.lowercased(), "p_plan": plan, "p_cooks": cooks]
    }

    static func syncBody(project: UUID, session: String?, after: Int, events: [[String: Any]]) -> [String: Any] {
        ["p_project": project.uuidString.lowercased(), "p_session": session as Any? ?? NSNull(), "p_after": after,
         "p_events": events]
    }

    static func endBody(project: UUID, session: String) -> [String: Any] {
        ["p_project": project.uuidString.lowercased(), "p_session": session]
    }

    private func call(_ path: String, _ body: [String: Any]) async throws(CookRefusal) -> Data {
        let reply: (status: Int, data: Data)
        do {
            reply = try await SupabaseManager.shared.billRequest(path: path, method: "POST", body: body)
        } catch {
            throw .offline
        }
        guard (200..<300).contains(reply.status) else { throw CookRefusal.from(status: reply.status, data: reply.data) }
        return reply.data
    }

    private func session(_ data: Data) throws(CookRefusal) -> CookReply {
        guard let reply = CookReply.decode(data) else { throw .offline }
        return reply
    }

    func start(project: UUID, plan: String, cooks: [String]) async throws(CookRefusal) -> CookReply {
        try session(await call(Self.startPath, Self.startBody(project: project, plan: plan, cooks: cooks)))
    }

    func sync(project: UUID, session id: String?, after: Int, events: [[String: Any]]) async throws(CookRefusal) -> CookReply {
        try session(await call(Self.syncPath, Self.syncBody(project: project, session: id, after: after, events: events)))
    }

    func end(project: UUID, session: String) async throws(CookRefusal) {
        _ = try await call(Self.endPath, Self.endBody(project: project, session: session))
    }
}

// MARK: - The device

nonisolated enum DeviceCookClock {
    static func read() -> CookClock {
        CookClock(wall: Int64(Date().timeIntervalSince1970),
                  mono: Int64(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) / 1_000_000_000), boot: boot)
    }

    private static let boot: String = {
        var size = 0
        guard sysctlbyname("kern.bootsessionuuid", nil, &size, nil, 0) == 0, size > 0 else { return "" }
        var bytes = [UInt8](repeating: 0, count: size)
        guard sysctlbyname("kern.bootsessionuuid", &bytes, &size, nil, 0) == 0 else { return "" }
        return String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
    }()
}

// MARK: - The engine

@MainActor
@Observable
final class CookingEngine {
    static let shared: CookingEngine = {
        let engine = CookingEngine(
            store: .standard, clock: DeviceCookClock.read, notifications: UNUserNotificationCenter.current(),
            authorize: { await NotificationService.shared.requestAuthorizationIfNeeded() },
            transport: SupabaseCookingTransport(), account: { SupabaseManager.shared.accountScope })
        engine.changed = { CookingSurface.shared.publish($0, now: $1) }
        return engine
    }()

    /// The id of the person cooking alone.
    static let alone = "me"
    /// Set by a timer's notification and by Start Cooking: the app opens cooking.
    nonisolated static let openKey = "clearlist.cooking.open"
    /// A timer's alert: its step, and the category that gives it "Done" and "Next Step".
    nonisolated static let stepKey = "clearlist.cooking.step"
    nonisolated static let alertCategory = "clearlist.cooking.timer"
    nonisolated static let doneAction = "clearlist.cooking.done"
    nonisolated static let nextAction = "clearlist.cooking.next"

    private(set) var state: CookSessionState?
    /// The last sync got no answer.
    private(set) var isOffline = false
    /// Why cooking stopped, or what was refused; the screen shows it until dismissed.
    var notice: String?

    /// Told of every change to the session, for what shows it away from this screen.
    @ObservationIgnored var changed: ((CookSessionState?, Int64) -> Void)?

    @ObservationIgnored private let store: CookingStore
    @ObservationIgnored private let clock: () -> CookClock
    @ObservationIgnored private let notifications: any NotificationScheduling
    @ObservationIgnored private let authorize: () async -> Bool
    @ObservationIgnored private var transport: any CookingTransport
    @ObservationIgnored private let account: () -> String
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var syncing: Task<Void, Never>?
    @ObservationIgnored private var syncAgain = false

    init(store: CookingStore, clock: @escaping () -> CookClock, notifications: any NotificationScheduling,
         authorize: @escaping () async -> Bool, transport: any CookingTransport, account: @escaping () -> String) {
        self.store = store
        self.clock = clock
        self.notifications = notifications
        self.authorize = authorize
        self.transport = transport
        self.account = account
    }

    #if DEBUG
    /// The UI tests' pretend server.
    func use(_ transport: any CookingTransport) { self.transport = transport }
    #endif

    /// The session's time now.
    var now: Int64 {
        let read = clock()
        return state?.anchor.now(read) ?? read.wall
    }

    var wall: Int64 { clock().wall }

    // MARK: Loading

    /// Reads what was kept for this account, and arms its timers again. At launch, on the foreground and before anything
    /// else reads `state`.
    func restore() {
        let current = account()
        if scope != current {
            if state != nil { cancelAlerts(state) }
            state = nil
            notice = nil
            isOffline = false
            scope = current
            store.deleteAll(except: [current, "guest"])
        }
        if state == nil { state = store.load(current) }
        if let state, state.isExpired(now: now) {
            stop(nil)
        } else {
            arm()
        }
    }

    /// ClearList V2 was turned off: no alert for a screen that can't be opened. The session waits on disk.
    func turnedOff() {
        cancelAlerts(state)
        state = nil
        notice = nil
        changed?(nil, wall)
    }

    /// Removes alerts no session wants any more, such as one whose file is gone.
    func sweepAlerts() async {
        let wanted = Set(CookAlert.wanted(state, now: now).map(\.id))
        let orphans = await notifications.pendingNotificationRequests().map(\.identifier)
            .filter { $0.hasPrefix(CookAlert.prefix) && !wanted.contains($0) }
        notifications.removePendingNotificationRequests(withIdentifiers: orphans)
    }

    private var currentScope: String {
        if let scope { return scope }
        let current = account()
        scope = current
        return current
    }

    private func save() {
        if let state { store.save(state, scope: currentScope) }
        arm()
    }

    // MARK: Starting

    /// Cooking on this device only. `payload.serveAt` is the serving time.
    func startAlone(_ payload: CookPayload) {
        cancelAlerts(state)
        let read = clock()
        notice = nil
        isOffline = false
        state = CookSessionState(payload: payload, startedAt: read.wall, cooks: [Self.alone], me: Self.alone,
                                 anchor: CookAnchor(time: read.wall, clock: read))
        save()
    }

    /// Starts on a shared project, or joins what is already running there.
    func startTogether(_ payload: CookPayload, project: UUID, me: String, cooks: [String], names: [String: String])
        async throws(CookRefusal) {
        guard payload.isComplete, let plan = payload.encoded() else { throw .invalid }
        let reply = try await transport.start(project: project, plan: plan, cooks: cooks)
        guard adopt(reply, project: project, me: me, names: names, canTap: true) else { throw .offline }
    }

    /// The project's running session, if there is one.
    func join(project: UUID, me: String, names: [String: String], canTap: Bool) async throws(CookRefusal) -> Bool {
        let reply = try await transport.sync(project: project, session: nil, after: 0, events: [])
        return adopt(reply, project: project, me: me, names: names, canTap: canTap)
    }

    private func adopt(_ reply: CookReply, project: UUID, me: String, names: [String: String], canTap: Bool) -> Bool {
        guard let session = reply.sessionId, reply.endedAt == nil, let text = reply.plan,
              let payload = CookPayload.decode(text), let startedAt = reply.startedAt else { return false }
        cancelAlerts(state)
        let events = reply.events ?? []
        notice = nil
        isOffline = false
        state = CookSessionState(payload: payload, startedAt: startedAt, cooks: reply.cookIDs, me: me.lowercased(),
                                 names: names, offProject: offProject(reply), projectID: project,
                                 sessionID: session.lowercased(), canTap: canTap, events: events,
                                 lastSeq: events.map(\.seq).max() ?? 0,
                                 anchor: CookAnchor(time: reply.now, clock: clock()), expiresAt: reply.expiresAt)
        save()
        return true
    }

    private func offProject(_ reply: CookReply) -> Set<String> {
        Set((reply.cooks ?? []).filter { !$0.onProject }.compactMap { $0.id?.lowercased() })
    }

    /// The project's names and this person's role, as the screen reads them from the list.
    func update(names: [String: String], canTap: Bool) {
        guard var state, state.isShared else { return }
        let merged = state.names.merging(names) { _, new in new }
        guard merged != state.names || canTap != state.canTap else { return }
        state.names = merged
        state.canTap = canTap
        if !canTap, !state.queue.isEmpty {
            state.queue = []
            notice = CookingText.viewerNow
        }
        self.state = state
        save()
    }

    // MARK: Controls

    /// Pause, resume or done from a button, an alert or Siri: the step `CookControl` picks, tapped. Nil when there is
    /// nothing it would change.
    func control(_ action: CookControl.Action, step named: String? = nil) async -> String? {
        guard let state, state.canTap else { return nil }
        let live = state.live(plan: state.plan, now: now)
        guard let step = CookControl.step(action, statuses: live.steps.map { ($0.id, $0.status) },
                                          focus: state.focus(live: live, picked: nil), named: named) else { return nil }
        await tap(action.kind, step: step)
        return step
    }

    // MARK: Tapping

    /// One tap. Nothing happens when it wouldn't change the step, so a double tap counts once.
    func tap(_ kind: CookPlan.EventKind, step: String) async {
        guard var state, state.canTap else { return }
        let now = self.now
        guard let status = state.live(plan: state.plan, now: now).steps.first(where: { $0.id == step })?.status,
              CookSessionState.allows(kind, status) else { return }
        let id = UUID().uuidString.lowercased()
        let at = state.stamp(step: step, now: now)
        if state.isShared {
            state.queue.append(CookQueuedTap(id: id, kind: kind.wire, step: step, at: at, clock: clock(), seen: state.lastSeq))
        } else {
            state.events.append(CookEvent(id: id, kind: kind.wire, step: step, at: at, by: state.me))
        }
        self.state = state
        save()
        let sending = state.isShared ? Task { await sync() } : nil
        // Asked the first time a timer starts, never before.
        if (kind == .started || kind == .resumed) && state.isTimed(step) {
            if await authorize() { arm() }
        }
        await sending?.value
    }

    /// Alone only: a shared plan's serving time is set for everyone when it starts.
    func setServingTime(_ time: Int64) {
        guard var state, !state.isShared else { return }
        state.payload.serveAt = time
        self.state = state
        save()
    }

    /// Alone only: how long a step's timer is, or a timer for a step without one.
    func setTimer(_ step: String, minutes: Int) {
        guard var state, !state.isShared, let index = state.payload.steps.firstIndex(where: { $0.id == step }) else { return }
        state.payload.steps[index].minutes = min(max(1, minutes), CookPlan.maxMinutes)
        self.state = state
        save()
    }

    /// Alone only: a step's timer from its beginning again, `minutes` long: once it has run out, or for another time the
    /// step gives.
    func restart(_ step: String, minutes: Int) async {
        guard state?.isShared == false else { return }
        state?.events.removeAll { $0.step == step }
        setTimer(step, minutes: minutes)
        await tap(.started, step: step)
    }

    /// Alone only: the step on screen.
    func show(_ step: String) {
        guard let state, !state.isShared, state.shown != step else { return }
        self.state?.shown = step
        save()
    }

    // MARK: Syncing

    /// Sends what is queued and reads what others did. One at a time; a call made meanwhile runs again after.
    func sync() async {
        if let syncing {
            syncAgain = true
            await syncing.value
            return
        }
        let task = Task {
            repeat {
                syncAgain = false
                await syncOnce()
            } while syncAgain
            syncing = nil
        }
        syncing = task
        await task.value
    }

    private func syncOnce() async {
        guard let sent = state, let project = sent.projectID, let session = sent.sessionID, account() == currentScope
        else { return }
        let batch = sent.canTap ? Array(sent.queue.prefix(100)) : []
        let read = clock()
        let events: [[String: Any]] = batch.map { tap in
            ["id": tap.id, "kind": tap.kind, "step": tap.step, "ago": max(0, read.seconds(since: tap.clock)),
             "seen": tap.seen]
        }
        do throws(CookRefusal) {
            let reply = try await transport.sync(project: project, session: session, after: sent.lastSeq, events: events)
            // Ended or replaced while we waited.
            guard var state, state.sessionID == session else { return }
            guard reply.sessionId != nil, reply.endedAt == nil else { return stop(CookingText.ended) }
            let answered = Set(batch.map(\.id))
            state.queue.removeAll { answered.contains($0.id) }
            var held = Set(state.events.map(\.id))
            state.events += (reply.events ?? []).filter { held.insert($0.id).inserted }
            state.events.sort { $0.seq < $1.seq }
            state.lastSeq = state.events.map(\.seq).max() ?? 0
            state.offProject = offProject(reply)
            state.anchor = CookAnchor(time: reply.now, clock: clock())
            state.expiresAt = reply.expiresAt ?? state.expiresAt
            self.state = state
            isOffline = false
            if !state.queue.isEmpty && state.canTap { syncAgain = true }
            save()
        } catch {
            refused(error, session: session, batch: batch)
        }
    }

    private func refused(_ refusal: CookRefusal, session: String, batch: [CookQueuedTap]) {
        guard var state, state.sessionID == session else { return }
        switch refusal {
        case .forbidden:
            stop(CookingText.removed)
            return
        case .readOnly:
            state.queue = []
            state.canTap = false
            notice = refusal.message
            // Once more, to read without them. Never again for a refused read, which would loop.
            if !batch.isEmpty { syncAgain = true }
        case .tooMany, .invalid, .notAProject, .notACook:
            // These taps can never be stored: kept, they would block every later one.
            let dropped = Set(batch.map(\.id))
            state.queue.removeAll { dropped.contains($0.id) }
            notice = "Some taps couldn't be saved."
        case .offline, .unavailable:
            isOffline = true
            return
        }
        self.state = state
        save()
    }

    // MARK: Ending

    /// Ends the session: for everyone when it is shared and this person can edit. Returns false when the server
    /// couldn't be told, and nothing changed.
    @discardableResult
    func end() async -> Bool {
        guard let state else { return true }
        if state.canTap, let project = state.projectID, let session = state.sessionID {
            do throws(CookRefusal) {
                try await transport.end(project: project, session: session)
            } catch {
                guard error == .forbidden else {
                    notice = "Couldn't end it for everyone. Check your connection and try again."
                    return false
                }
            }
        }
        stop(nil)
        return true
    }

    /// Stops on this phone only.
    func leave() { stop(nil) }

    private func stop(_ message: String?) {
        cancelAlerts(state)
        state = nil
        isOffline = false
        store.delete(currentScope)
        notice = message
        changed?(nil, wall)
    }

    // MARK: Alerts

    private func cancelAlerts(_ old: CookSessionState?) {
        guard let old else { return }
        notifications.removePendingNotificationRequests(withIdentifiers: old.payload.steps.map { CookAlert.prefix + $0.id })
    }

    /// Makes the pending alerts match the running timers.
    private func arm() {
        cancelAlerts(state)
        changed?(state, now)
        for alert in CookAlert.wanted(state, now: now) {
            let content = UNMutableNotificationContent()
            content.title = alert.title
            content.body = alert.body
            content.sound = .default
            content.userInfo = [Self.openKey: true, Self.stepKey: String(alert.id.dropFirst(CookAlert.prefix.count))]
            content.categoryIdentifier = Self.alertCategory
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: TimeInterval(max(1, alert.seconds)), repeats: false)
            notifications.schedule(UNNotificationRequest(identifier: alert.id, content: content, trigger: trigger))
        }
    }
}
