//
//  ServicesFxRates.swift
//  Clearlist
//
//  The ECB's daily reference rates for converted figures (holiday plan M8,
//  docs/plans/designs/M8-balances.md §4.4; API_CONTRACT §3.17). `POST /functions/v1/fx` with `{}` answers
//  the rates as decimal strings and how long they stay fresh (`expiresIn`); the reply is cached on disk until
//  then (Library/Caches/fx-rates.json: public data, so not account-scoped and kept on sign-out). Failures back
//  off: 503 its `retryAfter` (60 s–6 h), 429 its `retryAfter` (60 s–1 day), anything else 5 minutes, as
//  `WeatherReplies`. Asked only when a Balances or Settle Up screen shows a currency other than home: never
//  prefetched (plan §9). Android: `core/data` `FxRates.kt`, the same rules.
//

import Foundation
import Observation

/// The disk cache: `{"v":1,"date","rates":{code: "decimal"},"fetchedAt":<epoch s>,"expiresAt":<epoch s>,"stale"}`.
nonisolated struct FxCacheEntry: Equatable, Sendable {
    var date: String
    /// The reply's own strings, as sent.
    var rates: [String: String]
    var fetchedAt: Int
    var expiresAt: Int
    /// The server served its last good rates (the upstream was down): they still show their own date.
    var stale: Bool

    var table: FxTable? { FxTable.parse(date: date, rates: rates) }

    var json: [String: Any] {
        ["v": 1, "date": date, "rates": rates, "fetchedAt": fetchedAt, "expiresAt": expiresAt, "stale": stale]
    }

    init(date: String, rates: [String: String], fetchedAt: Int, expiresAt: Int, stale: Bool) {
        self.date = date
        self.rates = rates
        self.fetchedAt = fetchedAt
        self.expiresAt = expiresAt
        self.stale = stale
    }

    /// A cache file's entry, or nil when it isn't one (another version, no usable table).
    init?(json data: Data) {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], BillWire.int64(object["v"]) == 1,
              let date = object["date"] as? String, let rates = (object["rates"] as? [String: Any])?.compactMapValues({ $0 as? String }),
              let fetchedAt = BillWire.int64(object["fetchedAt"]), let expiresAt = BillWire.int64(object["expiresAt"]) else { return nil }
        self.init(date: date, rates: rates, fetchedAt: Int(clamping: fetchedAt), expiresAt: Int(clamping: expiresAt),
                  stale: object["stale"] as? Bool ?? false)
        guard table != nil else { return nil }
    }
}

/// How one `fx` request ended.
nonisolated enum FxOutcome: Equatable, Sendable {
    /// Rates, to keep until `expiresAt`.
    case rates(FxCacheEntry)
    /// 503 `fx_unavailable` (no cached rates and the upstream down): don't ask for this long.
    case unavailable(TimeInterval)
    /// 429 `rate_limited`: the account's limit; wait this long.
    case retryAfter(TimeInterval)
    /// Anything else (a bad reply, 4xx, 5xx, no answer): ask again in `FxReplies.failureBackoff`.
    case failed
}

/// The `fx` function's replies read (status and body).
enum FxReplies {
    /// A 503's `retryAfter`, honoured within 60 s…6 h (6 h when it's missing), as `WeatherReplies`.
    static let unavailableRange: ClosedRange<TimeInterval> = 60...21_600
    static let unavailableDefault: TimeInterval = 21_600
    /// A 429's `retryAfter`: at least a minute, at most a day.
    static let rateLimitRange: ClosedRange<TimeInterval> = 60...86_400
    /// Any other failure.
    static let failureBackoff: TimeInterval = 300
    /// How long rates are kept: fresh ones 300 s…1 day, stale ones 60…900 s (the server's clamps).
    static let freshRange = 300...86_400
    static let staleRange = 60...900

