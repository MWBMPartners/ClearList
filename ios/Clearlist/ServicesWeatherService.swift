//
//  ServicesWeatherService.swift
//  Clearlist
//
//  Weather for a list's place and dates (holiday plan M4,
//  docs/plans/designs/M4-places-weather.md §4.3 and its Addendum): the weather
//  Edge function's replies, validated; the request for a trip's local days;
//  the store that loads, caches (memory and Caches/weather, never synced or
//  backed up) and backs off; and Apple's Weather mark, fetched only from
//  Apple's branding path. Signed out, nothing is asked and nothing shows.
//

import CryptoKit
import Foundation
import Observation

// MARK: - Replies

/// One day of the strip: a forecast (the next 10 days) or a typical day (the same dates in past years).
/// Its JSON is the reply's day object, which is also the cache file's (identical on Android):
/// `{"date","kind":"forecast"|"typical","condition","highC","lowC","precipChance","hours"?,"samples"?}`.
nonisolated struct WeatherDay: Codable, Equatable, Identifiable, Sendable {
    /// The place's local date, "yyyy-MM-dd".
    var date: String
    var isTypical: Bool
    /// WeatherKit's condition code (`WeatherConditions`).
    var condition: String
    var highC: Double
    var lowC: Double
    /// 0...100.
    var precipChance: Int
    /// Forecast days: whether the forecast has hours on this date.
    var hours: Bool?
    /// Typical days: how many past years were averaged.
    var samples: Int?

    var id: String { date }

    init(date: String, isTypical: Bool = false, condition: String, highC: Double, lowC: Double,
         precipChance: Int, hours: Bool? = nil, samples: Int? = nil) {
        self.date = date
        self.isTypical = isTypical
        self.condition = condition
        self.highC = highC
        self.lowC = lowC
        self.precipChance = precipChance
        self.hours = hours
        self.samples = samples
    }

    private enum CodingKeys: String, CodingKey { case date, kind, condition, highC, lowC, precipChance, hours, samples }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        date = try c.decode(String.self, forKey: .date)
        isTypical = try c.decode(String.self, forKey: .kind) == "typical"
        condition = try c.decode(String.self, forKey: .condition)
        highC = try c.decode(Double.self, forKey: .highC)
        lowC = try c.decode(Double.self, forKey: .lowC)
        precipChance = try c.decode(Int.self, forKey: .precipChance)
        hours = try c.decodeIfPresent(Bool.self, forKey: .hours)
        samples = try c.decodeIfPresent(Int.self, forKey: .samples)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(date, forKey: .date)
        try c.encode(isTypical ? "typical" : "forecast", forKey: .kind)
        try c.encode(condition, forKey: .condition)
        try c.encode(highC, forKey: .highC)
        try c.encode(lowC, forKey: .lowC)
        try c.encode(precipChance, forKey: .precipChance)
        try c.encodeIfPresent(hours, forKey: .hours)
        try c.encodeIfPresent(samples, forKey: .samples)
    }

    /// The day with each rule applied, or nil when it breaks one: a real "yyyy-MM-dd" date,
    /// finite temperatures in −90...70 °C, a chance in 0...100. An odd condition code reads as
    /// "Unknown" (Changeable); `hours` only on forecast days, `samples` (1...10) only on typical ones.
    func validated() -> WeatherDay? {
        guard WeatherText.noon(date) != nil,
              WeatherReplies.isTemperature(highC), WeatherReplies.isTemperature(lowC),
              (0...100).contains(precipChance) else { return nil }
        var day = self
        day.condition = WeatherReplies.conditionCode(condition)
        day.hours = isTypical ? nil : hours
        day.samples = isTypical ? samples.flatMap { (1...10).contains($0) ? $0 : nil } : nil
        return day
    }
}

/// One hour of a forecast day (the day sheet).
nonisolated struct WeatherHour: Equatable, Identifiable, Sendable {
    var time: Date
    var condition: String
    var tempC: Double
    var precipChance: Int
    var night: Bool

    var id: Date { time }
}

