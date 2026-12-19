//
//  ServicesListAlerts.swift
//  Clearlist
//
//  Push alerts for shared lists. This device registers its APNs token with the
//  signed-in account, and what the user does on a shared list is gathered into
//  one alert per pause: ticks are reported once the user has stopped for a
//  while (sooner when the list is finished, or when they leave the app);
//  hand-offs and notes on someone's item after a short wait; "I'm at the
//  shop" at once. The server (list-notify) works out the counts and who
//  hears them, so each report is just "tell them".
//

import Foundation
#if canImport(UIKit)
import UIKit
import UserNotifications
#endif

/// The two kinds of shared-list alert a member can turn off.
struct ListAlertPrefs: Codable, Equatable {
    var itemsGiven: Bool
    var itemsCollected: Bool

    static let `default` = ListAlertPrefs(itemsGiven: true, itemsCollected: true)
}

/// What `ListAlerts` needs from the account and the server. Tests stand in for it;
/// the app uses `LiveListAlertsBackend`, which is the signed-in `SupabaseManager`.
@MainActor
protocol ListAlertsBackend {
    var isAuthenticated: Bool { get }
    var accountScope: String { get }
    func registerPushDevice(token: String, environment: String, key: String?) async throws
    func unregisterPushDevice(token: String) async throws
    func notifyList(listID: UUID, kind: String, itemIDs: [UUID]) async throws -> (status: Int, data: Data)
    func hasUnsentItems(in listID: UUID) -> Bool
}

/// The progress reporter's three limits (docs/widgets/DESIGN.md W28), apart so a test can read them.
enum ListProgressTiming {
    /// After the last local edit of a list.
    static let debounce: Duration = .seconds(3)
    /// The server answers one `progress` per list and actor every 5 s; the app never calls sooner.
    static let minimumGap: Duration = .seconds(5)
    /// A 429 is retried once, after `min(retryAfter, 10)` s.
    static let retryCap = 10
    /// While the list's own edits are still uploading the server can't count them: wait, at most this many times.
    static let uploadWaits = 4
}

@MainActor
struct LiveListAlertsBackend: ListAlertsBackend {
    nonisolated init() {}

    var isAuthenticated: Bool { SupabaseManager.shared.isAuthenticated }
    var accountScope: String { SupabaseManager.shared.accountScope }
    func registerPushDevice(token: String, environment: String, key: String?) async throws {
        try await SupabaseManager.shared.registerPushDevice(token: token, environment: environment, key: key)
    }
    func unregisterPushDevice(token: String) async throws {
        try await SupabaseManager.shared.unregisterPushDevice(token: token)
    }
    func notifyList(listID: UUID, kind: String, itemIDs: [UUID]) async throws -> (status: Int, data: Data) {
        try await SupabaseManager.shared.notifyList(listID: listID, kind: kind, itemIDs: itemIDs)
    }
    func hasUnsentItems(in listID: UUID) -> Bool { SharedListSyncEngine.shared.hasUnsentItems(in: listID) }
}

@MainActor
final class ListAlerts {

    static let shared = ListAlerts()

    enum Kind: String, Codable { case collected, given, noted, shopping }

    /// How long a pause in ticking means the user is done for now.
    static let collectedPause: Duration = .seconds(90)
    /// Sooner when the whole list is ticked: "…Everything's done".
    static let finishedPause: Duration = .seconds(5)
    static let givenPause: Duration = .seconds(20)
    /// While the list's own edits are still uploading, the server can't count them.
    static let uploadWait: Duration = .seconds(10)

    /// What's still to be reported, for one account. Saved, so a report cut
    /// short by the app closing goes out on the next launch.
    struct Pending: Codable, Equatable {
        var scope: String
        var collected: Set<UUID> = []
        var given: [UUID: Set<UUID>] = [:]
        var noted: [UUID: Set<UUID>] = [:]

        var isEmpty: Bool { collected.isEmpty && given.isEmpty && noted.isEmpty }
        var reports: [(listID: UUID, kind: Kind)] {
            collected.map { ($0, .collected) } + given.keys.map { ($0, .given) } + noted.keys.map { ($0, .noted) }
        }

        func items(_ kind: Kind, in listID: UUID) -> Set<UUID> {
            switch kind {
            case .given: return given[listID] ?? []
            case .noted: return noted[listID] ?? []
            case .collected, .shopping: return []
            }
        }

        mutating func remove(_ kind: Kind, items sent: Set<UUID>, in listID: UUID) {
            switch kind {
            case .collected: collected.remove(listID)
            case .given: given[listID] = (given[listID] ?? []).subtracting(sent).nilIfEmpty
            case .noted: noted[listID] = (noted[listID] ?? []).subtracting(sent).nilIfEmpty
            case .shopping: break
            }
        }
    }

