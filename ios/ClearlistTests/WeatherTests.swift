//
//  WeatherTests.swift
//  ClearlistTests
//
//  Weather on holiday lists (holiday plan M4,
//  docs/plans/designs/M4-places-weather.md §3.7, §4.3, §4.6 and the Addendum):
//  the weather function's replies, the request for a trip's local days, the
//  store's gates, backoffs and caches, Apple's mark, the wording, and packing
//  suggestions from the forecast. No network: every fetch is a stub.
//

import Foundation
import Testing
@testable import Clearlist

private func utc(_ string: String) -> Date {
    ISO8601DateFormatter().date(from: string) ?? .distantPast
}

private let gb = Locale(identifier: "en_GB")
private let lightMark = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png"
private let darkMark = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png"
private let legal = "https://weatherkit.apple.com/legal-attribution.html"
private let attributionJSON = """
"attribution":{"serviceName":"Apple Weather","logoLight":"\(lightMark)","logoDark":"\(darkMark)","legalURL":"\(legal)"}
"""
private let apple = WeatherAttribution(serviceName: "Apple Weather", logoLight: lightMark, logoDark: darkMark, legalURL: legal)
private let png = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D])

/// 7 November 2026, 10:00 in London and 11:00 in Barcelona.
private let start = utc("2026-11-07T10:00:00Z")
private let barcelona = WeatherRequest(latitude: 41.4, longitude: 2.17, timeZoneID: "Europe/Madrid",
                                       from: "2026-11-07", to: "2026-11-10")

private func day(_ date: String, condition: String = "PartlyCloudy", high: Double = 18.4, low: Double = 11,
                 rain: Int = 20, kind: String = "forecast", extra: String = "") -> String {
    #"{"date":"\#(date)","kind":"\#(kind)","condition":"\#(condition)","highC":\#(high),"lowC":\#(low),"precipChance":\#(rain)\#(extra)}"#
}

private func daysReply(_ days: [String], expiresIn: String = "10800", tz: String = "Europe/Madrid") -> String {
    #"{"tz":"\#(tz)","days":[\#(days.joined(separator: ","))],\#(attributionJSON),"expiresIn":\#(expiresIn)}"#
}

private func temporaryDirectory() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("weather-tests-\(UUID().uuidString)", isDirectory: true)
}

/// A clock the test moves.
private final class TestClock: @unchecked Sendable {
    var now: Date
    init(_ now: Date) { self.now = now }
    func advance(_ seconds: TimeInterval) { now = now.addingTimeInterval(seconds) }
}

/// The weather function, stubbed: replies in order (the last repeats), or a thrown error.
@MainActor private final class WeatherStub {
    var replies: [(Int, String)]
    var bodies: [[String: Any]] = []
    var offline = false
    var delay: Duration?
    var calls: Int { bodies.count }

    init(_ replies: [(Int, String)] = [(200, daysReply([day("2026-11-07")]))]) {
        self.replies = replies
    }

    func answer(_ body: [String: Any]) async throws -> (status: Int, data: Data) {
        bodies.append(body)
        if let delay { try await Task.sleep(for: delay) }
        if offline { throw URLError(.notConnectedToInternet) }
        let reply = replies.count > 1 ? replies.removeFirst() : replies[0]
        return (reply.0, Data(reply.1.utf8))
    }
}

@MainActor private final class MarkStub {
    var data: Data? = png
    var urls: [URL] = []
    func fetch(_ url: URL) async -> Data? {
        urls.append(url)
        return data
    }
}

@MainActor
private func makeStore(_ stub: WeatherStub, clock: TestClock, signedIn: Bool = true, directory: URL? = nil,
                       defaults: UserDefaults = UserDefaults(suiteName: "weather-tests-\(UUID().uuidString)")!,
                       marks: MarkStub? = nil) -> WeatherStore {
    let marks = marks ?? MarkStub()
    return WeatherStore(fetch: { @MainActor _, body in try await stub.answer(body) },
                 isSignedIn: { signedIn },
                 directory: directory,
                 defaults: defaults,
                 now: { clock.now },
                 markFetch: { @MainActor url in await marks.fetch(url) })
}

@MainActor
@Suite struct WeatherTests {

    // MARK: Replies

    /// M3/M4 review 14: the rain % reaches 4.5:1 against a chip's 10% list-colour fill, in both appearances.
    @Test func rainChanceReachesFourPointFiveToOne() {
        #expect(AccentContrast.ratio(RainInk.lightBlue, AccentContrast.composited("#000000", opacity: 0.10, over: "#FFFFFF")) < 4.5)
        for dark in [false, true] {
            let ink = RainInk.hex(dark: dark)
            for background in dark ? RainInk.darkBackgrounds : RainInk.lightBackgrounds {
                for accent in ["#FFCC00", "#FF9500", "#34C759", "#5856D6", "#007AFF", "#FF2D55", "#FFFFFF", "#000000"] {
                    let fill = AccentContrast.composited(accent, opacity: 0.10, over: background)
                    #expect(AccentContrast.ratio(ink, fill) >= 4.5, "\(accent) on \(background) dark=\(dark): \(ink)")
                }
            }
        }
    }