/// Apple's attribution: the service name, the Weather mark for light and dark appearance, and
/// the legal page ("Other data sources"). Every URL is Apple's (`WeatherReplies.isAppleURL`).
nonisolated struct WeatherAttribution: Codable, Equatable, Hashable, Sendable {
    static let fallbackServiceName = "Apple Weather"

    var serviceName: String
    var logoLight: String
    var logoDark: String
    var legalURL: String

    /// The attribution when every URL is Apple's, else nil: no attribution, no weather.
    func validated() -> WeatherAttribution? {
        guard [logoLight, logoDark, legalURL].allSatisfy(WeatherReplies.isAppleURL) else { return nil }
        var result = self
        let name = serviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        result.serviceName = name.isEmpty ? Self.fallbackServiceName : ServerBounds.text(name, limit: 100)
        return result
    }
}

/// A `days` reply: the zone the dates are in, the days in date order, the attribution, and how many
/// seconds it stays fresh (60...10 800).
nonisolated struct WeatherForecast: Codable, Equatable, Sendable {
    var tz: String
    var days: [WeatherDay]
    var attribution: WeatherAttribution
    var expiresIn: Int

    /// The forecast with every rule applied (a cache file is read through this too), or nil without
    /// a valid zone or Apple's attribution. Bad days are dropped, repeated dates keep the first, and
    /// the days are sorted.
    func validated() -> WeatherForecast? {
        guard ServerBounds.timeZoneID(tz) != nil, let attribution = attribution.validated() else { return nil }
        var seen: Set<String> = []
        let days = days.compactMap { $0.validated() }.filter { seen.insert($0.date).inserted }.sorted { $0.date < $1.date }
        return WeatherForecast(tz: tz, days: days, attribution: attribution,
                               expiresIn: min(max(expiresIn, WeatherReplies.minimumExpiry), WeatherReplies.maximumExpiry))
    }

    /// The place's zone for these dates (the device's if the system doesn't know it).
    var timeZone: TimeZone { TimeZone(identifier: tz) ?? .current }
}

/// How one weather request ended.
nonisolated enum WeatherOutcome: Equatable, Sendable {
    case forecast(WeatherForecast)
    case hours([WeatherHour], WeatherAttribution)
    /// 503 (unconfigured, Apple paused, the product's budget spent): don't ask for this long.
    case unavailable(TimeInterval)
    /// 429, the account's rate limit: wait this long.
    case retryAfter(TimeInterval)
    /// Anything else (a bad reply, 4xx, 5xx).
    case failed
    /// No answer at all.
    case offline
}