    /// What a report's reply means for the batch.
    enum Outcome: Equatable {
        /// Sent, or nothing new: forget the batch.
        case done
        /// Too soon after the last one: try again then.
        case retry(after: Int)
        /// Never going to work (not a member, push not set up, bad request): forget it.
        case drop
        /// Offline or a server fault: keep it for the next time the app opens.
        case keep
    }

    static func outcome(status: Int, data: Data) -> Outcome {
        struct Wait: Decodable { let retryAfter: Int? }
        switch status {
        case 200..<300: return .done
        case 429:
            let seconds = (try? JSONDecoder().decode(Wait.self, from: data))?.retryAfter ?? 60
            return .retry(after: min(max(seconds, 1), 600) + 1)
        case 400, 401, 403, 404, 503: return .drop
        default: return .keep
        }
    }

    private let defaults: UserDefaults
    private let backend: ListAlertsBackend
    /// How a report waits out its window; tests pass a stand-in that returns at once.
    private let sleep: @Sendable (Duration) async -> Void
    private let pendingKey = "clearlist.listAlerts.pending"
    private let tokenKey = "clearlist.listAlerts.deviceToken"
    /// The token a sign-out left registered to the account it ended (forced or offline: S2-22, P1-L7).
    private let leftBehindKey = "clearlist.listAlerts.tokenLeftBehind"
    /// The token an unregister already removed from the server, so the sign-out that follows doesn't mark it again.
    private let unregisteredKey = "clearlist.listAlerts.unregisteredToken"
    /// Set when the token is new or changed: the next registration makes a new push key (PUSH_E2E.md section 4.1).
    private let rotateKeyKey = "clearlist.listAlerts.rotatePushKey"
    private let keyRing: PushKeyRing
    private var pending: Pending
    private var timers: [String: Task<Void, Never>] = [:]
    /// The progress reports waiting out their debounce, by list. Not persisted (W28).
    private var progressTimers: [UUID: Task<Void, Never>] = [:]
    /// When each list's last progress report went out, for the 5 s gap.
    private var lastProgress: [UUID: ContinuousClock.Instant] = [:]

    init(defaults: UserDefaults = .standard,
         backend: ListAlertsBackend = LiveListAlertsBackend(),
         keyRing: PushKeyRing = .live,
         sleep: @escaping @Sendable (Duration) async -> Void = { try? await Task.sleep(for: $0) }) {
        self.defaults = defaults
        self.backend = backend
        self.keyRing = keyRing
        self.sleep = sleep
        pending = defaults.data(forKey: pendingKey).flatMap { try? JSONDecoder().decode(Pending.self, from: $0) }
            ?? Pending(scope: "guest")
    }

    /// This device's APNs token, hex, once iOS has handed one over.
    var deviceToken: String? { defaults.string(forKey: tokenKey) }

    /// True while a sign-out may have left this device's token registered to the account that ended (diagnostics, tests).
    var tokenLeftBehind: Bool { defaults.string(forKey: leftBehindKey) != nil }

    /// Waiting reports (tests and diagnostics).
    var waiting: Pending { pending }

    // MARK: Device

    /// Registers this device for shared-list alerts. `prompting` asks for
    /// permission the first time (from a shared list); otherwise only an
    /// existing permission is used.
    func enable(prompting: Bool) async {
        // A sign-out that couldn't unregister (forced, or offline) re-keys the token as soon as someone is signed in.
        await resolveLeftBehindToken()
        #if canImport(UIKit)
        let center = UNUserNotificationCenter.current()
        var status = await center.notificationSettings().authorizationStatus
        if status == .notDetermined, prompting {
            _ = await NotificationService.shared.requestAuthorizationIfNeeded()
            status = await center.notificationSettings().authorizationStatus
        }
        guard [.authorized, .provisional, .ephemeral].contains(status) else { return }
        UIApplication.shared.registerForRemoteNotifications()
        #endif
    }

    /// From the app delegate: the token iOS issued (it can change; every launch re-sends it).
    func didRegister(deviceToken: Data) {
        let hex = Self.hex(deviceToken)
        if defaults.string(forKey: tokenKey) != hex { defaults.set(true, forKey: rotateKeyKey) }
        defaults.set(hex, forKey: tokenKey)
        Task { await uploadToken() }
    }

    static func hex(_ token: Data) -> String {
        token.map { String(format: "%02x", $0) }.joined()
    }

