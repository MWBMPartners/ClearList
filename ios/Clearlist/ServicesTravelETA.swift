//
//  ServicesTravelETA.swift
//  Clearlist
//
//  Travel times between plans (holiday plan M6). `TravelETAProviding` is the one door to a routing service: MapKit's
//  `MKDirections` in the app, a stub in tests and UI tests. `TravelCache` keeps answers on disk in Caches
//  (24 hours fresh, shown greyed after that and kept 7 days). `TravelETAStore` is the one place views ask: it
//  answers from the cache, debounces and batches what is missing (`UtilitiesTravel.swift`), keeps to a call
//  budget, backs off when Apple throttles, and never fetches ahead: it only fetches what a visible gap asked for.
//  Android: `core/data` `TravelEtaRepository.kt`, through the `places` function's `eta` op.
//

import Foundation
import MapKit
import Observation

// MARK: - Provider

nonisolated struct TravelETA: Equatable, Sendable {
    var seconds: Int
    var meters: Int?
}

nonisolated enum TravelETAError: Error, Equatable {
    /// The service asked us to slow down.
    case throttled
    /// Anything else: offline, no answer.
    case failed
}

/// Asks a routing service for one travel time. nil: no route.
protocol TravelETAProviding: Sendable {
    func eta(for request: TravelRequest) async throws -> TravelETA?
}

/// MapKit's directions (free; Apple throttles it, hence the budget and back-off).
struct MapKitTravelProvider: TravelETAProviding {
    func eta(for request: TravelRequest) async throws -> TravelETA? {
        let directions = MKDirections.Request()
        directions.source = MKMapItem(location: CLLocation(latitude: request.from.lat, longitude: request.from.lng), address: nil)
        directions.destination = MKMapItem(location: CLLocation(latitude: request.to.lat, longitude: request.to.lng), address: nil)
        switch request.mode {
        case .walk: directions.transportType = .walking
        case .drive: directions.transportType = .automobile
        case .transit: directions.transportType = .transit
        }
        if let departure = request.departure {
            let date = Date(timeIntervalSince1970: TimeInterval(departure))
            if date > Date() { directions.departureDate = date }
        }
        do {
            let response = try await MKDirections(request: directions).calculateETA()
            return TravelETA(seconds: Int(response.expectedTravelTime.rounded()), meters: Int(response.distance.rounded()))
        } catch let error as MKError {
            switch error.code {
            case .loadingThrottled: throw TravelETAError.throttled
            case .directionsNotFound: return nil
            default: throw TravelETAError.failed
            }
        } catch {
            throw TravelETAError.failed
        }
    }
}

// MARK: - Cache

/// ETAs by key. An entry with no `seconds` is "no route".
nonisolated struct TravelCacheEntry: Codable, Equatable, Sendable {
    var seconds: Int?
    var meters: Int?
    /// When it was fetched, whole seconds since 1970.
    var storedAt: Int
}

@MainActor
final class TravelCache {
    static let freshSeconds = 24 * 3_600
    static let noRouteFreshSeconds = 3_600
    static let keepSeconds = 7 * 24 * 3_600
    static let maxEntries = 500

    private let file: URL?
    private var entries: [String: TravelCacheEntry] = [:]

    /// `directory` nil keeps the cache in memory only.
    init(directory: URL?) {
        file = directory?.appendingPathComponent("travel-eta-v1.json")
        if let file, let data = try? Data(contentsOf: file),
           let decoded = try? JSONDecoder().decode([String: TravelCacheEntry].self, from: data) {
            entries = decoded
        }
    }

    static var cachesDirectory: URL? { FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first }

    func entry(_ key: String) -> TravelCacheEntry? { entries[key] }

    func isFresh(_ entry: TravelCacheEntry, now: Int) -> Bool {
        now - entry.storedAt < (entry.seconds == nil ? Self.noRouteFreshSeconds : Self.freshSeconds)
    }

    func put(_ key: String, _ eta: TravelETA?, now: Int) {
        entries[key] = TravelCacheEntry(seconds: eta?.seconds, meters: eta?.meters, storedAt: now)
        entries = entries.filter { now - $0.value.storedAt < Self.keepSeconds }
        if entries.count > Self.maxEntries {
            let drop = entries.sorted { $0.value.storedAt < $1.value.storedAt }.prefix(entries.count - Self.maxEntries)
            for (key, _) in drop { entries[key] = nil }
        }
        save()
    }

    private func save() {
        guard let file, let data = try? JSONEncoder().encode(entries) else { return }
        try? data.write(to: file, options: .atomic)
    }
}

// MARK: - Store

/// What a gap row knows about its travel time.
nonisolated struct TravelValue: Equatable, Sendable {
    /// Seconds, nil when unknown (or no route).
    var seconds: Int?
    /// Older than a day, or the last fetch failed: show it greyed.
    var isStale: Bool
}

