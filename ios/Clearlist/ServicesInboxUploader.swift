//
//  ServicesInboxUploader.swift
//  Clearlist
//
//  Sends the Smart Inbox outbox to `inbox-ingest` with a background `URLSession`
//  (`uploadTask(with:fromFile:)`), so a send survives the extension, the app and a
//  relaunch. Shared with the share extension (Foundation only).
//
//  Rules:
//  - An item stays `local_pending` ("Saved on Device") until a 2xx confirms it. Only then
//    does it become `received`, with the server's import id.
//  - 401: the item stays pending and the key is flagged for re-registration
//    (`InboxCaptureKeyFlag`); nothing is sent for that account until the flag is cleared.
//  - Retryable failures back off (30 s, doubling, up to 1 h); after 24 h the item becomes
//    `failed` so the user is asked. Non-retryable errors fail at once with the error code.
//  - Logs hold no bodies, names or URLs. Errors are codes.
//

import Foundation

// MARK: - Settings read by the extension and the app

/// "Smart filing" on or off. The S1-12 settings write it; the extension and the app read it.
/// Off (the default) leaves today's share flows exactly as they are.
nonisolated enum InboxSmartFiling {
    static let defaultsKey = "clearlist.inbox.smartFiling"

    static var isEnabled: Bool { isEnabled(in: UserDefaults(suiteName: AppGroup.identifier)) }

    static func isEnabled(in defaults: UserDefaults?) -> Bool { defaults?.bool(forKey: defaultsKey) ?? false }

    static func setEnabled(_ enabled: Bool, in defaults: UserDefaults? = UserDefaults(suiteName: AppGroup.identifier)) {
        defaults?.set(enabled, forKey: defaultsKey)
    }
}

/// Set when the server rejects the capture key (401). The app, on its next open, registers a new
/// key (S1-11), saves it in `InboxKeychain`, calls `clear(scope:)` and drains the outbox.
nonisolated struct InboxCaptureKeyFlag: @unchecked Sendable {
    static let defaultsKey = "clearlist.inbox.keyNeedsRegistration"
    let defaults: UserDefaults?

    init(defaults: UserDefaults? = UserDefaults(suiteName: AppGroup.identifier)) { self.defaults = defaults }

    private var scopes: [String] { defaults?.stringArray(forKey: Self.defaultsKey) ?? [] }

    func isFlagged(scope: String) -> Bool { scopes.contains(scope) }

    func set(scope: String) {
        guard !isFlagged(scope: scope) else { return }
        defaults?.set(scopes + [scope], forKey: Self.defaultsKey)
    }

    func clear(scope: String) { defaults?.set(scopes.filter { $0 != scope }, forKey: Self.defaultsKey) }
}

extension Notification.Name {
    /// Posted in the app process when a send came back 401. `userInfo["scope"]` names the account.
    static let inboxCaptureKeyRejected = Notification.Name("clearlist.inboxCaptureKeyRejected")
}

/// This device's id in the envelope (`device_id`): made once, kept in the App Group.
nonisolated enum InboxDeviceID {
    static let defaultsKey = "clearlist.inbox.deviceID"

    static func current(in defaults: UserDefaults? = UserDefaults(suiteName: AppGroup.identifier)) -> UUID {
        if let text = defaults?.string(forKey: defaultsKey), let id = UUID(uuidString: text) { return id }
        let id = UUID()
        defaults?.set(id.uuidString.lowercased(), forKey: defaultsKey)
        return id
    }
}

// MARK: - Backoff and the retry schedule

nonisolated enum InboxBackoff {
    static let base: TimeInterval = 30
    static let cap: TimeInterval = 3600
    /// After this long a still-failing item becomes `failed` so the app can ask.
    static let giveUpAfter: TimeInterval = 24 * 3600
    /// A task just started counts as in flight for this long, so another process doesn't send it too.
    static let inFlightGrace: TimeInterval = 300

    /// 30 s, 60 s, 120 s ... capped at an hour, for the nth failure (1 is the first).
    static func delay(afterFailures attempts: Int) -> TimeInterval {
        let exponent = Double(max(0, min(attempts - 1, 20)))
        return min(base * pow(2, exponent), cap)
    }
}