    static func outcome(status: Int, data: Data, now: Date) -> FxOutcome {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        func seconds(_ range: ClosedRange<TimeInterval>, default fallback: TimeInterval) -> TimeInterval {
            let value = (object?["retryAfter"] as? NSNumber)?.doubleValue ?? fallback
            return min(max(value.isFinite ? value : fallback, range.lowerBound), range.upperBound)
        }
        switch status {
        case 200:
            guard let object, let date = object["date"] as? String,
                  let rates = (object["rates"] as? [String: Any])?.compactMapValues({ $0 as? String }) else { return .failed }
            let stale = object["stale"] as? Bool ?? false
            let range = stale ? staleRange : freshRange
            let expiresIn = min(max(BillWire.int64(object["expiresIn"]).map { Int(clamping: $0) } ?? range.lowerBound, range.lowerBound),
                                range.upperBound)
            let time = Int(now.timeIntervalSince1970)
            let fetchedAt = SupabaseTimestamp.parse(object["fetchedAt"] as? String).map { Int($0.timeIntervalSince1970) } ?? time
            let entry = FxCacheEntry(date: date, rates: rates, fetchedAt: fetchedAt, expiresAt: time + expiresIn, stale: stale)
            return entry.table == nil ? .failed : .rates(entry)
        case 503: return .unavailable(seconds(unavailableRange, default: unavailableDefault))
        case 429: return .retryAfter(seconds(rateLimitRange, default: rateLimitRange.lowerBound))
        default: return .failed
        }
    }
}

@MainActor @Observable
final class FxRates {
    static let shared = FxRates()

    /// The latest rates: from this session's reply, else the disk cache (also while signed out).
    private(set) var table: FxTable?
    /// They're the server's last good rates, served while the upstream is down (they keep their own date).
    private(set) var isStale = false

    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private let cacheURL: URL
    @ObservationIgnored private let now: () -> Date
    /// When the rates held go out of date (epoch seconds).
    @ObservationIgnored private(set) var expiresAt: Int?
    /// No request before this (a back-off).
    @ObservationIgnored private(set) var notBefore: Date?
    @ObservationIgnored private var task: Task<Void, Never>?

    private convenience init() {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        self.init(supabase: .shared, cacheURL: caches.appendingPathComponent("fx-rates.json"))
    }

    /// Tests pass their own manager, file and clock.
    init(supabase: SupabaseManager, cacheURL: URL, now: @escaping () -> Date = Date.init) {
        self.supabase = supabase
        self.cacheURL = cacheURL
        self.now = now
        if let data = try? Data(contentsOf: cacheURL), let entry = FxCacheEntry(json: data) { hold(entry) }
    }

    /// Whether a request is due: signed in, the rates missing or out of date, not inside a back-off.
    var needsRefresh: Bool {
        guard supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return false }
        let time = now()
        if let notBefore, time < notBefore { return false }
        guard table != nil, let expiresAt else { return true }
        return Int(time.timeIntervalSince1970) >= expiresAt
    }

    /// Asks for the rates when `needsRefresh`; one request at a time (callers share it).
    func refreshIfNeeded() async {
        if let task { return await task.value }
        guard needsRefresh else { return }
        let lease = supabase.accountLease
        let task = Task { [weak self] in
            guard let self else { return }
            let reply = try? await self.supabase.fx()
            guard lease == self.supabase.accountLease else { return }
            let time = self.now()
            guard let reply else {
                self.notBefore = time.addingTimeInterval(FxReplies.failureBackoff)
                return
            }
            switch FxReplies.outcome(status: reply.status, data: reply.data, now: time) {
            case .rates(let entry):
                self.hold(entry)
                self.notBefore = nil
                self.write(entry)
            case .unavailable(let seconds), .retryAfter(let seconds):
                self.notBefore = time.addingTimeInterval(seconds)
            case .failed:
                self.notBefore = time.addingTimeInterval(FxReplies.failureBackoff)
            }
        }
        self.task = task
        await task.value
        self.task = nil
    }

    /// An account transition: the back-off was the old account's limit (the rates are public and stay).
    func resetForAccountTransition() {
        task?.cancel()
        task = nil
        notBefore = nil
    }

    private func hold(_ entry: FxCacheEntry) {
        table = entry.table
        isStale = entry.stale
        expiresAt = entry.expiresAt
    }

    private func write(_ entry: FxCacheEntry) {
        guard let data = try? JSONSerialization.data(withJSONObject: entry.json) else { return }
        try? FileManager.default.createDirectory(at: cacheURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: cacheURL, options: .atomic)
    }
}