@MainActor
@Observable
final class TravelETAStore {
    /// The store the app's views use.
    static var shared: TravelETAStore = makeDefault()

    /// Bumped whenever an answer changes, so views that read `value(for:)` redraw.
    private(set) var revision = 0

    @ObservationIgnored private let provider: any TravelETAProviding
    @ObservationIgnored private let cache: TravelCache
    @ObservationIgnored private let clock: @MainActor () -> Date
    @ObservationIgnored private let sleep: @MainActor (Int) async -> Void
    @ObservationIgnored private var queue = TravelQueue()
    @ObservationIgnored private var budget: TravelBudget
    @ObservationIgnored private var pump: Task<Void, Never>?
    @ObservationIgnored private var throttleFailures = 0
    @ObservationIgnored private var backoffUntilMs = 0
    @ObservationIgnored private var failedAtMs: [String: Int] = [:]
    @ObservationIgnored private var started: Date
    /// How many provider calls have been made (tests).
    @ObservationIgnored private(set) var calls = 0

    /// A failed key isn't asked for again for this long.
    static let retryAfterFailureMs = 60_000

    init(provider: any TravelETAProviding, cache: TravelCache, budget: TravelBudget = TravelBudget(),
         now: @escaping @MainActor () -> Date = { Date() },
         sleep: @escaping @MainActor (Int) async -> Void = { try? await Task.sleep(for: .milliseconds($0)) }) {
        self.provider = provider
        self.cache = cache
        self.budget = budget
        self.clock = now
        self.sleep = sleep
        self.started = now()
    }

    static func makeDefault() -> TravelETAStore {
        #if DEBUG
        if let stub = UITestTravelSeed.store() { return stub }
        #endif
        return TravelETAStore(provider: MapKitTravelProvider(), cache: TravelCache(directory: TravelCache.cachesDirectory))
    }

    /// The store's clock ("now"): the device's, or a fixed moment in UI tests.
    var now: Date { clock() }

    private var nowSeconds: Int { TripTime.epoch(clock()) }
    private var nowMs: Int { Int(clock().timeIntervalSince(started) * 1000) }

    // MARK: Asking

    /// The answer to show for a request, from the cache only.
    func value(for request: TravelRequest) -> TravelValue? {
        _ = revision
        guard let entry = cache.entry(request.key), let seconds = entry.seconds else { return nil }
        let failed = failedAtMs[request.key] != nil
        return TravelValue(seconds: seconds, isStale: failed || !cache.isFresh(entry, now: nowSeconds))
    }

    /// Asks for a request: nothing when the cache is fresh; else it waits a second (a change of place or time
    /// in the meantime replaces it) and is fetched with the others.
    func want(slot: String, _ request: TravelRequest) {
        if let entry = cache.entry(request.key), cache.isFresh(entry, now: nowSeconds) { return }
        if let failed = failedAtMs[request.key], nowMs - failed < Self.retryAfterFailureMs { return }
        queue.add(slot: slot, request, now: nowMs)
        startPump()
    }

    private func startPump() {
        guard pump == nil else { return }
        pump = Task { [weak self] in
            await self?.run()
            self?.pump = nil
        }
    }

    /// Runs until the queue is empty (tests await it through `settle()`).
    private func run() async {
        while let next = queue.nextReadyAt {
            let wait = next - nowMs
            if wait > 0 { await sleep(wait) }
            let ready = queue.take(now: nowMs)
            guard !ready.isEmpty else { continue }
            await process(ready)
        }
    }

    /// Waits until everything queued has been fetched (tests).
    func settle() async {
        while let running = pump { await running.value }
    }

    private func process(_ ready: [(slot: String, request: TravelRequest)]) async {
        let slots = Dictionary(ready.map { ($0.request.key, $0.slot) }, uniquingKeysWith: { first, _ in first })
        for batch in TravelBatcher.batches(ready.map(\.request)) {
            for request in batch {
                let slot = slots[request.key] ?? request.key
                if let entry = cache.entry(request.key), cache.isFresh(entry, now: nowSeconds) { continue }
                if nowMs < backoffUntilMs {
                    queue.defer_(slot: slot, request, until: backoffUntilMs)
                    continue
                }
                guard budget.spend(now: nowMs) else {
                    queue.defer_(slot: slot, request, until: nowMs + max(budget.wait(now: nowMs), 1))
                    continue
                }
                calls += 1
                do {
                    let eta = try await provider.eta(for: request)
                    cache.put(request.key, eta, now: nowSeconds)
                    failedAtMs[request.key] = nil
                    throttleFailures = 0
                } catch TravelETAError.throttled {
                    throttleFailures += 1
                    backoffUntilMs = nowMs + TravelBackoff.delayMs(failures: throttleFailures)
                    queue.defer_(slot: slot, request, until: backoffUntilMs)
                } catch {
                    failedAtMs[request.key] = nowMs
                }
                revision += 1
            }
        }
    }
}
