//
//  UtilitiesUITestSeeds.swift
//  Clearlist
//
//  Debug builds only: canned places and weather for the UI tests, so they never reach MapKit's
//  servers or ours.
//    -clearlist.uiTestSeedPlaces YES              the place picker searches a fixed list
//    -clearlist.uiTestSeedWeather forecast        the weather function answers a made-up forecast
//    -clearlist.uiTestSeedWeather unconfigured    ... or "not available" (a 503), so the strip hides
//    -clearlist.uiTestSeedWeather stale           a forecast fetched 30 hours ago, and every fetch fails as offline
//    -clearlist.uiTestSeedTravel stale            travel times fetched 30 hours ago, and every request fails
//    -clearlist.uiTestSeedTravel none             the stub times, with lunch ending elsewhere (no gap after it)
//  `-ClearlistGallery weather` (UtilitiesStyleGallery.swift) gives the gallery list a London trip.
//

#if DEBUG
import CoreGraphics
import Foundation
import ImageIO

enum UITestPlaceSeed {
    static let launchKey = "clearlist.uiTestSeedPlaces"
    static var isOn: Bool { UserDefaults.standard.bool(forKey: launchKey) }

    /// What the canned search knows: a title and subtitle (suggestions) and the place they resolve to.
    static let places: [(title: String, subtitle: String, place: Place)] = [
        ("Sagrada Família", "Carrer de Mallorca, 401, Barcelona, Spain",
         Place(name: "Sagrada Família", address: "Carrer de Mallorca, 401, Barcelona, Spain",
               latitude: 41.403629, longitude: 2.174356, appleMapsID: "I63802885C0D1C4CF", timeZoneID: "Europe/Madrid")),
        ("Sagrada Família Metro", "Barcelona, Spain",
         Place(name: "Sagrada Família Metro", address: "Barcelona, Spain",
               latitude: 41.404, longitude: 2.175, appleMapsID: nil, timeZoneID: "Europe/Madrid")),
        // A Paris hotel, for a stay that finds the seeded trip's Paris stop (F6, docs/plans/designs/F6-stay-finds-its-leg.md).
        ("Hôtel Plaza Athénée", "25 Avenue Montaigne, 75008 Paris, France",
         Place(name: "Hôtel Plaza Athénée", address: "25 Avenue Montaigne, 75008 Paris, France",
               latitude: 48.8662, longitude: 2.3046, appleMapsID: nil, timeZoneID: "Europe/Paris")),
    ]

    @MainActor final class Completer: PlaceCompleting {
        var onResults: (([PlaceCompletion]) -> Void)?
        var onFailure: (() -> Void)?

        func search(_ fragment: String, near: TravelPoint?) {
            let found = UITestPlaceSeed.places.filter { $0.title.localizedCaseInsensitiveContains(fragment) }
            onResults?(found.map { PlaceCompletion(title: $0.title, subtitle: $0.subtitle) })
        }

        func cancel() {}

        func resolve(_ completion: PlaceCompletion) async -> Place? {
            UITestPlaceSeed.places.first { $0.title == completion.title }?.place
        }
    }
}

/// `-clearlist.uiTestSeedTravel stub` (with the trip seed): the trip's plans get places, a dinner joins the second day,
/// travel times come from a stub (no MapKit) and the store's clock stands at 08:00 on the trip's first day, so
/// "Leave by" shows.
enum UITestTravelSeed {
    static let launchKey = "clearlist.uiTestSeedTravel"
    static var mode: String? { UserDefaults.standard.string(forKey: launchKey) }
    static var isOn: Bool { ["stub", "none", "stale"].contains(mode) }
    /// `none`: the trip seed makes lunch end elsewhere (`travelModeToNext == "none"`).
    static var isNone: Bool { mode == "none" }
    static var isStale: Bool { mode == "stale" }

    /// Every request fails, as it does offline.
    struct OfflineProvider: TravelETAProviding {
        func eta(for request: TravelRequest) async throws -> TravelETA? { throw TravelETAError.failed }
    }