    /// Debug builds talk to APNs' sandbox; TestFlight and App Store builds to production.
    static var environment: String {
        #if DEBUG
        "sandbox"
        #else
        "production"
        #endif
    }

    func uploadToken() async {
        guard let token = deviceToken, backend.isAuthenticated else { return }
        // Every registration carries the key: one without it deletes the server's copy. A new key is saved before
        // it is sent, and stays current if the call fails.
        let key = keyRing.keyForRegistration(force: defaults.bool(forKey: rotateKeyKey), scope: backend.accountScope)
        defaults.removeObject(forKey: rotateKeyKey)
        do {
            try await backend.registerPushDevice(token: token, environment: Self.environment, key: key)
            // The server now keys the token to the signed-in account, wherever it was before.
            defaults.removeObject(forKey: leftBehindKey)
            defaults.removeObject(forKey: unregisteredKey)
        } catch {}
    }

    /// The session ended (a sign-out, forced or not). When the device was not unregistered first, the server still
    /// sends the old account's content-free pushes to it until another account signs in and takes the token. Remember
    /// that, and re-key the token at the next launch or sign-in (`resolveLeftBehindToken`).
    func sessionEnded() {
        keyRing.deleteAll()
        guard let token = deviceToken, defaults.string(forKey: unregisteredKey) != token else { return }
        defaults.set(token, forKey: leftBehindKey)
    }

    /// Re-keys a token a sign-out left behind to whoever is signed in now (registering moves it); does nothing
    /// signed out (nothing can be authorised), and keeps the note until a registration succeeds.
    func resolveLeftBehindToken() async {
        guard defaults.string(forKey: leftBehindKey) != nil, backend.isAuthenticated else { return }
        await uploadToken()
    }