/// The weather function's replies read (status and body), leniently field by field, strictly for
/// the attribution.
nonisolated enum WeatherReplies {
    /// A 503's `retryAfter`, honoured as sent within 60 s...6 h; 6 h when it's missing (Addendum 3:
    /// a 2-minute breaker must not hide the strip for an hour).
    static let unavailableRange: ClosedRange<TimeInterval> = 60...21_600
    static let unavailableDefault: TimeInterval = 21_600
    /// A 429's `retryAfter`: at least a minute, at most a day (the daily limit).
    static let rateLimitRange: ClosedRange<TimeInterval> = 60...86_400
    /// A forecast's `expiresIn`, as the server sends it.
    static let minimumExpiry = 60
    static let maximumExpiry = 10_800
    /// Temperatures outside this (°C) are not weather.
    static let temperatureRange: ClosedRange<Double> = -90...70
    /// Every attribution URL starts with this.
    static let appleOrigin = "https://weatherkit.apple.com/"

    static func days(status: Int, data: Data) -> WeatherOutcome {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        if let gate = gate(status: status, object: object) { return gate }
        guard status == 200, let object, let forecast = forecast(reply: object) else { return .failed }
        return .forecast(forecast)
    }

    static func hours(status: Int, data: Data) -> WeatherOutcome {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        if let gate = gate(status: status, object: object) { return gate }
        guard status == 200, let object,
              let attribution = attribution(reply: object["attribution"]),
              let rows = object["hours"] as? [Any] else { return .failed }
        let hours = rows.compactMap { hour(reply: $0) }.sorted { $0.time < $1.time }
        return .hours(hours, attribution)
    }

    /// 503 and 429 (any code), else nil.
    private static func gate(status: Int, object: [String: Any]?) -> WeatherOutcome? {
        switch status {
        case 503:
            let seconds = number(object?["retryAfter"]) ?? unavailableDefault
            return .unavailable(min(max(seconds, unavailableRange.lowerBound), unavailableRange.upperBound))
        case 429:
            let seconds = number(object?["retryAfter"]) ?? rateLimitRange.lowerBound
            return .retryAfter(min(max(seconds, rateLimitRange.lowerBound), rateLimitRange.upperBound))
        default:
            return nil
        }
    }

    static func forecast(reply object: [String: Any]) -> WeatherForecast? {
        guard let tz = object["tz"] as? String, let rows = object["days"] as? [Any],
              let attribution = attribution(reply: object["attribution"]) else { return nil }
        let expiresIn = number(object["expiresIn"])
            .map { Int(min(max($0, Double(minimumExpiry)), Double(maximumExpiry)).rounded(.down)) } ?? maximumExpiry
        let days = rows.compactMap { day(reply: $0) }
        return WeatherForecast(tz: tz, days: days, attribution: attribution, expiresIn: expiresIn).validated()
    }

    private static func day(reply value: Any) -> WeatherDay? {
        guard let object = value as? [String: Any], let date = object["date"] as? String,
              let kind = object["kind"] as? String, kind == "forecast" || kind == "typical",
              let high = number(object["highC"]), let low = number(object["lowC"]),
              let chance = percent(object["precipChance"]) else { return nil }
        let typical = kind == "typical"
        return WeatherDay(date: date, isTypical: typical, condition: object["condition"] as? String ?? "Unknown",
                          highC: high, lowC: low, precipChance: chance,
                          hours: typical ? nil : object["hours"] as? Bool,
                          samples: typical ? number(object["samples"]).flatMap { Int(exactly: $0) } : nil).validated()
    }

    private static func hour(reply value: Any) -> WeatherHour? {
        guard let object = value as? [String: Any],
              let text = object["time"] as? String, let time = try? Date.ISO8601FormatStyle().parse(text),
              let temp = number(object["tempC"]), isTemperature(temp),
              let chance = percent(object["precipChance"]) else { return nil }
        return WeatherHour(time: time, condition: conditionCode(object["condition"] as? String ?? "Unknown"),
                           tempC: temp, precipChance: chance, night: object["night"] as? Bool ?? false)
    }

    private static func attribution(reply value: Any?) -> WeatherAttribution? {
        guard let object = value as? [String: Any],
              let light = object["logoLight"] as? String, let dark = object["logoDark"] as? String,
              let legal = object["legalURL"] as? String else { return nil }
        return WeatherAttribution(serviceName: object["serviceName"] as? String ?? WeatherAttribution.fallbackServiceName,
                                  logoLight: light, logoDark: dark, legalURL: legal).validated()
    }

    /// An https URL on weatherkit.apple.com: the prefix, printable ASCII only, and parseable.
    static func isAppleURL(_ value: String) -> Bool {
        value.hasPrefix(appleOrigin) && value.utf8.count <= 2048
            && value.unicodeScalars.allSatisfy { (0x21...0x7E).contains($0.value) && $0 != "\\" }
            && URL(string: value)?.host == "weatherkit.apple.com"
    }

    static func isTemperature(_ value: Double) -> Bool {
        value.isFinite && temperatureRange.contains(value)
    }

    /// WeatherKit's codes are letters only (the server keeps `^[A-Za-z]{1,40}$`); anything else is "Unknown".
    static func conditionCode(_ value: String) -> String {
        let scalars = value.unicodeScalars
        guard (1...40).contains(scalars.count),
              scalars.allSatisfy({ ("A"..."Z").contains($0) || ("a"..."z").contains($0) }) else { return "Unknown" }
        return value
    }

    /// A finite JSON number (not a boolean).
    private static func number(_ value: Any?) -> Double? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(), number.doubleValue.isFinite else {
            return nil
        }
        return number.doubleValue
    }

    /// A whole percentage in 0...100.
    private static func percent(_ value: Any?) -> Int? {
        guard let n = number(value), (0...100).contains(n) else { return nil }
        return Int(n.rounded())
    }
}

// MARK: - Request