    /// Walking, driving and transit times from the straight-line distance, so the same pair always gives the same
    /// answer: walk 1.34 m/s; drive 6.7 m/s + 2 min; transit 5.5 m/s + 5 min.
    struct StubProvider: TravelETAProviding {
        static func meters(_ a: TravelPoint, _ b: TravelPoint) -> Int { Int(StubProvider().distance(a, b).rounded()) }

        func eta(for request: TravelRequest) async throws -> TravelETA? {
            let meters = distance(request.from, request.to)
            let seconds: Double
            switch request.mode {
            case .walk: seconds = meters / 1.34
            case .drive: seconds = meters / 6.7 + 120
            case .transit: seconds = meters / 5.5 + 300
            }
            return TravelETA(seconds: Int(seconds.rounded()), meters: Int(meters.rounded()))
        }

        private func distance(_ a: TravelPoint, _ b: TravelPoint) -> Double {
            let radius = 6_371_000.0
            let dLat = (b.lat - a.lat) * .pi / 180, dLng = (b.lng - a.lng) * .pi / 180
            let h = sin(dLat / 2) * sin(dLat / 2) + cos(a.lat * .pi / 180) * cos(b.lat * .pi / 180) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * radius * asin(min(1, h.squareRoot()))
        }
    }

    @MainActor static func store() -> TravelETAStore? {
        guard isOn else { return nil }
        if isStale { return staleStore() }
        let zone = TimeZone(identifier: "Europe/London") ?? .current
        let today = TripTime.localDate(Date(), zone: zone)
        let first = TripTime.addingDays(UITestTripSeed.firstDayOffset, to: today) ?? today
        let base = TripTime.instant(day: first, minute: 480, zone: zone) ?? Date()
        let launched = Date()
        return TravelETAStore(provider: StubProvider(), cache: TravelCache(directory: nil),
                              now: { base.addingTimeInterval(Date().timeIntervalSince(launched)) })
    }
}

extension UITestTravelSeed {
    /// The seed trip's walking times as they were 30 hours ago (older than the day they stay fresh for, so they show
    /// greyed), with the provider failing: a phone that was online yesterday and isn't now.
    @MainActor fileprivate static func staleStore() -> TravelETAStore {
        let cache = TravelCache(directory: nil)
        let zone = TimeZone(identifier: "Europe/London") ?? .current
        let stored = TripTime.epoch(Date()) - 30 * 3_600
        for (from, to) in UITestTripSeed.travelPairs {
            let key = TravelKey.key(from: from, to: to, mode: .walk, departure: nil, zone: zone)
            let meters = StubProvider.meters(from, to)
            cache.put(key, TravelETA(seconds: Int((Double(meters) / 1.34).rounded()), meters: meters), now: stored)
        }
        return TravelETAStore(provider: OfflineProvider(), cache: cache)
    }
}

enum UITestWeatherSeed {
    static let launchKey = "clearlist.uiTestSeedWeather"
    /// The zone of the gallery's London trip.
    static let zone = "Europe/London"
    /// Forecast days from today; later days are "typical".
    static let forecastDays = 10