/// The earliest time each item may be sent again (retry backoff, `Retry-After`, or the in-flight grace),
/// kept in the App Group so the app and the extension agree.
nonisolated struct InboxRetrySchedule: @unchecked Sendable {
    static let defaultsKey = "clearlist.inbox.notBefore"
    let defaults: UserDefaults?

    init(defaults: UserDefaults? = UserDefaults(suiteName: AppGroup.identifier)) { self.defaults = defaults }

    private func load() -> [String: Double] { defaults?.dictionary(forKey: Self.defaultsKey) as? [String: Double] ?? [:] }

    func notBefore(_ id: UUID) -> Date? { load()[id.uuidString].map { Date(timeIntervalSince1970: $0) } }

    func set(_ date: Date, for ids: [UUID]) {
        var all = load()
        for id in ids { all[id.uuidString] = date.timeIntervalSince1970 }
        defaults?.set(all, forKey: Self.defaultsKey)
    }

    func clear(_ ids: [UUID]) {
        var all = load()
        for id in ids { all[id.uuidString] = nil }
        defaults?.set(all, forKey: Self.defaultsKey)
    }
}

// MARK: - The live inbox test

#if DEBUG
/// A debug build launched with both of these arguments talks only to the inbox test's own server on this Mac, signed in as one of its
/// made-up people (supabase/eval/live/README.md): `-clearlist.liveTestPort <port> -clearlist.liveTestPerson <uuid>`. The address is
/// always this machine's. A release build has none of this (supabase/tests/inbox-live.test.mjs).
nonisolated struct LiveInboxTest: Sendable {
    let server: String
    let person: String
    /// The test server's stand-in for a session token.
    var token: String { "live-test.\(person)" }

    static let launched = LiveInboxTest(arguments: ProcessInfo.processInfo.arguments)

    /// Nil without the arguments. One alone, or one that isn't right, stops the app: it must not go on to the real server.
    init?(arguments: [String]) {
        func value(_ name: String) -> String? {
            guard let at = arguments.firstIndex(of: name) else { return nil }
            return arguments.indices.contains(at + 1) ? arguments[at + 1] : ""
        }
        let port = value("-clearlist.liveTestPort"), person = value("-clearlist.liveTestPerson")
        if port == nil && person == nil { return nil }
        guard let port = port.flatMap(UInt16.init), port > 0, let person = person.flatMap(UUID.init(uuidString:)) else {
            fatalError("The live inbox test needs a port and a person")
        }
        server = "http://127.0.0.1:\(port)"
        self.person = person.uuidString.lowercased()
    }
}
#endif

// MARK: - Endpoint

nonisolated struct InboxEndpoint: Sendable {
    let url: URL
    /// The public Supabase anon key, the `apikey` header (the capture key is the credential).
    let anonKey: String

    #if DEBUG
    private static let project = LiveInboxTest.launched?.server ?? "https://awflqeelefizohkgcopn.supabase.co"
    #else
    private static let project = "https://awflqeelefizohkgcopn.supabase.co"
    #endif

    /// Mirrors `SupabaseManager.Config`; a test keeps the two equal. The extension can't import the app's manager.
    static let production = InboxEndpoint(
        url: URL(string: "\(project)/functions/v1/inbox-ingest")!,
        anonKey: "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M" // gitleaks:allow -- public Supabase anon key; authorization enforced by RLS
    )
}

// MARK: - Response mapping