/// What the strip asks for: a place to about 1 km (2 decimals, rounded on the device as on the
/// server, so no finer position leaves the phone), its zone, and the local days.
nonisolated struct WeatherRequest: Hashable, Sendable {
    var latitude: Double
    var longitude: Double
    /// The place's IANA zone when it has a valid one; the server looks one up otherwise.
    var timeZoneID: String?
    /// The first and last local days, "yyyy-MM-dd" (at most 31).
    var from: String
    var to: String

    /// The longest range one request covers (the server's limit).
    static let maxDays = 31
    /// Trips starting further out show no weather.
    static let maxDaysAhead = 365

    /// The zone the days are in: the place's, else the device's.
    var timeZone: TimeZone { timeZoneID.flatMap(TimeZone.init(identifier:)) ?? .current }

    /// The `days` body.
    var body: [String: Any] {
        var body: [String: Any] = ["op": "days", "lat": latitude, "lng": longitude, "from": from, "to": to,
                                   "lang": Self.language()]
        if let timeZoneID { body["tz"] = timeZoneID }
        return body
    }

    /// The `hours` body for one of the days.
    func hoursBody(date: String) -> [String: Any] {
        var body: [String: Any] = ["op": "hours", "lat": latitude, "lng": longitude, "date": date, "lang": Self.language()]
        if let timeZoneID { body["tz"] = timeZoneID }
        return body
    }

    /// Memory and cache-file key: the rounded place, zone and range.
    var cacheKey: String { "\(placeKey)|\(from)|\(to)" }

    /// One day's hours, whatever range asked for them.
    func hoursKey(date: String) -> String { "\(placeKey)|hours|\(date)" }

    private var placeKey: String { "\(latitude),\(longitude)|\(timeZoneID ?? "-")" }

    /// The request for `place` from `start` to `end` (or the start's day alone): the local days in the
    /// place's zone, those before today there dropped, at most 31. Nil when no day remains (the trip
    /// is over) or when the first is more than 365 days ahead.
    static func trip(place: Place, start: Date, end: Date?, now: Date = .now) -> WeatherRequest? {
        guard let place = ServerBounds.place(place) else { return nil }
        let zone = place.timeZone
        let calendar = EventRange.gregorian(zone)
        let today = calendar.dateComponents([.year, .month, .day], from: now)
        let startDay = calendar.dateComponents([.year, .month, .day], from: start)
        let first = EventRange.dayString(startDay) < EventRange.dayString(today) ? today : startDay
        let last = calendar.dateComponents([.year, .month, .day], from: max(end ?? start, start))
        let days = EventRange.localDays(from: first, through: last, calendar: calendar, limit: maxDays)
        guard let from = days.first, let to = days.last,
              let todayNoon = calendar.date(from: DateComponents(year: today.year, month: today.month, day: today.day, hour: 12)),
              let firstNoon = calendar.date(from: DateComponents(year: first.year, month: first.month, day: first.day, hour: 12)),
              let ahead = calendar.dateComponents([.day], from: todayNoon, to: firstNoon).day, ahead <= maxDaysAhead
        else { return nil }
        return WeatherRequest(latitude: rounded(place.latitude), longitude: rounded(place.longitude),
                              timeZoneID: place.timeZoneID, from: from, to: to)
    }

    /// The list's weather: its effective place, from its start to its effective end. M5 calls `trip` for stops.
    @MainActor static func forList(_ list: ClearList, now: Date = .now) -> WeatherRequest? {
        guard let place = list.effectivePlace, let start = list.eventDate else { return nil }
        return trip(place: place, start: start, end: list.effectiveEventEnd, now: now)
    }

    /// `v` to 2 decimals (about 1.1 km), half away from zero, -0 becoming 0: the server's `round(v, 2)`.
    static func rounded(_ v: Double) -> Double {
        let r = (v.sign == .minus ? -1.0 : 1.0) * (abs(v) * 100 + 0.5).rounded(.down) / 100
        return r == 0 ? 0 : r
    }

    /// The reader's language for Apple's attribution ("en-GB"); the server falls back to en-GB.
    static func language(_ locale: Locale = .current) -> String {
        let language = locale.language.languageCode?.identifier ?? "en"
        guard let region = locale.region?.identifier else { return language }
        return "\(language)-\(region)"
    }
}

// MARK: - Strip content

enum WeatherStripContent {
    /// The days the strip shows, or nil to hide it: it needs a forecast, Apple's mark loaded, and
    /// at least one day from `today` (the place's local date) on. A strip never shows without
    /// the attribution.
    static func days(forecast: WeatherForecast?, hasMark: Bool, today: String) -> [WeatherDay]? {
        guard let forecast, hasMark else { return nil }
        let days = forecast.days.filter { $0.date >= today }
        return days.isEmpty ? nil : days
    }
}

// MARK: - Cache files

