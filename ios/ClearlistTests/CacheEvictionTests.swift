//
//  CacheEvictionTests.swift
//  ClearlistTests
//
//  The link-preview, weather and travel caches (batch B8): which files survive a pruning (unreadable first, then
//  the oldest `fetchedAt`, ties by file name), the limits, each cache's write options, and the ETA cache's file.
//  The pruning is checked against a verbatim copy of the original code (`ReferencePrune`) on random write sequences.
//

import Foundation
import Testing
@testable import Clearlist

/// The original `prune`, copied as it was before the shared `JSONFileCache`.
private enum ReferencePrune {
    static func prune(in directory: URL, limit: Int) {
        let manager = FileManager.default
        guard let files = try? manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter({ $0.pathExtension == "json" }), files.count > limit else { return }
        struct Stamp: Decodable { let fetchedAt: Int64 }
        let stamped = files.map { file -> (Int64, String, URL) in
            let stamp = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(Stamp.self, from: $0) }
            return (stamp?.fetchedAt ?? .min, file.lastPathComponent, file)
        }
        for (_, _, file) in stamped.sorted(by: { ($0.0, $0.1) < ($1.0, $1.1) }).prefix(files.count - limit) {
            try? manager.removeItem(at: file)
        }
    }
}

private struct Rng {
    var state: UInt64
    mutating func next(_ bound: Int) -> Int {
        state = state &* 6364136223846793005 &+ 1442695040888963407
        return Int((state >> 33) % UInt64(bound))
    }
}

private func freshDirectory(_ name: String) throws -> URL {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(name)-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    return url
}