/// What a response means for the items it carried. Pure, so tests cover every status.
nonisolated enum InboxUploadOutcome: Equatable, Sendable {
    /// 200 or 202. `imports` maps `item_id` to the server's import id where the body names one.
    case confirmed(imports: [UUID: UUID])
    /// 401: keep the items, flag the key.
    case unauthenticated
    /// Back off and send again. `after` is the server's `Retry-After`, if any.
    case retry(after: TimeInterval?, code: String)
    /// Never retry: the item fails with this code.
    case rejected(code: String)

    static func map(status: Int, body: Data?, retryAfter: String?) -> InboxUploadOutcome {
        let code = errorCode(in: body)
        switch status {
        case 200, 202:
            return .confirmed(imports: importIDs(in: body))
        case 401:
            return .unauthenticated
        case 403, 429:
            return .retry(after: retryAfter.flatMap(TimeInterval.init), code: code ?? (status == 429 ? "rate_limited" : "not_enabled"))
        case 408, 425, 500...599:
            return .retry(after: retryAfter.flatMap(TimeInterval.init), code: code ?? "unavailable")
        case 400, 409, 413, 415:
            return .rejected(code: code ?? (status == 413 ? "too_large" : status == 415 ? "unsupported_type" : "invalid_envelope"))
        default:
            return .retry(after: nil, code: code ?? "unavailable")
        }
    }

    /// The error body is `{"error": code, ...}`; only the code is used, never the message.
    private static func errorCode(in body: Data?) -> String? {
        guard let body, let object = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
              let code = object["error"] as? String, code.count <= 64,
              code.allSatisfy({ $0.isLowercase || $0 == "_" }) else { return nil }
        return code
    }

    /// Reads `{"imports":[{"item_id","import_id"}]}` (or `items`, or `id` for the import id). A body that
    /// doesn't parse still confirms the items: the 2xx is the confirmation, the id is a bonus.
    static func importIDs(in body: Data?) -> [UUID: UUID] {
        guard let body, let object = try? JSONSerialization.jsonObject(with: body) as? [String: Any] else { return [:] }
        let rows = (object["imports"] as? [[String: Any]]) ?? (object["items"] as? [[String: Any]]) ?? []
        var result: [UUID: UUID] = [:]
        for row in rows {
            guard let itemText = row["item_id"] as? String, let item = UUID(uuidString: itemText),
                  let importText = (row["import_id"] as? String) ?? (row["id"] as? String),
                  let importID = UUID(uuidString: importText) else { continue }
            result[item] = importID
        }
        return result
    }
}

// MARK: - Uploader

nonisolated struct InboxDrainReport: Equatable, Sendable {
    enum Skip: Equatable, Sendable { case noKey, needsRegistration, storageUnavailable }
    var started = 0
    var skipped: Skip?
    /// Items held back by backoff or because a send is in flight.
    var waiting = 0
    /// Items that could not be sent as they are and became `failed`.
    var rejected = 0
}