    @Test func weatherRepliesDecodeAndBadDaysAreDropped() throws {
        let json = daysReply([
            day("2026-11-21", rain: 40, extra: #","hours":true"#),
            day("2026-12-02", condition: "MostlyClear", high: 15.9, low: 8.1, rain: 33, kind: "typical", extra: #","samples":3"#),
            day("2026-11-20", condition: "Not A Code!", extra: #","samples":3"#),
            day("2026-11-21", condition: "Rain"),                 // a repeated date keeps the first
            day("2026-13-01"), day("2026-02-30"), day("21-11-2026"),
            day("2026-11-22", kind: "hourly"),
            day("2026-11-23", high: 200), day("2026-11-24", low: -95),
            day("2026-11-25", rain: 120), day("2026-11-26", rain: -1),
            #"{"date":"2026-11-27","kind":"forecast","condition":"Clear","highC":"18","lowC":11,"precipChance":0}"#,
            #"{"date":"2026-11-28","kind":"forecast","condition":"Clear","lowC":11,"precipChance":0}"#,
            #"{"date":"2026-11-29","kind":"forecast","condition":"Clear","highC":true,"lowC":11,"precipChance":0}"#,
        ], expiresIn: "99999")
        guard case .forecast(let forecast) = WeatherReplies.days(status: 200, data: Data(json.utf8)) else {
            Issue.record("expected a forecast"); return
        }
        #expect(forecast.tz == "Europe/Madrid")
        #expect(forecast.days.map(\.date) == ["2026-11-20", "2026-11-21", "2026-12-02"])
        #expect(forecast.days[0].condition == "Unknown")
        #expect(forecast.days[0].samples == nil)               // only typical days have samples
        #expect(forecast.days[1] == WeatherDay(date: "2026-11-21", condition: "PartlyCloudy", highC: 18.4, lowC: 11,
                                               precipChance: 40, hours: true))
        #expect(forecast.days[2] == WeatherDay(date: "2026-12-02", isTypical: true, condition: "MostlyClear", highC: 15.9,
                                               lowC: 8.1, precipChance: 33, samples: 3))
        #expect(forecast.expiresIn == 10_800)
        #expect(forecast.attribution == apple)

