//
//  ServicesOutbox.swift
//  Clearlist
//
//  What the two server-row stores share (`SharedBills`, M7 §7.3; `SharedVotes`, M9c §A4.5): their files in the
//  `{"v":1,"scope":…}` envelope (`ScopedJSONFile`) and their outbox's send loop bookkeeping (`OutboxRunner`). Each
//  store keeps its own envelopes, ops, replies and rules; nothing here is written or sent of its own.
//

import Foundation

/// A store's file in the `{"v":1,"scope":"<account>",…}` envelope (an outbox, a list's cache, the dismissed payments):
/// written atomically and readable once the device has been unlocked after a restart, read back only as version 1 of
/// the account that wrote it. The caller builds the envelope (its bytes are the caller's) and keeps its own rule for a
/// signed-out ("guest") scope.
enum ScopedJSONFile {
    /// How every one of these files is written: atomically, and readable once the device has been unlocked after a
    /// restart (they hold other people's financial details; a background sync still reads them).
    static let writeOptions: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]

    /// Writes `object` to `url`, making its folder; nothing when it isn't JSON.
    static func write(_ object: [String: Any], to url: URL) {
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: writeOptions)
    }

    /// The object at `url` when it's version 1 of `scope`'s; nil when it's missing, unreadable, another version or
    /// another account's.
    static func read(_ url: URL, scope: String) -> [String: Any]? {
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope else { return nil }
        return object
    }
}

/// A store's outbox runs (`flush`): one at a time, the store's `run` sending until the outbox is done or can't go on.
/// Network trouble backs off (1, 2, 4, 8, 16, 30 s, then 30 s) to a run of its own; the store's other work is launched
/// here too, so `suspend` stops all of it and the tests' `settle` waits for it.
@MainActor
final class OutboxRunner {
    /// The store's send loop, set once the store exists. It calls `resetBackoff()` after an answer and `backOff()`
    /// after network trouble.
    var run: @MainActor () async -> Void = {}

    private let supabase: SupabaseManager
    /// Waits a number of seconds and answers whether to go on (false once cancelled).
    private let sleep: (Double) async -> Bool
    private var flushTask: Task<Void, Never>?
    private var retryTask: Task<Void, Never>?
    private var failures = 0
    private var tasks: [UUID: Task<Void, Never>] = [:]

    init(supabase: SupabaseManager, sleep: @escaping (Double) async -> Bool) {
        self.supabase = supabase
        self.sleep = sleep
    }

    /// A run of `run`, or the one under way.
    func flush() async {
        if let flushTask { return await flushTask.value }
        // The run clears itself before it ends, so whoever awaits it next can start another.
        let task = Task { [weak self] in
            await self?.run()
            self?.flushTask = nil
        }
        flushTask = task
        await task.value
    }

    /// A timer's flush: after the run that set it (which may still be ending), a run of its own.
    private func flushAfterCurrent() async {
        if let flushTask { await flushTask.value }
        await flush()
    }

    /// The server answered: the next trouble backs off from the first delay again.
    func resetBackoff() { failures = 0 }

    /// Network trouble: a run of its own after the next delay.
    func backOff() {
        failures += 1
        let delays: [Double] = [1, 2, 4, 8, 16, 30]
        retry(after: delays[min(max(failures - 1, 0), delays.count - 1)])
    }

    /// A run of its own after `delay` seconds, in place of any retry waiting.
    func retry(after delay: Double) {
        retryTask?.cancel()
        retryTask = Task { [weak self] in
            guard let self, await self.sleep(delay), !Task.isCancelled else { return }
            self.retryTask = nil
            await self.flushAfterCurrent()
        }
    }

    /// One REST request, refreshing the session once on a 401.
    func request(_ path: String, method: String, body: Any? = nil, prefer: String? = nil) async throws -> (status: Int, data: Data) {
        let reply = try await supabase.billRequest(path: path, method: method, body: body, prefer: prefer)
        guard reply.status == 401 else { return reply }
        _ = try await supabase.refreshSession()
        return try await supabase.billRequest(path: path, method: method, body: body, prefer: prefer)
    }

    /// Runs `work` for the store: `suspend` cancels it and `settle` waits for it.
    func launch(_ work: @escaping @MainActor () async -> Void) {
        let id = UUID()
        tasks[id] = Task { [weak self] in
            await work()
            self?.tasks[id] = nil
        }
    }

    /// Stops sending: the waiting retry, the run under way and the launched work are cancelled.
    func suspend() {
        retryTask?.cancel(); retryTask = nil
        flushTask?.cancel()
        for task in tasks.values { task.cancel() }
        tasks = [:]
    }

    /// `suspend`, and the next account's outbox starts afresh: no run held, no backoff.
    func reset() {
        suspend()
        flushTask = nil
        failures = 0
    }

    /// Waits until every launched task and the run have finished, then, with `retries`, a waiting retry, and then the
    /// task `other` gives (tests).
    func settle(retries: Bool = false, other: () -> Task<Void, Never>? = { nil }) async {
        for _ in 0..<1_000 {
            if let task = tasks.values.first {
                await task.value
            } else if let flushTask {
                await flushTask.value
            } else if retries, let retryTask {
                await retryTask.value
                // A retry the sleep called off ends without clearing itself.
                if self.retryTask == retryTask { self.retryTask = nil }
            } else if let task = other() {
                await task.value
            } else {
                return
            }
        }
    }
}