/// `Library/Caches/weather/<sha256-hex of the request key>.json`, one per request, at most 100 (the
/// oldest by `fetchedAt` go first), and the marks as `mark-<sha256-hex of the URL>.png`. The OS may
/// purge it; it's never backed up, never synced and not cleared on sign-out (device data derived
/// from public answers). Same format on Android:
/// `{"v":1,"key":"…","fetchedAt":<epoch s>,"forecast":{…the reply…}}`.
nonisolated enum WeatherCache {
    struct Entry: Codable, Equatable, Sendable {
        var v: Int
        var key: String
        /// Whole seconds since 1970.
        var fetchedAt: Int64
        var forecast: WeatherForecast

        init(key: String, fetchedAt: Date, forecast: WeatherForecast) {
            v = WeatherCache.version
            self.key = key
            self.fetchedAt = Int64(ServerBounds.epochSeconds(fetchedAt) ?? 0)
            self.forecast = forecast
        }

        var fetchedDate: Date { Date(timeIntervalSince1970: TimeInterval(fetchedAt)) }
    }

    static let version = 1
    static let maxEntries = 100

    static var directory: URL? {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent("weather", isDirectory: true)
    }

    /// Deletes every cached forecast (account deletion).
    static func removeAll() {
        if let directory { try? FileManager.default.removeItem(at: directory) }
    }

    /// Lowercase hex SHA-256.
    static func hash(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func fileURL(_ key: String, in directory: URL) -> URL {
        directory.appendingPathComponent(hash(key) + ".json", isDirectory: false)
    }

    static func markURL(_ url: String, in directory: URL) -> URL {
        directory.appendingPathComponent("mark-" + hash(url) + ".png", isDirectory: false)
    }

    /// The stored entry for `key`, validated again, or nil.
    static func read(_ key: String, in directory: URL) -> Entry? {
        guard let data = try? Data(contentsOf: fileURL(key, in: directory)),
              var entry = try? JSONDecoder().decode(Entry.self, from: data),
              entry.v == version, entry.key == key,
              let forecast = entry.forecast.validated() else { return nil }
        entry.forecast = forecast
        return entry
    }

    /// Writes `entry` atomically, then deletes the oldest entries beyond `limit`.
    static func write(_ entry: Entry, in directory: URL, limit: Int = maxEntries) {
        let manager = FileManager.default
        try? manager.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(entry) else { return }
        try? data.write(to: fileURL(entry.key, in: directory), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        prune(in: directory, limit: limit)
    }

    /// Keeps the `limit` newest entries by `fetchedAt`; unreadable ones go first. Marks aren't counted.
    static func prune(in directory: URL, limit: Int = maxEntries) {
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

    /// A stored mark and when it was written, or nil.
    static func readMark(_ url: String, in directory: URL) -> (data: Data, savedAt: Date)? {
        let file = markURL(url, in: directory)
        guard let data = try? Data(contentsOf: file), WeatherMarkLoader.isPNG(data),
              data.count <= WeatherMarkLoader.maxBytes else { return nil }
        let saved = (try? FileManager.default.attributesOfItem(atPath: file.path)[.modificationDate] as? Date) ?? .distantPast
        return (data, saved)
    }

    static func writeMark(_ data: Data, for url: String, in directory: URL) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try? data.write(to: markURL(url, in: directory), options: .atomic)
    }
}

// MARK: - Store

/// Every forecast this device shows: from memory, then the cache files, then the weather function.
/// Weather loads only while a list with a strip is on screen (`load` from its `.task`), hours only
/// when a day sheet opens. Signed out, nothing is asked and nothing is shown.
@MainActor @Observable
final class WeatherStore {
    /// Until when (seconds since 1970) the weather function said it can't answer (a 503): device
    /// state in UserDefaults, not a setting; not cleared on sign-out.
    static let gateKey = "clearlist.weather.unavailableUntil"
    /// A failed or unanswered request isn't repeated for this long.
    static let failureBackoff: TimeInterval = 5 * 60
    /// A forecast still shows this long after it was fetched (refreshed after its `expiresIn`).
    static let showFor: TimeInterval = 48 * 3600
    /// A forecast's typical days (30-day averages) still show this long after it was fetched, matching the server's
    /// typical-value cache; later than that nothing shows.
    static let typicalFor: TimeInterval = 30 * 86_400
    /// A day's hours are kept this long.
    static let hoursFor: TimeInterval = 3 * 3600
    /// A mark is fetched again after this long (the stored one keeps showing).
    static let markRefresh: TimeInterval = 30 * 86_400

    static let shared: WeatherStore = {
        #if DEBUG
        if let seeded = UITestWeatherSeed.store() { return seeded }
        #endif
        return WeatherStore(
            fetch: { _, body in try await SupabaseManager.shared.weather(body) },
            isSignedIn: { SupabaseManager.shared.isAuthenticated },
            directory: WeatherCache.directory,
            defaults: .standard,
            now: { Date() },
            markFetch: { url in await WeatherMarkLoader.data(for: url) }
        )
    }()

    struct Reply: Equatable {
        var forecast: WeatherForecast
        var fetchedAt: Date
    }

    /// Request key → the last good reply, as views read it (`forecast(_:)`).
    private(set) var replies: [String: Reply] = [:]
    /// Mark URL → its PNG bytes (`mark(_:dark:)`).
    private(set) var marks: [String: Data] = [:]
    /// The gate, mirrored from UserDefaults so views observe it.
    private(set) var unavailableUntil: TimeInterval

    private let fetch: (String, [String: Any]) async throws -> (status: Int, data: Data)
    private let isSignedIn: () -> Bool
    private let directory: URL?
    private let defaults: UserDefaults
    private let now: () -> Date
    private let markFetch: (URL) async -> Data?

    #if DEBUG
    /// UI tests (`-clearlist.uiTestSeedWeather stale`): the reply a request starts with, as if read from the cache.
    @ObservationIgnored var debugSeed: ((WeatherRequest) -> Reply?)?
    #endif
    @ObservationIgnored private var diskChecked: Set<String> = []
    @ObservationIgnored private var loads: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var backoffUntil: [String: Date] = [:]
    /// The account's rate limit covers every request.
    @ObservationIgnored private var rateLimitedUntil: Date?
    @ObservationIgnored private var hourCache: [String: (hours: [WeatherHour], fetchedAt: Date)] = [:]
    @ObservationIgnored private var hourLoads: [String: Task<[WeatherHour]?, Never>] = [:]
    @ObservationIgnored private var markSavedAt: [String: Date] = [:]
    @ObservationIgnored private var markLoads: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var markBackoff: [String: Date] = [:]

    init(fetch: @escaping (String, [String: Any]) async throws -> (status: Int, data: Data),
         isSignedIn: @escaping () -> Bool,
         directory: URL?,
         defaults: UserDefaults,
         now: @escaping () -> Date,
         markFetch: @escaping (URL) async -> Data?) {
        self.fetch = fetch
        self.isSignedIn = isSignedIn
        self.directory = directory
        self.defaults = defaults
        self.now = now
        self.markFetch = markFetch
        unavailableUntil = defaults.double(forKey: Self.gateKey)
    }

    /// False while the weather function's last 503 holds (its `retryAfter`, 60 s...6 h).
    var isAvailable: Bool { !(now().timeIntervalSince1970 < unavailableUntil) }

    /// The last reply for `request`, without days before today (in the place's zone); nil signed out, before any
    /// reply, or 30 days after it was fetched. Within 48 hours of the fetch every day shows; after that only its
    /// typical days do (a forecast that old is no forecast), and nil when none are left.
    func forecast(_ request: WeatherRequest) -> WeatherForecast? {
        guard isSignedIn(), let reply = replies[request.cacheKey] else { return nil }
        let age = now().timeIntervalSince(reply.fetchedAt)
        guard age < Self.typicalFor else { return nil }
        var forecast = reply.forecast
        let today = EventRange.localDate(now(), in: forecast.timeZone)
        forecast.days.removeAll { $0.date < today }
        if age >= Self.showFor {
            forecast.days.removeAll { !$0.isTypical }
            if forecast.days.isEmpty { return nil }
        }
        return forecast
    }

    /// When the shown reply was fetched, if it is shown and no longer fresh (older than its `expiresIn`): the
    /// strip's "Updated 14:05". nil while fresh, and when nothing is shown.
    func updatedAt(_ request: WeatherRequest) -> Date? {
        guard forecast(request) != nil, let reply = replies[request.cacheKey], !isFresh(request.cacheKey) else { return nil }
        return reply.fetchedAt
    }

    /// The place's local date today, for `WeatherStripContent.days(today:)`.
    func today(for request: WeatherRequest) -> String {
        EventRange.localDate(now(), in: replies[request.cacheKey]?.forecast.timeZone ?? request.timeZone)
    }

    /// Loads `request`'s forecast unless it's fresh (younger than its `expiresIn`): from the cache file
    /// first, then the network. Nothing is asked signed out, while the gate is closed, or within a
    /// backoff. Loads of one request share one call.
    func load(_ request: WeatherRequest) async {
        guard isSignedIn() else { return }
        let key = request.cacheKey
        if let running = loads[key] { await running.value; return }
        let task = Task {
            await self.refresh(request)
            self.loads[key] = nil
        }
        loads[key] = task
        await task.value
    }

    /// One forecast day's hours (`op: "hours"`, kept 3 hours), or nil when they can't be had now.
    func hours(_ request: WeatherRequest, date: String) async -> [WeatherHour]? {
        let key = request.hoursKey(date: date)
        if let cached = hourCache[key], now().timeIntervalSince(cached.fetchedAt) < Self.hoursFor { return cached.hours }
        guard isSignedIn() else { return nil }
        if let running = hourLoads[key] { return await running.value }
        let task = Task {
            let hours = await self.fetchHours(request, date: date, key: key)
            self.hourLoads[key] = nil
            return hours
        }
        hourLoads[key] = task
        return await task.value
    }

    /// The mark for the attribution in this appearance, once loaded.
    func mark(_ attribution: WeatherAttribution, dark: Bool) -> Data? {
        marks[dark ? attribution.logoDark : attribution.logoLight]
    }

    /// Loads the mark: memory, then its cache file, then Apple (only from Apple's branding path).
    /// A stored mark is fetched again after 30 days and keeps showing meanwhile.
    func loadMark(_ attribution: WeatherAttribution, dark: Bool) async {
        let url = dark ? attribution.logoDark : attribution.logoLight
        guard WeatherMarkLoader.allows(url) else { return }
        if let running = markLoads[url] { await running.value; return }
        let task = Task {
            await self.refreshMark(url)
            self.markLoads[url] = nil
        }
        markLoads[url] = task
        await task.value
    }

    // MARK: Loading

    private func refresh(_ request: WeatherRequest) async {
        let key = request.cacheKey
        if replies[key] == nil { await readFromDisk(key) }
        #if DEBUG
        if replies[key] == nil, let seed = debugSeed?(request) { replies[key] = seed }
        #endif
        if isFresh(key) || !isAvailable || isBackingOff(key) { return }
        let outcome: WeatherOutcome
        do {
            let reply = try await fetch("weather", request.body)
            outcome = WeatherReplies.days(status: reply.status, data: reply.data)
        } catch {
            outcome = .offline
        }
        switch outcome {
        case .forecast(let forecast):
            let fetched = now()
            replies[key] = Reply(forecast: forecast, fetchedAt: fetched)
            backoffUntil[key] = nil
            await persist(WeatherCache.Entry(key: key, fetchedAt: fetched, forecast: forecast))
        default:
            handle(outcome, key: key)
        }
    }

    private func fetchHours(_ request: WeatherRequest, date: String, key: String) async -> [WeatherHour]? {
        guard isAvailable, !isBackingOff(key) else { return hourCache[key]?.hours }
        let outcome: WeatherOutcome
        do {
            let reply = try await fetch("weather", request.hoursBody(date: date))
            outcome = WeatherReplies.hours(status: reply.status, data: reply.data)
        } catch {
            outcome = .offline
        }
        if case .hours(let hours, _) = outcome {
            hourCache[key] = (hours, now())
            backoffUntil[key] = nil
            return hours
        }
        handle(outcome, key: key)
        return hourCache[key]?.hours
    }

    /// Applies a reply that brought no weather: the gate, the account's backoff or this key's.
    private func handle(_ outcome: WeatherOutcome, key: String) {
        switch outcome {
        case .unavailable(let seconds):
            closeGate(for: seconds)
        case .retryAfter(let seconds):
            rateLimitedUntil = now().addingTimeInterval(seconds)
        case .failed, .offline, .forecast, .hours:
            backoffUntil[key] = now().addingTimeInterval(Self.failureBackoff)
        }
    }

    private func closeGate(for seconds: TimeInterval) {
        let until = now().addingTimeInterval(seconds).timeIntervalSince1970
        unavailableUntil = until
        defaults.set(until, forKey: Self.gateKey)
    }

    private func isFresh(_ key: String) -> Bool {
        guard let reply = replies[key] else { return false }
        return now().timeIntervalSince(reply.fetchedAt) < TimeInterval(reply.forecast.expiresIn)
    }

    private func isBackingOff(_ key: String) -> Bool {
        let now = now()
        if let until = rateLimitedUntil, now < until { return true }
        if let until = backoffUntil[key], now < until { return true }
        return false
    }

    private func readFromDisk(_ key: String) async {
        guard let directory, diskChecked.insert(key).inserted else { return }
        let entry = await Task.detached(priority: .utility) { WeatherCache.read(key, in: directory) }.value
        if let entry, replies[key] == nil {
            replies[key] = Reply(forecast: entry.forecast, fetchedAt: entry.fetchedDate)
        }
    }

    private func persist(_ entry: WeatherCache.Entry) async {
        guard let directory else { return }
        await Task.detached(priority: .utility) { WeatherCache.write(entry, in: directory) }.value
    }

    private func refreshMark(_ url: String) async {
        if marks[url] == nil, let directory {
            let stored = await Task.detached(priority: .utility) { WeatherCache.readMark(url, in: directory) }.value
            if let stored {
                marks[url] = stored.data
                markSavedAt[url] = stored.savedAt
            }
        }
        if marks[url] != nil, let saved = markSavedAt[url], now().timeIntervalSince(saved) < Self.markRefresh { return }
        if let until = markBackoff[url], now() < until { return }
        guard let link = URL(string: url), let data = await markFetch(link),
              data.count <= WeatherMarkLoader.maxBytes, WeatherMarkLoader.isPNG(data) else {
            markBackoff[url] = now().addingTimeInterval(Self.failureBackoff)
            return
        }
        marks[url] = data
        markSavedAt[url] = now()
        markBackoff[url] = nil
        if let directory {
            await Task.detached(priority: .utility) { WeatherCache.writeMark(data, for: url, in: directory) }.value
        }
    }
}

// MARK: - The Weather mark

/// Loads Apple's Weather mark on the device (Apple sees the device's address, no location): only
/// `https://weatherkit.apple.com/assets/branding/…`, never following a redirect, a 200 `image/png`
/// of at most 256 KiB, within 15 s, with no cookies or URL cache.
nonisolated enum WeatherMarkLoader {
    static let prefix = "https://weatherkit.apple.com/assets/branding/"
    static let maxBytes = 256 * 1024
    static let timeout: TimeInterval = 15

    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.timeoutIntervalForRequest = timeout
        configuration.timeoutIntervalForResource = timeout
        return URLSession(configuration: configuration, delegate: RefuseRedirects(), delegateQueue: nil)
    }()

    /// Apple's branding path: the prefix, then printable ASCII with no query, fragment, escape,
    /// backslash or `..`, ending ".png".
    static func allows(_ url: String) -> Bool {
        guard url.hasPrefix(prefix), url.hasSuffix(".png"), url.utf8.count <= 512 else { return false }
        let rest = url.dropFirst(prefix.count)
        guard !rest.contains(".."), !rest.contains("//") else { return false }
        return url.unicodeScalars.allSatisfy { (0x21...0x7E).contains($0.value) && !"?#%\\".unicodeScalars.contains($0) }
            && URL(string: url)?.host == "weatherkit.apple.com"
    }

    /// Whether a reply may be read: 200, `image/png`, and not announced larger than `maxBytes`.
    static func accepts(status: Int, mimeType: String?, expectedLength: Int64) -> Bool {
        status == 200 && mimeType?.lowercased() == "image/png" && expectedLength <= Int64(maxBytes)
    }

    /// The PNG signature.
    static func isPNG(_ data: Data) -> Bool {
        data.starts(with: [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
    }

    /// The mark's bytes, or nil when the URL, the reply, its type or its size is refused.
    @concurrent static func data(for url: URL) async -> Data? {
        guard allows(url.absoluteString) else { return nil }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.setValue("image/png", forHTTPHeaderField: "Accept")
        do {
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse,
                  accepts(status: http.statusCode, mimeType: http.mimeType, expectedLength: http.expectedContentLength) else { return nil }
            var data = Data()
            for try await byte in bytes {
                data.append(byte)
                guard data.count <= maxBytes else { return nil }
            }
            return isPNG(data) ? data : nil
        } catch {
            return nil
        }
    }
}

/// Cancels every redirect: the mark is fetched from the exact URL Apple's attribution gave.
nonisolated final class RefuseRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