    /// Before signing out: report what's waiting, then stop this device getting
    /// the account's alerts. Gives up after a few seconds (offline) so sign-out isn't held.
    func forgetDevice() async {
        guard backend.isAuthenticated else { keyRing.deleteAll(); return }
        let token = deviceToken
        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in
                await self.reportEverything()
                if let token {
                    do {
                        try await self.backend.unregisterPushDevice(token: token)
                        self.defaults.set(token, forKey: self.unregisteredKey)
                        self.defaults.removeObject(forKey: self.leftBehindKey)
                    } catch {}
                }
            }
            group.addTask { try? await Task.sleep(for: .seconds(5)) }
            await group.next()
            group.cancelAll()
        }
        // After the unregister: this device's push keys go with the session.
        keyRing.deleteAll()
        reset(scope: "guest")
    }

    // MARK: Batching

    /// The user ticked an item on a shared list.
    func itemCollected(in listID: UUID, listIsDone: Bool) {
        guard adopt() else { return }
        pending.collected.insert(listID)
        save()
        schedule(listID, .collected, after: listIsDone ? Self.finishedPause : Self.collectedPause)
    }

    /// The user gave an item to another member.
    func itemGiven(_ itemID: UUID, in listID: UUID) {
        guard adopt() else { return }
        pending.given[listID, default: []].insert(itemID)
        save()
        schedule(listID, .given, after: Self.givenPause)
    }

    /// The user wrote a note on an item that's someone else's.
    func itemNoted(_ itemID: UUID, in listID: UUID) {
        guard adopt() else { return }
        pending.noted[listID, default: []].insert(itemID)
        save()
        schedule(listID, .noted, after: Self.givenPause)
    }

    // MARK: Live Activity progress (W28)

    /// The user ticked, unticked, added, removed or crossed out an item on a shared list they can edit. After 3 s with
    /// no further edit to that list, the server is asked to send the shoppers' Live Activities the new counts
    /// (`list-notify` kind `progress`, no item ids). It isn't checked whether anyone has an activity: the server
    /// knows. Nothing is saved, and a failure is dropped, except that a 429 is retried once.
    func listChanged(listID: UUID) {
        guard backend.isAuthenticated else { return }
        scheduleProgress(listID, after: ListProgressTiming.debounce, uploadWaits: ListProgressTiming.uploadWaits)
    }

    private func scheduleProgress(_ listID: UUID, after delay: Duration, uploadWaits: Int) {
        progressTimers[listID]?.cancel()
        // Never within 5 s of the last report for this list.
        var delay = delay
        if let last = lastProgress[listID] {
            let floor = ListProgressTiming.minimumGap - last.duration(to: .now)
            if floor > delay { delay = floor }
        }
        progressTimers[listID] = Task { [weak self] in
            guard let sleep = self?.sleep else { return }
            await sleep(delay)
            guard !Task.isCancelled else { return }
            await self?.reportProgress(listID, uploadWaits: uploadWaits)
        }
    }

    private func reportProgress(_ listID: UUID, uploadWaits: Int) async {
        progressTimers[listID] = nil
        guard backend.isAuthenticated else { return }
        if uploadWaits > 0, backend.hasUnsentItems(in: listID) {
            scheduleProgress(listID, after: ListProgressTiming.debounce, uploadWaits: uploadWaits - 1)
            return
        }
        lastProgress[listID] = .now
        let reply = try? await backend.notifyList(listID: listID, kind: "progress", itemIDs: [])
        if let first = reply, first.status == 429 {
            struct Wait: Decodable { let retryAfter: Int? }
            let seconds = (try? JSONDecoder().decode(Wait.self, from: first.data))?.retryAfter ?? 5
            await sleep(.seconds(min(max(seconds, 1), ListProgressTiming.retryCap)))
            guard !Task.isCancelled, backend.isAuthenticated else { return }
            lastProgress[listID] = .now
            _ = try? await backend.notifyList(listID: listID, kind: "progress", itemIDs: [])
        }
        // Every other reply, and any network error, is dropped.
    }

    /// "I'm at the shop": tells the list's other members straight away.
    func tellShopping(in listID: UUID) async -> Outcome {
        guard backend.isAuthenticated else { return .drop }
        do {
            let reply = try await backend.notifyList(listID: listID, kind: Kind.shopping.rawValue, itemIDs: [])
            return Self.outcome(status: reply.status, data: reply.data)
        } catch {
            return .keep
        }
    }

    /// Leaving the app (or opening it with reports left over): report now.
    func reportNow() {
        guard !pending.isEmpty else { return }
        #if canImport(UIKit)
        let task = BackgroundTask(name: "Shared list alerts")
        Task {
            await reportEverything()
            task.end()
        }
        #else
        Task { await reportEverything() }
        #endif
    }

    private func reportEverything() async {
        for waiting in pending.reports { await report(waiting.listID, waiting.kind) }
    }

    /// Batches belong to the signed-in account; another account's are dropped.
    private func adopt() -> Bool {
        let manager = backend
        guard manager.isAuthenticated else { return false }
        if pending.scope != manager.accountScope { reset(scope: manager.accountScope) }
        return true
    }

    private func reset(scope: String) {
        timers.values.forEach { $0.cancel() }
        timers = [:]
        progressTimers.values.forEach { $0.cancel() }
        progressTimers = [:]
        pending = Pending(scope: scope)
        save()
    }

    private func schedule(_ listID: UUID, _ kind: Kind, after delay: Duration) {
        let key = "\(kind.rawValue):\(listID.uuidString)"
        timers[key]?.cancel()
        timers[key] = Task { [weak self] in
            guard let sleep = self?.sleep else { return }
            await sleep(delay)
            guard !Task.isCancelled else { return }
            await self?.report(listID, kind)
        }
    }

    private func report(_ listID: UUID, _ kind: Kind) async {
        timers["\(kind.rawValue):\(listID.uuidString)"]?.cancel()
        let manager = backend
        guard manager.isAuthenticated, pending.scope == manager.accountScope else { return }
        let itemIDs = Array(pending.items(kind, in: listID))
        guard kind == .collected ? pending.collected.contains(listID) : !itemIDs.isEmpty else { return }
        if backend.hasUnsentItems(in: listID) {
            schedule(listID, kind, after: Self.uploadWait)
            return
        }
        let outcome: Outcome
        do {
            let reply = try await manager.notifyList(listID: listID, kind: kind.rawValue, itemIDs: itemIDs)
            outcome = Self.outcome(status: reply.status, data: reply.data)
        } catch is CancellationError {
            return
        } catch {
            outcome = .keep
        }
        guard pending.scope == manager.accountScope else { return }
        switch outcome {
        case .done, .drop:
            pending.remove(kind, items: Set(itemIDs), in: listID)
            save()
        case .retry(let seconds):
            schedule(listID, kind, after: .seconds(seconds))
        case .keep:
            break
        }
    }

    private func save() {
        if let data = try? JSONEncoder().encode(pending) { defaults.set(data, forKey: pendingKey) }
    }
}

private extension Set {
    var nilIfEmpty: Self? { isEmpty ? nil : self }
}

#if canImport(UIKit)
/// Keeps the app running briefly after it leaves the screen, so a report can finish.
@MainActor
private final class BackgroundTask {
    private var id = UIBackgroundTaskIdentifier.invalid

    init(name: String) {
        id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}
#endif