nonisolated final class InboxUploader: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    /// Set by the app's uploader only: reads held files (see `InboxOutbox.enqueueFile(holdForText:)`).
    nonisolated(unsafe) var prepareHeld: (@Sendable (InboxOutbox, String) async -> Void)?
    static let appSessionIdentifier = "com.mwbm.Clearlist.inbox.app"
    static let sessionIdentifierPrefix = "com.mwbm.Clearlist.inbox."

    /// Called (on the session's queue) when a send is rejected with 401; S1-11 re-registers the key here.
    /// The flag in `InboxCaptureKeyFlag` is set first and survives a relaunch, so a hook is optional.
    nonisolated(unsafe) static var onKeyRejected: (@Sendable (_ scope: String) -> Void)?

    /// Written into `URLSessionTask.taskDescription`, so a relaunched process knows what a task carried.
    private struct TaskInfo: Codable {
        let scope: String
        let items: [UUID]
        let body: String
    }

    let outbox: InboxOutbox
    private let keyProvider: @Sendable (String) -> InboxCaptureKey?
    private let endpoint: InboxEndpoint
    private let flag: InboxCaptureKeyFlag
    private let schedule: InboxRetrySchedule
    private let defaults: UserDefaults?
    private let clock: @Sendable () -> Date
    private let jitter: @Sendable () -> Double
    private var session: URLSession!

    private let lock = NSLock()
    private var received: [Int: Data] = [:]
    private var inFlight = 0
    private var idleWaiters: [CheckedContinuation<Void, Never>] = []
    private var finishHandler: (() -> Void)?

    private static let registryLock = NSLock()
    nonisolated(unsafe) private static var registry: [String: InboxUploader] = [:]

    /// `sessionConfiguration` is for tests (a stub `URLProtocol` on an ephemeral session). Production code
    /// uses `background(identifier:)`.
    init(outbox: InboxOutbox, endpoint: InboxEndpoint = .production, sessionConfiguration: URLSessionConfiguration,
         keyProvider: @escaping @Sendable (String) -> InboxCaptureKey?,
         defaults: UserDefaults? = UserDefaults(suiteName: AppGroup.identifier),
         clock: @escaping @Sendable () -> Date = { Date() }, jitter: @escaping @Sendable () -> Double = { Double.random(in: 0.85...1.15) }) {
        self.outbox = outbox
        self.endpoint = endpoint
        self.keyProvider = keyProvider
        self.defaults = defaults
        self.flag = InboxCaptureKeyFlag(defaults: defaults)
        self.schedule = InboxRetrySchedule(defaults: defaults)
        self.clock = clock
        self.jitter = jitter
        super.init()
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.name = "com.mwbm.Clearlist.inbox.uploader"
        session = URLSession(configuration: sessionConfiguration, delegate: self, delegateQueue: queue)
    }

    /// A background session for the App Group. The app passes `appSessionIdentifier`; the extension a new
    /// identifier each launch (`extensionIdentifier()`), because one process owns a background session.
    static func background(identifier: String, outbox: InboxOutbox? = InboxOutbox.appGroup()) -> InboxUploader? {
        guard let outbox else { return nil }
        let configuration = URLSessionConfiguration.background(withIdentifier: identifier)
        configuration.sharedContainerIdentifier = AppGroup.identifier
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.waitsForConnectivity = true
        configuration.allowsCellularAccess = true
        configuration.timeoutIntervalForResource = 24 * 3600
        let key = InboxKeychain()
        return InboxUploader(outbox: outbox, sessionConfiguration: configuration, keyProvider: { key.load(scope: $0) })
    }

    static func extensionIdentifier() -> String { sessionIdentifierPrefix + "share." + UUID().uuidString.lowercased() }

    /// The app's own uploader, made once per process. It reads held files (DV-03) before each drain; the extensions'
    /// uploaders (`background(identifier:)`) never do, so a held file waits for the app.
    static let app: InboxUploader? = {
        let uploader = background(identifier: appSessionIdentifier)
        uploader?.prepareHeld = { outbox, scope in await InboxSidecarBackfill.run(outbox: outbox, scope: scope) }
        return uploader
    }()

    // MARK: Drain

    /// Sends what is waiting for `scope`: builds each request body as a file, starts its upload and
    /// returns. Results arrive through the delegate, possibly in another process life.
    @discardableResult
    func drain(scope: String) async -> InboxDrainReport {
        var report = InboxDrainReport()
        guard let key = keyProvider(scope) else { report.skipped = .noKey; return report }
        guard !flag.isFlagged(scope: scope) else { report.skipped = .needsRegistration; return report }
        // The app reads the text of files the share extension held (DV-03) before anything is built. The extension's
        // own uploader has no such step, so a held file waits there for the app.
        await prepareHeld?(outbox, scope)
        let now = clock()
        let pending: [InboxOutboxItem]
        do { pending = try outbox.pendingUpload(scope: scope) } catch { report.skipped = .storageUnavailable; return report }
        let ready = pending.filter { (schedule.notBefore($0.id) ?? .distantPast) <= now }
        report.waiting = pending.count - ready.count
        guard !ready.isEmpty else { return report }
        sweepStaleBodies(now: now)
        let plans = InboxEnvelopeBuilder.plans(for: ready, outbox: outbox, deviceID: InboxDeviceID.current(in: defaults), now: now)
        for plan in plans {
            for rejection in plan.rejected {
                if (try? outbox.move(id: rejection.id, scope: scope, to: .failed, error: rejection.code)) != nil { report.rejected += 1 }
            }
            guard !plan.itemIDs.isEmpty else { continue }
            if start(plan, scope: scope, key: key, now: now) { report.started += 1 }
        }
        return report
    }

    private func start(_ plan: InboxRequestPlan, scope: String, key: InboxCaptureKey, now: Date) -> Bool {
        let directory = bodyDirectory
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let name = "\(Int(now.timeIntervalSince1970))-\(UUID().uuidString.lowercased()).body"
            let bodyURL = directory.appendingPathComponent(name)
            let boundary = InboxMultipart.newBoundary()
            try InboxMultipart.writeBody(envelope: plan.envelope.encoded(), files: plan.files, boundary: boundary, to: bodyURL)
            var request = URLRequest(url: endpoint.url)
            request.httpMethod = "POST"
            request.setValue(InboxMultipart.contentType(boundary: boundary), forHTTPHeaderField: "Content-Type")
            request.setValue(key.headerValue, forHTTPHeaderField: "X-ClearList-Capture")
            request.setValue(endpoint.anonKey, forHTTPHeaderField: "apikey")
            let task = session.uploadTask(with: request, fromFile: bodyURL)
            task.taskDescription = (try? JSONEncoder().encode(TaskInfo(scope: scope, items: plan.itemIDs, body: name)))
                .flatMap { String(data: $0, encoding: .utf8) }
            schedule.set(now.addingTimeInterval(InboxBackoff.inFlightGrace), for: plan.itemIDs)
            lock.lock(); inFlight += 1; lock.unlock()
            task.resume()
            return true
        } catch {
            // The body couldn't be written (disk full, a payload vanished): leave the items pending, back off.
            schedule.set(now.addingTimeInterval(InboxBackoff.delay(afterFailures: 1)), for: plan.itemIDs)
            return false
        }
    }

    private var bodyDirectory: URL { outbox.directory.appendingPathComponent("uploads", isDirectory: true) }

    /// Bodies are named `<epoch seconds>-<uuid>.body`; one older than two days belongs to a dead task.
    private func sweepStaleBodies(now: Date) {
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: bodyDirectory.path) else { return }
        for name in names {
            guard let seconds = name.split(separator: "-", maxSplits: 1).first.flatMap({ Double($0) }),
                  now.timeIntervalSince1970 - seconds > 2 * 86_400 else { continue }
            try? FileManager.default.removeItem(at: bodyDirectory.appendingPathComponent(name))
        }
    }

    // MARK: Cancel and retry

    /// Stops sending `itemIDs` and marks them `failed` ("cancelled"); the user can retry them. A request that
    /// also carried other items is cancelled whole, and those items are sent again on the next drain.
    func cancel(itemIDs: Set<UUID>, scope: String) async {
        for id in itemIDs {
            _ = try? outbox.move(id: id, scope: scope, to: .failed, error: "cancelled")
            schedule.clear([id])
        }
        let tasks = await session.allTasks
        for task in tasks {
            guard let info = Self.info(of: task), info.scope == scope, info.items.contains(where: itemIDs.contains) else { continue }
            task.cancel()
        }
    }

    /// Cancels every send of [scope] still in flight in this session and removes its body file (delete and forget, P1-L3):
    /// an upload that finished after the person deleted their data would create an import holding what they just
    /// deleted, and the body file would sit in the App Group until the two-day sweep. The items stay where they are; a
    /// caller that is removing them removes them. A send of an extension's own session is that extension's to end.
    func cancelAll(scope: String) async {
        let tasks = await session.allTasks
        for task in tasks {
            guard let info = Self.info(of: task), info.scope == scope else { continue }
            task.cancel()
            try? FileManager.default.removeItem(at: bodyDirectory.appendingPathComponent(info.body))
            schedule.clear(info.items)
        }
    }

    /// Puts a failed item back in the queue and clears its wait (the "Try Again" action).
    func retry(itemID: UUID, scope: String) throws {
        try outbox.move(id: itemID, scope: scope, to: .localPending)
        schedule.clear([itemID])
    }

    /// Resolves when no send started by this object is still waiting for its result. For tests.
    func waitUntilIdle() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            lock.lock()
            if inFlight == 0 { lock.unlock(); continuation.resume() } else { idleWaiters.append(continuation); lock.unlock() }
        }
    }

    func invalidate() { session.invalidateAndCancel() }

    // MARK: Background events

    /// `application(_:handleEventsForBackgroundURLSession:completionHandler:)`: recreates the session the system
    /// names (the app's own, or a share extension's) so its results are delivered, then runs `completion`
    /// when they have been handled. Returns false for an identifier that isn't an inbox session.
    @discardableResult
    static func handleBackgroundEvents(identifier: String, completion: @escaping () -> Void) -> Bool {
        guard identifier.hasPrefix(sessionIdentifierPrefix) else { return false }
        let uploader: InboxUploader?
        registryLock.lock()
        if identifier == appSessionIdentifier { uploader = app } else if let existing = registry[identifier] { uploader = existing } else {
            uploader = background(identifier: identifier)
            registry[identifier] = uploader
        }
        registryLock.unlock()
        guard let uploader else { return false }
        uploader.lock.lock()
        uploader.finishHandler = completion
        uploader.lock.unlock()
        return true
    }

    /// On every foreground: sends what is waiting, when smart filing is on and an account is active.
    static func drainOnForeground(scope: String?) {
        guard let scope, InboxSmartFiling.isEnabled, let uploader = app else { return }
        Task.detached { await uploader.drain(scope: scope) }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        lock.lock()
        let handler = finishHandler
        finishHandler = nil
        lock.unlock()
        guard let handler else { return }
        let call = UncheckedCompletion(run: handler)
        DispatchQueue.main.async { call.run() }
    }

    // MARK: Delegate

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.lock()
        var buffer = received[dataTask.taskIdentifier] ?? Data()
        // Responses are small JSON; anything bigger is not ours to hold.
        if buffer.count + data.count <= 256 * 1024 { buffer.append(data); received[dataTask.taskIdentifier] = buffer }
        lock.unlock()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let body = received.removeValue(forKey: task.taskIdentifier)
        lock.unlock()
        if let info = Self.info(of: task) {
            try? FileManager.default.removeItem(at: bodyDirectory.appendingPathComponent(info.body))
            finish(info: info, response: task.response as? HTTPURLResponse, body: body, error: error)
        }
        lock.lock()
        inFlight = max(0, inFlight - 1)
        let waiters = inFlight == 0 ? idleWaiters : []
        if inFlight == 0 { idleWaiters = [] }
        lock.unlock()
        waiters.forEach { $0.resume() }
    }

    private static func info(of task: URLSessionTask) -> TaskInfo? {
        task.taskDescription.flatMap { $0.data(using: .utf8) }.flatMap { try? JSONDecoder().decode(TaskInfo.self, from: $0) }
    }

    private func finish(info: TaskInfo, response: HTTPURLResponse?, body: Data?, error: Error?) {
        let now = clock()
        if let error {
            // Cancelled by `cancel`: those items already moved. Any group-mates simply go again.
            if (error as? URLError)?.code == .cancelled { schedule.clear(info.items); return }
            scheduleRetry(info, now: now, after: nil, code: "network")
            return
        }
        guard let response else { scheduleRetry(info, now: now, after: nil, code: "unavailable"); return }
        switch InboxUploadOutcome.map(status: response.statusCode, body: body, retryAfter: response.value(forHTTPHeaderField: "Retry-After")) {
        case .confirmed(let imports):
            for id in info.items {
                // A 2xx for an item the user cancelled meanwhile still counts: the server has it.
                _ = try? outbox.move(id: id, scope: info.scope, to: .received, importID: imports[id])
            }
            schedule.clear(info.items)
        case .unauthenticated:
            flag.set(scope: info.scope)
            schedule.clear(info.items)
            DispatchQueue.main.async {
                NotificationCenter.default.post(name: .inboxCaptureKeyRejected, object: nil, userInfo: ["scope": info.scope])
            }
            Self.onKeyRejected?(info.scope)
        case .retry(let after, let code):
            scheduleRetry(info, now: now, after: after, code: code)
        case .rejected(let code):
            for id in info.items { _ = try? outbox.move(id: id, scope: info.scope, to: .failed, error: code) }
            schedule.clear(info.items)
        }
    }

    /// Counts a failed attempt and sets the next time. Past 24 hours the item becomes `failed`.
    private func scheduleRetry(_ info: TaskInfo, now: Date, after: TimeInterval?, code: String) {
        for id in info.items {
            guard let item = try? outbox.item(id: id, scope: info.scope), item.status == .localPending else { continue }
            try? outbox.recordAttempt(id: id, scope: info.scope)
            if now.timeIntervalSince(item.createdAt) > InboxBackoff.giveUpAfter {
                _ = try? outbox.move(id: id, scope: info.scope, to: .failed, error: code)
                schedule.clear([id])
                continue
            }
            let wait = max(InboxBackoff.delay(afterFailures: item.attempts + 1) * jitter(), min(after ?? 0, InboxBackoff.cap))
            schedule.set(now.addingTimeInterval(wait), for: [id])
        }
    }
}

/// The system's completion block: called once, on the main queue.
private nonisolated struct UncheckedCompletion: @unchecked Sendable { let run: () -> Void }