private func jsonNames(_ directory: URL) -> [String] {
    ((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []).filter { $0.hasSuffix(".json") }.sorted()
}

private let t0 = Date(timeIntervalSince1970: 1_793_000_000)

private func previewEntry(_ n: Int, at seconds: Int) -> LinkPreviewCache.Entry {
    .init(link: "https://example.com/item/\(n)", fetchedAt: t0.addingTimeInterval(TimeInterval(seconds)), preview: LinkPreview(title: "Item \(n)"))
}

private func weatherEntry(_ n: Int, at seconds: Int) -> WeatherCache.Entry {
    let forecast = WeatherForecast(tz: "Europe/Madrid",
                                   days: [WeatherDay(date: "2026-11-07", condition: "Clear", highC: 20, lowC: 12, precipChance: 0, hours: true)],
                                   attribution: WeatherAttribution(serviceName: "Apple Weather", logoLight: "https://weatherkit.apple.com/a.png",
                                                                   logoDark: "https://weatherkit.apple.com/b.png",
                                                                   legalURL: "https://weatherkit.apple.com/legal-attribution.html"), expiresIn: 10_800)
    return .init(key: "k\(n)", fetchedAt: t0.addingTimeInterval(TimeInterval(seconds)), forecast: forecast)
}

@MainActor
@Suite struct CacheEvictionTests {
    // MARK: Pinned order

    @Test func linkPreviewsDropUnreadableFilesFirstThenTheOldest() throws {
        let directory = try freshDirectory("evict-link")
        defer { try? FileManager.default.removeItem(at: directory) }
        for n in 0..<3 { LinkPreviewCache.write(previewEntry(n, at: 10 + n), in: directory, limit: 10) }
        try Data("not json".utf8).write(to: directory.appendingPathComponent("zzz-broken.json"))
        try Data("{\"v\":1}".utf8).write(to: directory.appendingPathComponent("aaa-nostamp.json"))
        try Data("x".utf8).write(to: directory.appendingPathComponent("note.txt"))
        // Over by one: only an unreadable file goes (the one that sorts first by name).
        LinkPreviewCache.prune(in: directory, limit: 4)
        #expect(!jsonNames(directory).contains("aaa-nostamp.json"))
        #expect(jsonNames(directory).contains("zzz-broken.json"))
        #expect((0..<3).allSatisfy { LinkPreviewCache.read("https://example.com/item/\($0)", in: directory) != nil })
        // Down to two: the other unreadable file, then the oldest preview.
        LinkPreviewCache.prune(in: directory, limit: 2)
        #expect(LinkPreviewCache.read("https://example.com/item/0", in: directory) == nil)
        #expect(LinkPreviewCache.read("https://example.com/item/1", in: directory) != nil)
        #expect(LinkPreviewCache.read("https://example.com/item/2", in: directory) != nil)
        #expect(jsonNames(directory).count == 2)
        // Non-JSON files are never counted or removed.
        #expect(FileManager.default.fileExists(atPath: directory.appendingPathComponent("note.txt").path))
        #expect(LinkPreviewCache.maxEntries == 300)
    }

    @Test func equalTimestampsGoByFileName() throws {
        let directory = try freshDirectory("evict-tie")
        defer { try? FileManager.default.removeItem(at: directory) }
        for n in 0..<6 { LinkPreviewCache.write(previewEntry(n, at: 50), in: directory, limit: 100) }
        let before = jsonNames(directory)
        LinkPreviewCache.prune(in: directory, limit: 4)
        #expect(jsonNames(directory) == Array(before.dropFirst(2)))
    }

    @Test func weatherDropsUnreadableFilesFirstThenTheOldestAndKeepsMarks() throws {
        let directory = try freshDirectory("evict-weather")
        defer { try? FileManager.default.removeItem(at: directory) }
        for n in 0..<3 { WeatherCache.write(weatherEntry(n, at: 100 - n * 10), in: directory, limit: 10) }
        try Data("garbage".utf8).write(to: directory.appendingPathComponent("aaa.json"))
        try Data("png".utf8).write(to: directory.appendingPathComponent("mark-abc.png"))
        WeatherCache.prune(in: directory, limit: 3)
        #expect(!jsonNames(directory).contains("aaa.json"))
        #expect((0..<3).allSatisfy { WeatherCache.read("k\($0)", in: directory) != nil })
        WeatherCache.prune(in: directory, limit: 1)
        // k0 is the newest (fetched at 100), k2 the oldest (80).
        #expect(WeatherCache.read("k0", in: directory) != nil)
        #expect(WeatherCache.read("k1", in: directory) == nil && WeatherCache.read("k2", in: directory) == nil)
        #expect(FileManager.default.fileExists(atPath: directory.appendingPathComponent("mark-abc.png").path))
        #expect(WeatherCache.maxEntries == 100)
    }

    // MARK: Old pruning against new, on the same inputs

    private enum Step { case write(Int, Int), plantBroken(Int), overwrite(Int, Int), delete(Int) }

    private func steps(seed: UInt64, count: Int) -> [Step] {
        var rng = Rng(state: seed)
        return (0..<count).map { _ in
            switch rng.next(10) {
            case 0: .plantBroken(rng.next(12))
            case 1: .overwrite(rng.next(12), rng.next(8))
            case 2: .delete(rng.next(12))
            default: .write(rng.next(12), rng.next(8))   // few distinct stamps: plenty of ties
            }
        }
    }

    @Test func linkPreviewSurvivorsMatchTheOriginalForAnySequence() throws {
        for seed in 1...12 as ClosedRange<UInt64> {
            let live = try freshDirectory("diff-live"), reference = try freshDirectory("diff-ref")
            defer { try? FileManager.default.removeItem(at: live); try? FileManager.default.removeItem(at: reference) }
            let limit = 2 + Int(seed % 4)
            for step in steps(seed: seed, count: 120) {
                switch step {
                case .write(let n, let at):
                    let entry = previewEntry(n, at: at)
                    LinkPreviewCache.write(entry, in: live, limit: limit)
                    try JSONEncoder().encode(entry).write(to: LinkPreviewCache.fileURL(entry.link, in: reference), options: .atomic)
                    ReferencePrune.prune(in: reference, limit: limit)
                case .plantBroken(let n):
                    for dir in [live, reference] { try Data("{".utf8).write(to: dir.appendingPathComponent("broken\(n).json")) }
                case .overwrite(let n, let at):
                    // Behind the cache's back, as a test or another process might: the same size, another stamp.
                    let entry = previewEntry(n, at: at)
                    for dir in [live, reference] where FileManager.default.fileExists(atPath: LinkPreviewCache.fileURL(entry.link, in: dir).path) {
                        try JSONEncoder().encode(entry).write(to: LinkPreviewCache.fileURL(entry.link, in: dir))
                    }
                case .delete(let n):
                    for dir in [live, reference] { try? FileManager.default.removeItem(at: LinkPreviewCache.fileURL(previewEntry(n, at: 0).link, in: dir)) }
                }
                #expect(jsonNames(live) == jsonNames(reference), "seed \(seed), \(step)")
            }
        }
    }

    @Test func weatherSurvivorsMatchTheOriginalForAnySequence() throws {
        for seed in 21...30 as ClosedRange<UInt64> {
            let live = try freshDirectory("diff-wlive"), reference = try freshDirectory("diff-wref")
            defer { try? FileManager.default.removeItem(at: live); try? FileManager.default.removeItem(at: reference) }
            let limit = 2 + Int(seed % 4)
            for step in steps(seed: seed, count: 100) {
                switch step {
                case .write(let n, let at):
                    let entry = weatherEntry(n, at: at)
                    WeatherCache.write(entry, in: live, limit: limit)
                    try JSONEncoder().encode(entry).write(to: WeatherCache.fileURL(entry.key, in: reference), options: .atomic)
                    ReferencePrune.prune(in: reference, limit: limit)
                case .plantBroken(let n):
                    for dir in [live, reference] { try Data("{".utf8).write(to: dir.appendingPathComponent("broken\(n).json")) }
                case .overwrite(let n, let at):
                    let entry = weatherEntry(n, at: at)
                    for dir in [live, reference] where FileManager.default.fileExists(atPath: WeatherCache.fileURL(entry.key, in: dir).path) {
                        try JSONEncoder().encode(entry).write(to: WeatherCache.fileURL(entry.key, in: dir))
                    }
                case .delete(let n):
                    for dir in [live, reference] { try? FileManager.default.removeItem(at: WeatherCache.fileURL("k\(n)", in: dir)) }
                }
                #expect(jsonNames(live) == jsonNames(reference), "seed \(seed), \(step)")
            }
        }
    }

    // MARK: Write options

    private func source(_ name: String) throws -> String {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        return try String(contentsOf: root.appendingPathComponent("Clearlist/\(name)"), encoding: .utf8)
    }

    @Test func weatherWritesAreProtectedAndLinkPreviewWritesAreNot() throws {
        let weather = try source("ServicesWeatherService.swift")
        #expect(weather.contains("[.atomic, .completeFileProtectionUntilFirstUserAuthentication]"))
        let link = try source("ServicesLinkPreviewService.swift")
        #expect(!link.contains("completeFileProtection"))
        #expect(link.contains(".atomic"))
        let travel = try source("ServicesTravelETA.swift")
        #expect(travel.contains("[.atomic, .completeFileProtectionUntilFirstUserAuthentication]"))
    }

    @Test func writtenFilesAreAtomicAndLeaveNoTemporaries() throws {
        let directory = try freshDirectory("evict-atomic")
        defer { try? FileManager.default.removeItem(at: directory) }
        LinkPreviewCache.write(previewEntry(1, at: 5), in: directory)
        WeatherCache.write(weatherEntry(1, at: 5), in: directory)
        #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path).count == 2)
    }
}

// MARK: - Travel cache file

/// Writes made by a burst of answers are on disk after this: the app flushes when it goes to the background.
@MainActor private func flushed(_ cache: TravelCache) { TravelCache.flushAll() }

@MainActor
@Suite struct TravelCacheFileTests {
    private func directory() throws -> URL { try freshDirectory("travel-file") }

    private let now = 1_800_000_000

    @Test func theFileAfterABurstHoldsEveryAnswerPrunedLikeBefore() throws {
        let dir = try directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = TravelCache(directory: dir)
        var expected: [String: TravelCacheEntry] = [:]
        for n in 0..<40 {
            let eta = n % 7 == 0 ? nil : TravelETA(seconds: 300 + n, meters: n % 3 == 0 ? nil : 1_000 + n)
            cache.put("key\(n)", eta, now: now + n)
            expected["key\(n)"] = TravelCacheEntry(seconds: eta?.seconds, meters: eta?.meters, storedAt: now + n)
        }
        // An answer older than a week at the moment of a later put is dropped, and the file follows.
        cache.put("late", TravelETA(seconds: 9, meters: nil), now: now + TravelCache.keepSeconds + 20)
        expected = expected.filter { now + TravelCache.keepSeconds + 20 - $0.value.storedAt < TravelCache.keepSeconds }
        expected["late"] = TravelCacheEntry(seconds: 9, meters: nil, storedAt: now + TravelCache.keepSeconds + 20)
        flushed(cache)
        let data = try Data(contentsOf: dir.appendingPathComponent("travel-eta-v1.json"))
        #expect(try JSONDecoder().decode([String: TravelCacheEntry].self, from: data) == expected)
    }

    @Test func atMostFiveHundredAnswersAreKeptTheNewestOnes() throws {
        let dir = try directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = TravelCache(directory: dir)
        for n in 0..<(TravelCache.maxEntries + 20) { cache.put("k\(n)", TravelETA(seconds: n, meters: nil), now: now + n) }
        flushed(cache)
        let onDisk = try JSONDecoder().decode([String: TravelCacheEntry].self,
                                              from: Data(contentsOf: dir.appendingPathComponent("travel-eta-v1.json")))
        #expect(onDisk.count == TravelCache.maxEntries)
        #expect(onDisk["k19"] == nil && onDisk["k20"] != nil && onDisk["k519"] != nil)
    }

    @Test func aRelaunchAfterBackgroundingSeesEveryAnswer() throws {
        let dir = try directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = TravelCache(directory: dir)
        for n in 0..<25 { cache.put("k\(n)", TravelETA(seconds: 60 * n, meters: 10 * n), now: now + n) }
        cache.put("none", nil, now: now + 30)
        flushed(cache)
        let relaunched = TravelCache(directory: dir)
        for n in 0..<25 { #expect(relaunched.entry("k\(n)") == TravelCacheEntry(seconds: 60 * n, meters: 10 * n, storedAt: now + n)) }
        #expect(relaunched.entry("none") == TravelCacheEntry(seconds: nil, meters: nil, storedAt: now + 30))
    }

    @Test func removeAllWipesTheFileAndNothingComesBack() throws {
        let dir = try directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = TravelCache(directory: dir)
        cache.put("a", TravelETA(seconds: 5, meters: nil), now: now)
        cache.removeAll()
        flushed(cache)
        #expect(!FileManager.default.fileExists(atPath: dir.appendingPathComponent("travel-eta-v1.json").path))
        #expect(TravelCache(directory: dir).entry("a") == nil)
    }
}