    /// The seeded store, or nil without the launch argument.
    @MainActor static func store(arguments: [String] = ProcessInfo.processInfo.arguments) -> WeatherStore? {
        guard let index = arguments.firstIndex(of: "-\(launchKey)"), index + 1 < arguments.count else { return nil }
        let mode = arguments[index + 1]
        guard mode == "forecast" || mode == "unconfigured" || mode == "stale" else { return nil }
        // A gate left by an earlier launch must not hide this one's strip.
        let suite = "clearlist.uitest.weather"
        UserDefaults.standard.removePersistentDomain(forName: suite)
        let defaults = UserDefaults(suiteName: suite) ?? .standard
        let store = WeatherStore(
            fetch: { _, body in
                if mode == "stale" { throw URLError(.notConnectedToInternet) }
                if mode == "unconfigured" {
                    return (503, Data(#"{"code":"weather_unconfigured","retryAfter":21600}"#.utf8))
                }
                return (200, reply(for: body))
            },
            isSignedIn: { true },
            directory: nil,
            defaults: defaults,
            now: { Date() },
            markFetch: { _ in markPNG() }
        )
        if mode == "stale" {
            // A forecast fetched 30 hours ago (its 3 hours of freshness are long gone), as the cache would hold it.
            let fetchedAt = Date().addingTimeInterval(-30 * 3_600)
            store.debugSeed = { request in
                guard case .forecast(let forecast) = WeatherReplies.days(status: 200, data: reply(for: request.body)) else { return nil }
                return WeatherStore.Reply(forecast: forecast, fetchedAt: fetchedAt)
            }
        }
        return store
    }

    private static let attribution: [String: Any] = [
        "serviceName": "Apple Weather",
        "logoLight": "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_light.png",
        "logoDark": "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_dark.png",
        "legalURL": "https://weatherkit.apple.com/legal-attribution.html",
    ]

    private static let conditions = ["Clear", "PartlyCloudy", "Rain", "Cloudy", "SunShowers"]

    private static func reply(for body: [String: Any]) -> Data {
        let object: [String: Any]
        if (body["op"] as? String) == "hours", let date = body["date"] as? String {
            object = ["hours": hours(on: date), "attribution": attribution]
        } else {
            object = ["tz": zone, "days": days(from: body["from"] as? String ?? "", to: body["to"] as? String ?? ""),
                      "attribution": attribution, "expiresIn": 10_800]
        }
        return (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
    }

    private static func days(from: String, to: String) -> [[String: Any]] {
        guard let first = WeatherText.noon(from), let last = WeatherText.noon(to),
              let zone = TimeZone(identifier: zone) else { return [] }
        let today = WeatherText.noon(EventRange.localDate(Date(), in: zone)) ?? first
        let calendar = EventRange.gregorian(.gmt)
        var rows: [[String: Any]] = []
        var day = first
        while day <= last && rows.count < WeatherRequest.maxDays {
            let ahead = calendar.dateComponents([.day], from: today, to: day).day ?? 0
            let date = EventRange.localDate(day, in: .gmt)
            let typical = ahead >= forecastDays
            var row: [String: Any] = [
                "date": date, "kind": typical ? "typical" : "forecast", "condition": conditions[abs(ahead) % conditions.count],
                "highC": 14 + Double(abs(ahead) % 5), "lowC": 8.0, "precipChance": (abs(ahead) % 4) * 20,
            ]
            if typical { row["samples"] = 3 } else { row["hours"] = true }
            rows.append(row)
            guard let next = calendar.date(byAdding: .day, value: 1, to: day) else { break }
            day = next
        }
        return rows
    }

    private static func hours(on date: String) -> [[String: Any]] {
        guard let noon = WeatherText.noon(date), let zone = TimeZone(identifier: zone) else { return [] }
        let utc = EventRange.gregorian(.gmt)
        let local = EventRange.gregorian(zone)
        let parts = utc.dateComponents([.year, .month, .day], from: noon)
        return (6...22).compactMap { hour in
            var components = parts
            components.hour = hour
            guard let time = local.date(from: components) else { return nil }
            return ["time": time.formatted(Date.ISO8601FormatStyle()), "condition": hour >= 19 ? "Clear" : "PartlyCloudy",
                    "tempC": 10.0 + Double(hour % 7), "precipChance": hour % 3 == 0 ? 40 : 0, "night": hour >= 19]
        }
    }

    /// A stand-in for Apple's mark: a dark pill, 112 by 28.
    static func markPNG() -> Data? {
        let width = 112, height = 28
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.setFillColor(red: 0.35, green: 0.35, blue: 0.4, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        guard let image = context.makeImage() else { return nil }
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, "public.png" as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, nil)
        return CGImageDestinationFinalize(destination) ? data as Data : nil
    }
}
#endif