        // expiresIn is kept within 60...10 800, and assumed 3 hours when missing.
        func expiry(_ value: String) -> Int? {
            if case .forecast(let f) = WeatherReplies.days(status: 200, data: Data(daysReply([], expiresIn: value).utf8)) { return f.expiresIn }
            return nil
        }
        #expect(expiry("5") == 60)
        #expect(expiry("4000") == 4000)
        #expect(expiry("null") == 10_800)
        #expect(expiry("1e300") == 10_800)
        // An empty answer is a forecast with no days (the strip hides); a bad zone or shape fails.
        #expect(WeatherReplies.days(status: 200, data: Data(daysReply([]).utf8)) != .failed)
        #expect(WeatherReplies.days(status: 200, data: Data(daysReply([], tz: "../etc").utf8)) == .failed)
        #expect(WeatherReplies.days(status: 200, data: Data("[]".utf8)) == .failed)
        #expect(WeatherReplies.days(status: 200, data: Data("not json".utf8)) == .failed)
        for status in [400, 401, 403, 413, 422, 500, 502, 504] {
            #expect(WeatherReplies.days(status: status, data: Data(daysReply([day("2026-11-21")]).utf8)) == .failed)
        }
    }

    @Test func repliesWithoutApplesAttributionAreRefused() {
        let good = daysReply([day("2026-11-21")])
        let cases = [
            good.replacingOccurrences(of: lightMark, with: "https://evil.test/assets/branding/x.png"),
            good.replacingOccurrences(of: darkMark, with: "http://weatherkit.apple.com/assets/branding/x.png"),
            good.replacingOccurrences(of: legal, with: "https://weatherkit.apple.com.evil.test/legal"),
            good.replacingOccurrences(of: legal, with: "https://weatherkit.apple.com/legal attribution"),
            good.replacingOccurrences(of: attributionJSON, with: #""attribution":null"#),
            good.replacingOccurrences(of: #","logoDark":"\#(darkMark)""#, with: ""),
        ]
        for json in cases {
            #expect(WeatherReplies.days(status: 200, data: Data(json.utf8)) == .failed, "\(json)")
        }
        // The service name falls back; the URLs are what must be Apple's.
        let unnamed = good.replacingOccurrences(of: #""serviceName":"Apple Weather","#, with: "")
        guard case .forecast(let forecast) = WeatherReplies.days(status: 200, data: Data(unnamed.utf8)) else {
            Issue.record("expected a forecast"); return
        }
        #expect(forecast.attribution.serviceName == "Apple Weather")
        // Hours need it too.
        let hours = #"{"tz":"Europe/Madrid","date":"2026-11-21","hours":[],"attribution":{"serviceName":"x","logoLight":"https://a.test/1.png","logoDark":"\#(darkMark)","legalURL":"\#(legal)"}}"#
        #expect(WeatherReplies.hours(status: 200, data: Data(hours.utf8)) == .failed)
    }

    @Test func anUnavailableRetryAfterIsHonouredWithinAMinuteAndSixHours() {
        func unavailable(_ body: String) -> WeatherOutcome {
            WeatherReplies.days(status: 503, data: Data(body.utf8))
        }
        #expect(unavailable(#"{"code":"weather_unavailable","retryAfter":120}"#) == .unavailable(120))
        #expect(unavailable(#"{"code":"weather_unconfigured","retryAfter":21600}"#) == .unavailable(21_600))
        #expect(unavailable(#"{"code":"weather_unconfigured","retryAfter":600}"#) == .unavailable(600))
        #expect(unavailable(#"{"retryAfter":5}"#) == .unavailable(60))
        #expect(unavailable(#"{"retryAfter":999999}"#) == .unavailable(21_600))
        #expect(unavailable(#"{"retryAfter":"soon"}"#) == .unavailable(21_600))
        #expect(unavailable("") == .unavailable(21_600))
        #expect(WeatherReplies.hours(status: 503, data: Data(#"{"retryAfter":90}"#.utf8)) == .unavailable(90))
        // 429 is the account's limit: at least a minute.
        #expect(WeatherReplies.days(status: 429, data: Data(#"{"code":"rate_limited","retryAfter":600}"#.utf8)) == .retryAfter(600))
        #expect(WeatherReplies.days(status: 429, data: Data(#"{"retryAfter":5}"#.utf8)) == .retryAfter(60))
        #expect(WeatherReplies.days(status: 429, data: Data()) == .retryAfter(60))
    }

    @Test func everyConditionHasASymbolAndAName() {
        #expect(WeatherConditions.table.count == 34)
        for (code, entry) in WeatherConditions.table {
            #expect(code.unicodeScalars.allSatisfy { ("A"..."Z").contains($0) || ("a"..."z").contains($0) }, "\(code)")
            #expect(!entry.symbol.isEmpty && !entry.name.isEmpty, "\(code)")
            #expect(WeatherConditions.symbol(code) == entry.symbol)
            #expect(WeatherConditions.name(code) == entry.name)
            #expect(WeatherConditions.symbol(code, night: true) == (entry.nightSymbol ?? entry.symbol))
        }
        #expect(WeatherConditions.name("PartlyCloudy") == "Partly Cloudy")
        #expect(WeatherConditions.symbol("HeavyRain") == "cloud.heavyrain.fill")
        #expect(WeatherConditions.name("TropicalStorm") == "Tropical Storm")
        for unknown in ["Unknown", "Snowstorm", ""] {
            #expect(WeatherConditions.name(unknown) == "Changeable")
            #expect(WeatherConditions.symbol(unknown) == "cloud.sun.fill")
            #expect(WeatherConditions.symbol(unknown, night: true) == "cloud.sun.fill")
        }
        // Night variants are for the clear and partly cloudy codes only.
        #expect(WeatherConditions.symbol("Clear", night: true) == "moon.stars.fill")
        #expect(WeatherConditions.symbol("MostlyClear", night: true) == "cloud.moon.fill")
        #expect(WeatherConditions.symbol("PartlyCloudy", night: true) == "cloud.moon.fill")
        #expect(WeatherConditions.symbol("Rain", night: true) == "cloud.rain.fill")
        #expect(WeatherConditions.table.values.filter { $0.nightSymbol != nil }.count == 3)
        #expect(WeatherConditions.rainSymbol == "drop.fill")
    }

    // MARK: Request

    @Test func weatherRequestCoversTheTripsLocalDays() throws {
        let tokyo = Place(name: "Tokyo", latitude: 35.6764225, longitude: 139.650027, timeZoneID: "Asia/Tokyo")
        // A London 23:30 start is the next morning in Tokyo.
        let late = try #require(WeatherRequest.trip(place: tokyo, start: utc("2026-11-20T23:30:00Z"), end: nil, now: start))
        #expect(late.from == "2026-11-21" && late.to == "2026-11-21")
        #expect(late.latitude == 35.68 && late.longitude == 139.65)
        #expect(late.timeZoneID == "Asia/Tokyo")

        let london = Place(name: "London", latitude: 51.50735095, longitude: -0.12775829, timeZoneID: "Europe/London")
        // At most 31 days.
        let long = try #require(WeatherRequest.trip(place: london, start: utc("2026-11-20T09:00:00Z"),
                                                    end: utc("2027-01-20T09:00:00Z"), now: start))
        #expect(long.from == "2026-11-20" && long.to == "2026-12-20")
        #expect(long.latitude == 51.51 && long.longitude == -0.13)
        // Under way: from today.
        let underway = try #require(WeatherRequest.trip(place: london, start: utc("2026-11-01T09:00:00Z"),
                                                        end: utc("2026-11-10T09:00:00Z"), now: start))
        #expect(underway.from == "2026-11-07" && underway.to == "2026-11-10")
        // Over, or more than 365 days out: none.
        #expect(WeatherRequest.trip(place: london, start: utc("2026-10-01T09:00:00Z"), end: utc("2026-10-05T09:00:00Z"), now: start) == nil)
        #expect(WeatherRequest.trip(place: london, start: utc("2026-11-06T09:00:00Z"), end: nil, now: start) == nil)
        #expect(WeatherRequest.trip(place: london, start: utc("2027-11-07T09:00:00Z"), end: nil, now: start) != nil)
        #expect(WeatherRequest.trip(place: london, start: utc("2027-11-08T09:00:00Z"), end: nil, now: start) == nil)

        // The body: rounded coordinates, the dates, the zone when the place has one.
        let body = long.body
        #expect(body["op"] as? String == "days")
        #expect(body["lat"] as? Double == 51.51 && body["lng"] as? Double == -0.13)
        #expect(body["from"] as? String == "2026-11-20" && body["to"] as? String == "2026-12-20")
        #expect(body["tz"] as? String == "Europe/London")
        #expect(body["lang"] is String)
        let zoneless = try #require(WeatherRequest.trip(place: Place(name: "Sea", latitude: 0.005, longitude: -0.004),
                                                        start: start, end: nil, now: start))
        #expect(zoneless.body["tz"] == nil)
        #expect(zoneless.latitude == 0.01 && zoneless.longitude == 0)
        #expect(zoneless.hoursBody(date: "2026-11-07")["op"] as? String == "hours")
        #expect(zoneless.hoursBody(date: "2026-11-07")["date"] as? String == "2026-11-07")
        #expect(WeatherRequest.rounded(-0.004) == 0 && WeatherRequest.rounded(-0.004).sign == .plus)
        #expect(WeatherRequest.rounded(2.125) == 2.13 && WeatherRequest.rounded(-2.125) == -2.13)
        #expect(WeatherRequest.rounded(2.175) == 2.17)      // 2.17499… in binary, as the server's round(v, 2) has it

        // A list: its effective place, its start and its effective end; a legacy text place gives none.
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventDate = utc("2026-11-20T09:00:00Z")
        list.eventEndDate = utc("2026-11-23T09:00:00Z")
        list.eventPlace = "Barcelona"
        #expect(WeatherRequest.forList(list, now: start) == nil)
        list.place = Place(name: "Barcelona", latitude: 41.3874, longitude: 2.1686, timeZoneID: "Europe/Madrid")
        let request = try #require(WeatherRequest.forList(list, now: start))
        #expect(request.from == "2026-11-20" && request.to == "2026-11-23")
        list.eventEndDate = utc("2026-11-19T09:00:00Z")          // before the start: no end
        #expect(WeatherRequest.forList(list, now: start)?.to == "2026-11-20")
        list.eventDate = nil
        #expect(WeatherRequest.forList(list, now: start) == nil)
    }

    // MARK: Wording

    @Test func temperatureFollowsTheLocaleUnlessOverridden() {
        let us = Locale(identifier: "en_US")
        #expect(TemperatureUnit.auto.resolved(locale: us))
        #expect(!TemperatureUnit.auto.resolved(locale: gb))
        #expect(!TemperatureUnit.celsius.resolved(locale: us))
        #expect(TemperatureUnit.fahrenheit.resolved(locale: gb))
        #expect(TemperatureUnit.from("fahrenheit") == .fahrenheit)
        #expect(TemperatureUnit.from("kelvin") == .auto && TemperatureUnit.from("") == .auto)
        #expect(TemperatureUnit.allCases.map(\.label) == ["Automatic", "Celsius (°C)", "Fahrenheit (°F)"])
        #expect(TemperatureUnit.allCases.map(\.rawValue) == ["auto", "celsius", "fahrenheit"])
        #expect(TemperatureUnit.defaultsKey == "clearlist.temperatureUnit")
    }

    @Test func degreesRoundHalfAwayFromZero() {
        #expect(TemperatureText.degrees(2.5, fahrenheit: false, locale: gb) == "3°")
        #expect(TemperatureText.degrees(-2.5, fahrenheit: false, locale: gb) == "-3°")
        #expect(TemperatureText.degrees(21.04, fahrenheit: false, locale: gb) == "21°")
        #expect(TemperatureText.degrees(-0.4, fahrenheit: false, locale: gb) == "0°")
        #expect(TemperatureText.degrees(37.0, fahrenheit: true, locale: gb) == "99°")
        #expect(TemperatureText.degrees(-40, fahrenheit: true, locale: gb) == "-40°")
        #expect(TemperatureText.degrees(.nan, fahrenheit: false, locale: gb) == "–°")
        #expect(TemperatureText.degrees(18, fahrenheit: false, locale: Locale(identifier: "ar_EG")) == "١٨°")
    }

    @Test func chipLabelsReadTheWholeDay() {
        let forecast = WeatherDay(date: "2026-11-21", condition: "PartlyCloudy", highC: 18.4, lowC: 11, precipChance: 40, hours: true)
        #expect(WeatherText.dayLabel(forecast, fahrenheit: false, locale: gb)
                == "Saturday 21 November, Partly Cloudy, high 18°, low 11°, 40% chance of rain")
        #expect(WeatherText.dayLabel(forecast, fahrenheit: true, locale: gb)
                == "Saturday 21 November, Partly Cloudy, high 65°, low 52°, 40% chance of rain")
        let typical = WeatherDay(date: "2026-12-02", isTypical: true, condition: "Snowstorm", highC: 3.5, lowC: -2.5,
                                 precipChance: 9, samples: 3)
        #expect(WeatherText.dayLabel(typical, fahrenheit: false, locale: gb)
                == "Wednesday 2 December, Changeable, high 4°, low -3°, typical for this time of year")
        #expect(WeatherText.longDate("2026-11-21", locale: gb) == "Saturday 21 November")
        #expect(WeatherText.shortDay("2026-11-21", locale: gb) == "Sat 21")
        #expect(WeatherText.longDate("not a date", locale: gb) == "not a date")
        #expect(!WeatherText.showsRain(9) && WeatherText.showsRain(10))
        let madrid = TimeZone(identifier: "Europe/Madrid")!
        #expect(WeatherText.hour(utc("2026-11-21T07:00:00Z"), in: madrid, locale: gb) == "08:00")
        #expect(WeatherText.hourID(utc("2026-11-21T07:00:00Z"), in: madrid) == "08")
    }

    // MARK: Store

    @Test func unconfiguredWeatherIsHiddenAndNotAskedAgainUntilRetryAfter() async {
        let stub = WeatherStub([(503, #"{"error":"Weather isn't available yet.","code":"weather_unconfigured","retryAfter":21600}"#)])
        let clock = TestClock(start)
        let defaults = UserDefaults(suiteName: "weather-tests-\(UUID().uuidString)")!
        let store = makeStore(stub, clock: clock, defaults: defaults)
        #expect(store.isAvailable)
        await store.load(barcelona)
        #expect(stub.calls == 1)
        #expect(defaults.double(forKey: WeatherStore.gateKey) == start.addingTimeInterval(21_600).timeIntervalSince1970)
        #expect(!store.isAvailable)
        await store.load(barcelona)
        await store.load(WeatherRequest(latitude: 51.51, longitude: -0.13, timeZoneID: nil, from: "2026-11-08", to: "2026-11-08"))
        #expect(await store.hours(barcelona, date: "2026-11-07") == nil)
        #expect(stub.calls == 1)
        #expect(WeatherStripContent.days(forecast: store.forecast(barcelona), hasMark: true, today: "2026-11-07") == nil)
        // A new store on the same device keeps the gate.
        #expect(!makeStore(stub, clock: clock, defaults: defaults).isAvailable)
        clock.advance(21_601)
        #expect(store.isAvailable)
        await store.load(barcelona)
        #expect(stub.calls == 2)
    }

    @Test func aShortUnavailableHidesTheStripOnlyForItsRetryAfter() async {
        let stub = WeatherStub([(503, #"{"code":"weather_unavailable","retryAfter":120}"#), (200, daysReply([day("2026-11-07")]))])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        await store.load(barcelona)
        clock.advance(119)
        await store.load(barcelona)
        #expect(stub.calls == 1)
        clock.advance(2)
        await store.load(barcelona)
        #expect(stub.calls == 2)
        #expect(store.forecast(barcelona)?.days.count == 1)
    }

    @Test func rateLimitAndFailuresBackOff() async {
        let stub = WeatherStub([(429, #"{"code":"rate_limited","retryAfter":600}"#), (500, #"{"code":"upstream_failed"}"#),
                                (200, daysReply([day("2026-11-07")]))])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        let london = WeatherRequest(latitude: 51.51, longitude: -0.13, timeZoneID: "Europe/London", from: "2026-11-07", to: "2026-11-07")
        await store.load(barcelona)
        #expect(stub.calls == 1)
        // The account's limit holds every request.
        await store.load(london)
        clock.advance(599)
        await store.load(barcelona)
        #expect(stub.calls == 1)
        #expect(store.isAvailable)                        // a rate limit isn't the gate
        clock.advance(2)
        await store.load(barcelona)                       // 500: this request backs off 5 minutes
        #expect(stub.calls == 2)
        await store.load(barcelona)
        #expect(stub.calls == 2)
        await store.load(london)                          // another request isn't held by it
        #expect(stub.calls == 3)
        clock.advance(301)
        await store.load(barcelona)
        #expect(stub.calls == 4)
        #expect(store.forecast(barcelona) != nil)

        // Offline: 5 minutes too.
        stub.offline = true
        let tokyo = WeatherRequest(latitude: 35.68, longitude: 139.65, timeZoneID: "Asia/Tokyo", from: "2026-11-08", to: "2026-11-08")
        await store.load(tokyo)
        await store.load(tokyo)
        #expect(stub.calls == 5)
        stub.offline = false
        clock.advance(301)
        await store.load(tokyo)
        #expect(stub.calls == 6)
    }

    @Test func signedOutDevicesNeverAskForWeather() async {
        let stub = WeatherStub()
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        // A forecast cached while signed in…
        let clock = TestClock(start)
        await makeStore(stub, clock: clock, directory: directory).load(barcelona)
        #expect(stub.calls == 1)
        // …isn't read, shown or refreshed signed out.
        let store = makeStore(stub, clock: clock, signedIn: false, directory: directory)
        await store.load(barcelona)
        #expect(await store.hours(barcelona, date: "2026-11-07") == nil)
        #expect(store.forecast(barcelona) == nil)
        #expect(stub.calls == 1)
    }

    @Test func concurrentLoadsFetchOnce() async {
        let stub = WeatherStub()
        stub.delay = .milliseconds(50)
        let store = makeStore(stub, clock: TestClock(start))
        async let first: Void = store.load(barcelona)
        async let second: Void = store.load(barcelona)
        async let third: Void = store.load(barcelona)
        _ = await (first, second, third)
        #expect(stub.calls == 1)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-07"])
        #expect(stub.bodies.first?["from"] as? String == "2026-11-07")
    }

    @Test func forecastsAreFreshForTheirExpiryAndShownForTwoDays() async {
        let stub = WeatherStub([(200, daysReply([day("2026-11-07"), day("2026-11-08"), day("2026-11-10")], expiresIn: "3600"))])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        #expect(store.forecast(barcelona) == nil)
        await store.load(barcelona)
        #expect(stub.calls == 1)
        clock.advance(3599)
        await store.load(barcelona)
        #expect(stub.calls == 1)
        clock.advance(1)
        await store.load(barcelona)                       // stale: asked again
        #expect(stub.calls == 2)
        let fetched = clock.now

        // Offline from here: the last forecast keeps showing for 48 hours, without past days.
        stub.offline = true
        clock.advance(14 * 3600)                          // 8 November, 01:00 in Barcelona
        await store.load(barcelona)
        #expect(stub.calls == 3)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-08", "2026-11-10"])
        #expect(store.today(for: barcelona) == "2026-11-08")
        clock.now = fetched.addingTimeInterval(48 * 3600 - 1)
        #expect(store.forecast(barcelona) != nil)
        clock.now = fetched.addingTimeInterval(48 * 3600)
        #expect(store.forecast(barcelona) == nil)
    }

    @Test func diskCacheRoundTripsAndPrunes() async throws {
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let forecast = WeatherForecast(tz: "Europe/Madrid",
                                       days: [WeatherDay(date: "2026-11-07", condition: "Clear", highC: 20, lowC: 12, precipChance: 0, hours: true),
                                              WeatherDay(date: "2026-12-02", isTypical: true, condition: "Rain", highC: 14, lowC: 7,
                                                         precipChance: 67, samples: 3)],
                                       attribution: apple, expiresIn: 10_800)
        let entry = WeatherCache.Entry(key: barcelona.cacheKey, fetchedAt: start.addingTimeInterval(0.6), forecast: forecast)
        WeatherCache.write(entry, in: directory)
        #expect(WeatherCache.read(barcelona.cacheKey, in: directory) == entry)
        #expect(WeatherCache.read("another key", in: directory) == nil)
        #expect(entry.fetchedDate == start)

        // The file is the reply's JSON (Android writes the same).
        let file = try Data(contentsOf: WeatherCache.fileURL(barcelona.cacheKey, in: directory))
        let object = try #require(try JSONSerialization.jsonObject(with: file) as? [String: Any])
        #expect(object["v"] as? Int == 1 && object["key"] as? String == barcelona.cacheKey)
        let days = try #require((object["forecast"] as? [String: Any])?["days"] as? [[String: Any]])
        #expect(days.map { $0["kind"] as? String } == ["forecast", "typical"])
        #expect(WeatherCache.fileURL(barcelona.cacheKey, in: directory).lastPathComponent == WeatherCache.hash(barcelona.cacheKey) + ".json")

        // A store reads the file before asking: a fresh one needs no call.
        let stub = WeatherStub()
        let store = makeStore(stub, clock: TestClock(start.addingTimeInterval(60)), directory: directory)
        await store.load(barcelona)
        #expect(stub.calls == 0)
        #expect(store.forecast(barcelona)?.days.count == 2)

        // A file whose attribution isn't Apple's is refused.
        var tampered = entry
        tampered.key = "tampered"
        tampered.forecast.attribution.logoLight = "https://evil.test/assets/branding/x.png"
        WeatherCache.write(tampered, in: directory)
        #expect(WeatherCache.read("tampered", in: directory) == nil)

        // At most `limit` entries, the oldest pruned first; marks aren't counted.
        WeatherCache.writeMark(png, for: lightMark, in: directory)
        for n in 0..<5 {
            WeatherCache.write(WeatherCache.Entry(key: "k\(n)", fetchedAt: start.addingTimeInterval(Double(n) * 60), forecast: forecast),
                               in: directory, limit: 3)
        }
        let kept = (0..<5).filter { WeatherCache.read("k\($0)", in: directory) != nil }
        #expect(kept == [2, 3, 4])
        #expect(WeatherCache.readMark(lightMark, in: directory)?.data == png)
    }

    @Test func hoursAreAskedForOneDayAndKeptForThreeHours() async {
        let hours = #"""
        {"tz":"Europe/Madrid","date":"2026-11-08","hours":[
         {"time":"2026-11-08T08:00:00Z","condition":"Rain","tempC":12.3,"precipChance":60,"night":false},
         {"time":"later","condition":"Rain","tempC":12.3,"precipChance":60,"night":false},
         {"time":"2026-11-08T09:00:00Z","condition":"Rain","tempC":212,"precipChance":60,"night":false},
         {"time":"2026-11-08T05:00:00Z","condition":"Clear","tempC":9,"precipChance":0,"night":true}],
         \#(attributionJSON)}
        """#
        guard case .hours(let rows, let attribution) = WeatherReplies.hours(status: 200, data: Data(hours.utf8)) else {
            Issue.record("expected hours"); return
        }
        #expect(rows == [WeatherHour(time: utc("2026-11-08T05:00:00Z"), condition: "Clear", tempC: 9, precipChance: 0, night: true),
                         WeatherHour(time: utc("2026-11-08T08:00:00Z"), condition: "Rain", tempC: 12.3, precipChance: 60, night: false)])
        #expect(attribution == apple)

        let stub = WeatherStub([(200, hours)])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        #expect(await store.hours(barcelona, date: "2026-11-08")?.count == 2)
        #expect(stub.bodies.first?["op"] as? String == "hours" && stub.bodies.first?["date"] as? String == "2026-11-08")
        #expect(stub.bodies.first?["tz"] as? String == "Europe/Madrid")
        clock.advance(3 * 3600 - 1)
        #expect(await store.hours(barcelona, date: "2026-11-08")?.count == 2)
        #expect(stub.calls == 1)
        clock.advance(1)
        _ = await store.hours(barcelona, date: "2026-11-08")
        #expect(stub.calls == 2)
    }

    @Test func stripShowsOnlyWithDaysAndTheMark() {
        let forecast = WeatherForecast(tz: "Europe/Madrid",
                                       days: [WeatherDay(date: "2026-11-06", condition: "Clear", highC: 20, lowC: 12, precipChance: 0),
                                              WeatherDay(date: "2026-11-07", condition: "Rain", highC: 16, lowC: 10, precipChance: 80)],
                                       attribution: apple, expiresIn: 10_800)
        #expect(WeatherStripContent.days(forecast: nil, hasMark: true, today: "2026-11-07") == nil)
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: false, today: "2026-11-07") == nil)
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: true, today: "2026-11-08") == nil)
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: true, today: "2026-11-07")?.map(\.date) == ["2026-11-07"])
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: true, today: "2026-11-01")?.count == 2)
    }

    @Test func marksLoadOnlyFromApplesBrandingPath() async {
        #expect(WeatherMarkLoader.allows(lightMark) && WeatherMarkLoader.allows(darkMark))
        for refused in ["http://weatherkit.apple.com/assets/branding/en/x.png",
                        "https://weatherkit.apple.com.evil.test/assets/branding/x.png",
                        "https://evil.test/assets/branding/x.png",
                        "https://weatherkit.apple.com/assets/branding/../../legal.png",
                        "https://weatherkit.apple.com/assets/branding/x.png?size=9999",
                        "https://weatherkit.apple.com/assets/branding/x.png#a.png",
                        "https://weatherkit.apple.com/assets/branding/x%2e%2e.png",
                        "https://weatherkit.apple.com/assets/branding/x.svg",
                        "https://weatherkit.apple.com/attribution/en.png",
                        "https://weatherkit.apple.com/assets/branding/ x.png", legal] {
            #expect(!WeatherMarkLoader.allows(refused), "\(refused)")
        }
        #expect(WeatherMarkLoader.accepts(status: 200, mimeType: "image/png", expectedLength: 4_000))
        #expect(WeatherMarkLoader.accepts(status: 200, mimeType: "IMAGE/PNG", expectedLength: -1))
        #expect(!WeatherMarkLoader.accepts(status: 302, mimeType: "image/png", expectedLength: 4_000))
        #expect(!WeatherMarkLoader.accepts(status: 200, mimeType: "image/svg+xml", expectedLength: 4_000))
        #expect(!WeatherMarkLoader.accepts(status: 200, mimeType: "image/png", expectedLength: 256 * 1024 + 1))
        #expect(WeatherMarkLoader.isPNG(png) && !WeatherMarkLoader.isPNG(Data("<svg/>".utf8)))
        #expect(await WeatherMarkLoader.data(for: URL(string: "https://evil.test/assets/branding/x.png")!) == nil)

        // The store: never a request for a URL outside the path, one for each mark, kept in memory and on disk.
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let marks = MarkStub()
        let clock = TestClock(start)
        let store = makeStore(WeatherStub(), clock: clock, directory: directory, marks: marks)
        let forged = WeatherAttribution(serviceName: "Apple Weather", logoLight: "https://evil.test/assets/branding/x.png",
                                        logoDark: "https://weatherkit.apple.com/assets/branding/../x.png", legalURL: legal)
        await store.loadMark(forged, dark: false)
        await store.loadMark(forged, dark: true)
        #expect(marks.urls.isEmpty && store.mark(forged, dark: false) == nil)
        await store.loadMark(apple, dark: false)
        await store.loadMark(apple, dark: false)
        #expect(marks.urls.map(\.absoluteString) == [lightMark])
        #expect(store.mark(apple, dark: false) == png && store.mark(apple, dark: true) == nil)
        #expect(WeatherCache.readMark(lightMark, in: directory)?.data == png)
        // Refreshed after 30 days; the stored one shows meanwhile.
        clock.advance(30 * 86_400)
        await store.loadMark(apple, dark: false)
        #expect(marks.urls.count == 2)
        // Something that isn't a PNG is never kept.
        marks.data = Data("<svg/>".utf8)
        await store.loadMark(apple, dark: true)
        #expect(store.mark(apple, dark: true) == nil)
        await store.loadMark(apple, dark: true)
        #expect(marks.urls.count == 3)                    // and backs off
        #expect(WeatherCache.readMark(darkMark, in: directory) == nil)

        // Redirects are never followed.
        let request = URLRequest(url: URL(string: "https://example.com")!)
        let response = HTTPURLResponse(url: URL(string: lightMark)!, statusCode: 302, httpVersion: nil, headerFields: nil)!
        var followed: URLRequest? = request
        RefuseRedirects().urlSession(.shared, task: URLSession.shared.dataTask(with: request),
                                     willPerformHTTPRedirection: response, newRequest: request) { followed = $0 }
        #expect(followed == nil)
    }

    // MARK: Packing

    @Test func packingWeatherCategoryComesFromTheForecast() {
        func days(_ highs: Double...) -> [WeatherDay] {
            highs.enumerated().map { WeatherDay(date: "2026-11-\(10 + $0.offset)", condition: "Clear", highC: $0.element, lowC: 0, precipChance: 0) }
        }
        #expect(PackingWeather.category(for: []) == nil)
        #expect(PackingWeather.category(for: days(30)) == .tropical)
        #expect(PackingWeather.category(for: days(29.9)) == .warm)
        #expect(PackingWeather.category(for: days(20)) == .warm)
        #expect(PackingWeather.category(for: days(19.9)) == .mild)
        #expect(PackingWeather.category(for: days(10)) == .mild)
        #expect(PackingWeather.category(for: days(9.9)) == .cold)
        #expect(PackingWeather.category(for: days(0)) == .cold)
        #expect(PackingWeather.category(for: days(-0.1)) == .arctic)
        #expect(PackingWeather.category(for: days(34, 26)) == .tropical)       // the mean, 30
        #expect(PackingWeather.category(for: days(34, 25.8)) == .warm)
        var typical = days(31)[0]
        typical.isTypical = true
        #expect(PackingWeather.category(for: [typical]) == .tropical)
        #expect(!PackingWeather.isRainy(days(20)))
        var wet = days(20)[0]
        wet.precipChance = 50
        #expect(PackingWeather.isRainy([wet]))
    }

    @Test func packingChipsUseTheForecastWhenThereIsOne() {
        let warmAndWet = [WeatherDay(date: "2026-11-20", condition: "Rain", highC: 24, lowC: 15, precipChance: 70)]
        let override = PackingWeather.suggestions(listType: .packing, days: warmAndWet) ?? []
        let warm = PackingListGenerator.weatherItems(for: .warm).map(\.name)
        #expect(override.map(\.name) == warm + ["Umbrella", "Waterproof Jacket"])
        #expect(override.allSatisfy { $0.subcategory == "For the Weather" && $0.isSeasonal })
        // Mild already has an umbrella: it's listed once.
        let mild = PackingWeather.suggestions(listType: .packing, days: [WeatherDay(date: "2026-11-20", condition: "Rain", highC: 14,
                                                                                    lowC: 8, precipChance: 90)]) ?? []
        #expect(mild.filter { $0.name == "Umbrella" }.count == 1)
        #expect(mild.last?.name == "Waterproof Jacket")
        // Only packing lists with weather.
        #expect(PackingWeather.suggestions(listType: .grocery, days: warmAndWet) == nil)
        #expect(PackingWeather.suggestions(listType: .packing, days: nil) == nil)
        #expect(PackingWeather.suggestions(listType: .packing, days: []) == nil)

        // The override replaces the month's seasonal chips and group.
        let chips = SuggestionBankService.chips(for: .packing, excluding: [], customItems: [], seasonalOverride: override)
        #expect(Array(chips.prefix(override.count)).map(\.name) == override.map(\.name))
        #expect(chips.filter(\.isSeasonal).map(\.name) == override.map(\.name))
        let without = SuggestionBankService.chips(for: .packing, excluding: [], customItems: [], seasonalOverride: [])
        #expect(without.filter(\.isSeasonal).isEmpty)
        let sections = SuggestionBankService.allItems(for: .packing, seasonalOverride: override)
        #expect(sections.first?.subcategory == "For the Weather")
        #expect(sections.first?.items.map(\.name) == override.map(\.name))
        #expect(!sections.contains { $0.subcategory == "Seasonal" })
        // Without one, nothing changes.
        #expect(SuggestionBankService.allItems(for: .packing).map(\.subcategory)
                == SuggestionBankService.allItems(for: .packing, seasonalOverride: nil).map(\.subcategory))
        #expect(!SuggestionBankService.allItems(for: .packing).contains { $0.subcategory == "For the Weather" })
    }

    @Test func aPackingListsChipsFollowItsPlacesForecast() async throws {
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventDate = utc("2026-11-20T09:00:00Z")
        list.place = Place(name: "Barcelona", latitude: 41.3874, longitude: 2.1686, timeZoneID: "Europe/Madrid")
        list.eventPlace = "Barcelona"
        let request = try #require(WeatherRequest.forList(list, now: start))
        let stub = WeatherStub([(200, daysReply([day("2026-11-20", high: 31, rain: 60)]))])
        let store = makeStore(stub, clock: TestClock(start))
        #expect(PackingWeather.suggestions(for: list, store: store, now: start) == nil)      // nothing loaded: nothing changes
        await store.load(request)
        // The forecast alone isn't enough: the strip is hidden until Apple's mark has loaded, and so are the chips.
        #expect(PackingWeather.suggestions(for: list, store: store, now: start) == nil)
        let attribution = try #require(store.forecast(request)?.attribution)
        await store.loadMark(attribution, dark: false)
        #expect(PackingWeather.suggestions(for: list, store: store, now: start, dark: true) == nil)   // the other appearance's mark
        let override = try #require(PackingWeather.suggestions(for: list, store: store, now: start))
        #expect(override.map(\.name) == PackingListGenerator.weatherItems(for: .tropical).map(\.name) + PackingWeather.rainItems)
        list.listType = .grocery
        #expect(PackingWeather.suggestions(for: list, store: store, now: start) == nil)
        list.listType = .packing
        list.eventPlace = "Barcelona, Spain"                     // an older build's edit: no place, no weather
        #expect(PackingWeather.suggestions(for: list, store: store, now: start) == nil)
    }
    // MARK: Offline: retention and "Updated" (M9b §3.5)

    /// Forecast days on the 7th and 9th, typical days on the 20th and 25th, fetched at `start` (7 November 10:00 UTC).
    private func mixedReply() -> String {
        daysReply([day("2026-11-07"), day("2026-11-09"), day("2026-11-20", kind: "typical", extra: #","samples":3"#),
                   day("2026-11-25", kind: "typical", extra: #","samples":3"#)])
    }

    @Test func typicalDaysShowForThirtyDays() async {
        let stub = WeatherStub([(200, mixedReply())])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        await store.load(barcelona)
        stub.offline = true
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-07", "2026-11-09", "2026-11-20", "2026-11-25"])
        // Three days on: the forecast days are over 48 hours old, the typical ones stay.
        clock.now = start.addingTimeInterval(3 * 86_400)
        await store.load(barcelona)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-20", "2026-11-25"])
        #expect(store.forecast(barcelona)?.days.allSatisfy(\.isTypical) == true)
        // 29 days 23 hours on: inside the 30 days, but every typical day is a past date by then.
        clock.now = start.addingTimeInterval(30 * 86_400 - 3600)
        #expect(store.forecast(barcelona) == nil, "typical days before today are dropped, and none are left")
        // A day's typical value is shown until its date passes.
        clock.now = start.addingTimeInterval(10 * 86_400)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-20", "2026-11-25"])
        clock.now = start.addingTimeInterval(15 * 86_400)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-25"], "the 20th is behind")
        // Thirty days after the fetch nothing shows, whatever dates are left.
        let long = WeatherStub([(200, daysReply([day("2026-12-20", kind: "typical", extra: #","samples":3"#)]))])
        let longClock = TestClock(start)
        let longStore = makeStore(long, clock: longClock)
        await longStore.load(barcelona)
        longClock.now = start.addingTimeInterval(30 * 86_400 - 1)
        #expect(longStore.forecast(barcelona)?.days.map(\.date) == ["2026-12-20"])
        longClock.now = start.addingTimeInterval(30 * 86_400)
        #expect(longStore.forecast(barcelona) == nil)
    }

    @Test func forecastDaysHideAfter48Hours() async {
        let stub = WeatherStub([(200, mixedReply())])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        await store.load(barcelona)
        stub.offline = true
        clock.now = start.addingTimeInterval(48 * 3600 - 1)
        #expect(store.forecast(barcelona)?.days.filter { !$0.isTypical }.map(\.date) == ["2026-11-09"], "kept until 48 hours")
        clock.now = start.addingTimeInterval(48 * 3600)
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-20", "2026-11-25"])
        // A reply with no typical days has nothing left at 48 hours.
        let plain = WeatherStub([(200, daysReply([day("2026-11-09"), day("2026-11-10")]))])
        let plainClock = TestClock(start)
        let plainStore = makeStore(plain, clock: plainClock)
        await plainStore.load(barcelona)
        plainClock.now = start.addingTimeInterval(48 * 3600)
        #expect(plainStore.forecast(barcelona) == nil)
    }

    @Test func staleWeatherIsKeptWhenAFetchFailsOffline() async {
        let stub = WeatherStub([(200, mixedReply())])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        await store.load(barcelona)
        let fetched = clock.now
        stub.offline = true
        clock.advance(30 * 3600)                           // a day and a half on, long past its 3 hours
        await store.load(barcelona)
        #expect(stub.calls == 2, "it asked, and the failure kept the last good reply")
        #expect(store.forecast(barcelona)?.days.map(\.date) == ["2026-11-09", "2026-11-20", "2026-11-25"])
        #expect(store.updatedAt(barcelona) == fetched)
        // A new store on the same cache directory (a relaunch offline) shows it too.
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let online = WeatherStub([(200, mixedReply())])
        let writerClock = TestClock(start)
        await makeStore(online, clock: writerClock, directory: directory).load(barcelona)
        let offline = WeatherStub([(200, mixedReply())])
        offline.offline = true
        let readerClock = TestClock(start.addingTimeInterval(30 * 3600))
        let reader = makeStore(offline, clock: readerClock, directory: directory)
        await reader.load(barcelona)
        #expect(reader.forecast(barcelona)?.days.map(\.date) == ["2026-11-09", "2026-11-20", "2026-11-25"])
        #expect(reader.updatedAt(barcelona) == start)
    }

    @Test func updatedAtOnlyWhenStale() async {
        let stub = WeatherStub([(200, mixedReply())])
        let clock = TestClock(start)
        let store = makeStore(stub, clock: clock)
        #expect(store.updatedAt(barcelona) == nil, "nothing loaded")
        await store.load(barcelona)
        #expect(store.updatedAt(barcelona) == nil, "fresh")
        clock.advance(10_799)
        #expect(store.updatedAt(barcelona) == nil, "still fresh")
        clock.advance(1)
        #expect(store.updatedAt(barcelona) == start, "past its expiry: when it was fetched")
        // Online again: the refresh replaces the reply and the label goes.
        await store.load(barcelona)
        #expect(stub.calls == 2)
        #expect(store.updatedAt(barcelona) == nil)
        #expect(store.forecast(barcelona) != nil)
        // Not shown (30 days on): no label either.
        stub.offline = true
        clock.advance(31 * 86_400)
        #expect(store.forecast(barcelona) == nil && store.updatedAt(barcelona) == nil)
        // Signed out: nothing.
        let signedOut = makeStore(WeatherStub(), clock: TestClock(start), signedIn: false)
        #expect(signedOut.updatedAt(barcelona) == nil)
    }

    @Test func updatedLabelTodayAndEarlier() {
        let london = TimeZone(identifier: "Europe/London")!
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!
        let fetched = utc("2026-11-12T14:05:00Z")
        let sameDay = utc("2026-11-12T20:00:00Z")
        #expect(WeatherText.updated(fetched, now: sameDay, deviceZone: london, locale: gb) == "Updated 14:05")
        #expect(WeatherText.updatedSpoken(fetched, now: sameDay, deviceZone: london, locale: gb) == ", updated 14:05")
        // The day is the phone's: 14:05 in London is already the 12th evening in Tokyo, and "now" is the 13th there.
        let nextDayInTokyo = utc("2026-11-12T20:00:00Z")
        #expect(WeatherText.updated(fetched, now: nextDayInTokyo, deviceZone: tokyo, locale: gb) == "Updated Thu 12 Nov")
        // Earlier days read as a date.
        let later = utc("2026-11-14T09:00:00Z")
        #expect(WeatherText.updated(fetched, now: later, deviceZone: london, locale: gb) == "Updated Thu 12 Nov")
        #expect(WeatherText.updatedSpoken(fetched, now: later, deviceZone: london, locale: gb) == ", updated Thu 12 Nov")
    }
}
