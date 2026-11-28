//
//  UtilitiesWeather.swift
//  Clearlist
//
//  Weather wording (holiday plan M4, docs/plans/designs/M4-places-weather.md
//  §3.7, §4.3): WeatherKit's condition codes as symbols and names, the
//  Settings ▸ Travel ▸ Temperature choice, degrees, and the strip's dates and
//  labels. Pure values: the network and caches are ServicesWeatherService.swift.
//

import Foundation

/// WeatherKit's 34 condition codes (REST PascalCase) → an SF Symbol (multicolor), its night
/// variant for hourly rows with `night: true`, and a name. Android's `WeatherConditions`
/// (`core/features-logic` Weather.kt) is identical: its `WeatherSourcesTest` parses this table,
/// one entry per line.
nonisolated enum WeatherConditions {
    static let table: [String: (symbol: String, nightSymbol: String?, name: String)] = [
        "Clear": ("sun.max.fill", "moon.stars.fill", "Clear"),
        "MostlyClear": ("sun.max.fill", "cloud.moon.fill", "Mostly Clear"),
        "PartlyCloudy": ("cloud.sun.fill", "cloud.moon.fill", "Partly Cloudy"),
        "MostlyCloudy": ("cloud.fill", nil, "Mostly Cloudy"),
        "Cloudy": ("cloud.fill", nil, "Cloudy"),
        "Foggy": ("cloud.fog.fill", nil, "Foggy"),
        "Haze": ("sun.haze.fill", nil, "Haze"),
        "Smoky": ("smoke.fill", nil, "Smoky"),
        "BlowingDust": ("sun.dust.fill", nil, "Blowing Dust"),
        "Breezy": ("wind", nil, "Breezy"),
        "Windy": ("wind", nil, "Windy"),
        "Drizzle": ("cloud.drizzle.fill", nil, "Drizzle"),
        "Rain": ("cloud.rain.fill", nil, "Rain"),
        "HeavyRain": ("cloud.heavyrain.fill", nil, "Heavy Rain"),
        "SunShowers": ("cloud.sun.rain.fill", nil, "Sun Showers"),
        "IsolatedThunderstorms": ("cloud.sun.bolt.fill", nil, "Isolated Thunderstorms"),
        "ScatteredThunderstorms": ("cloud.bolt.fill", nil, "Scattered Thunderstorms"),
        "Thunderstorms": ("cloud.bolt.rain.fill", nil, "Thunderstorms"),
        "StrongStorms": ("cloud.bolt.rain.fill", nil, "Strong Storms"),
        "Frigid": ("thermometer.snowflake", nil, "Frigid"),
        "Hot": ("thermometer.sun.fill", nil, "Hot"),
        "Hail": ("cloud.hail.fill", nil, "Hail"),
        "Flurries": ("cloud.snow.fill", nil, "Flurries"),
        "SunFlurries": ("sun.snow.fill", nil, "Sun Flurries"),
        "Snow": ("cloud.snow.fill", nil, "Snow"),
        "HeavySnow": ("cloud.snow.fill", nil, "Heavy Snow"),
        "Sleet": ("cloud.sleet.fill", nil, "Sleet"),
        "WintryMix": ("cloud.sleet.fill", nil, "Wintry Mix"),
        "FreezingDrizzle": ("cloud.sleet.fill", nil, "Freezing Drizzle"),
        "FreezingRain": ("cloud.sleet.fill", nil, "Freezing Rain"),
        "BlowingSnow": ("wind.snow", nil, "Blowing Snow"),
        "Blizzard": ("wind.snow", nil, "Blizzard"),
        "Hurricane": ("hurricane", nil, "Hurricane"),
        "TropicalStorm": ("tropicalstorm", nil, "Tropical Storm"),
    ]

    /// Any code not in the table (including "Unknown").
    static let changeable = (symbol: "cloud.sun.fill", nightSymbol: String?.none, name: "Changeable")

    /// The chance-of-rain glyph.
    static let rainSymbol = "drop.fill"

    /// The code's symbol; at night, its night variant when it has one.
    static func symbol(_ code: String, night: Bool = false) -> String {
        let entry = table[code] ?? changeable
        return night ? (entry.nightSymbol ?? entry.symbol) : entry.symbol
    }

    /// The code's name, "Changeable" when unknown.
    static func name(_ code: String) -> String {
        (table[code] ?? changeable).name
    }
}

/// Settings ▸ Travel ▸ Temperature. A local preference, not synced, like the other settings.
/// Android: `TemperatureUnit` (`core/model`) / `AppSetting.TEMPERATURE_UNIT`, same key and raw values.
nonisolated enum TemperatureUnit: String, CaseIterable, Identifiable {
    case auto, celsius, fahrenheit

    /// The UserDefaults key, holding the raw value ("auto" by default). Settings and the weather views
    /// declare the same literal in their AppStorage, as every other setting does (Android's
    /// `IosSettingsSourcesTest` reads them).
    static let defaultsKey = "clearlist.temperatureUnit"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .auto: return "Automatic"
        case .celsius: return "Celsius (°C)"
        case .fahrenheit: return "Fahrenheit (°F)"
        }
    }

    /// Unknown or empty values read as Automatic.
    static func from(_ raw: String) -> TemperatureUnit { TemperatureUnit(rawValue: raw) ?? .auto }

    /// True for Fahrenheit. Automatic follows the locale's weather unit, which includes
    /// Settings ▸ General ▸ Language & Region ▸ Temperature.
    func resolved(locale: Locale = .current) -> Bool {
        switch self {
        case .celsius: return false
        case .fahrenheit: return true
        case .auto: return UnitTemperature(forLocale: locale, usage: .weather) == .fahrenheit
        }
    }
}

nonisolated enum TemperatureText {
    /// "18°": the whole number, rounded half away from zero (Android `sign(x) * floor(abs(x) + 0.5)`),
    /// in the reader's digits. Fahrenheit is `c × 9 / 5 + 32`. Not a number gives "–°".
    static func degrees(_ celsius: Double, fahrenheit: Bool, locale: Locale = .current) -> String {
        let value = fahrenheit ? celsius * 9 / 5 + 32 : celsius
        guard value.isFinite, abs(value) < 1_000_000 else { return "–°" }
        return Int(value.rounded()).formatted(.number.locale(locale)) + "°"
    }
}

/// The rain chance's colour: system blue, darkened (or lifted in dark mode) until it reaches 4.5:1 against a
/// day chip's 10% list-colour fill on any of the app's backgrounds, whatever the list colour.
nonisolated enum RainInk {
    static let minimum = 4.5
    static let lightBlue = "#007AFF", darkBlue = "#0A84FF"
    /// The screens a chip sits on, per appearance.
    static let lightBackgrounds = ["#FFFFFF", "#F2F2F7"]
    static let darkBackgrounds = ["#000000", "#1C1C1E", "#232327", "#2C2C2E"]

    /// Every fill a chip can have: 10% of the lightest or darkest list colour over each background.
    static func fills(dark: Bool) -> [String] {
        (dark ? darkBackgrounds : lightBackgrounds).flatMap { background in
            ["#FFFFFF", "#000000"].map { AccentContrast.composited($0, opacity: 0.10, over: background) }
        }
    }

    static func hex(dark: Bool) -> String {
        AccentContrast.readable(dark ? darkBlue : lightBlue, onAll: fills(dark: dark), minimum: minimum)
    }
}

/// The strip's and day sheet's dates and labels. Dates are the place's local calendar dates
/// ("yyyy-MM-dd"), so they read the same in any zone.
nonisolated enum WeatherText {
    /// A chip's accessibility label: "Saturday 21 November, Partly Cloudy, high 18°, low 11°", then
    /// ", 40% chance of rain" from 10%, then ", typical for this time of year" on a typical day.
    static func dayLabel(_ day: WeatherDay, fahrenheit: Bool, locale: Locale = .current) -> String {
        var parts = [longDate(day.date, locale: locale),
                     WeatherConditions.name(day.condition),
                     "high \(TemperatureText.degrees(day.highC, fahrenheit: fahrenheit, locale: locale))",
                     "low \(TemperatureText.degrees(day.lowC, fahrenheit: fahrenheit, locale: locale))"]
        if showsRain(day.precipChance) { parts.append("\(day.precipChance)% chance of rain") }
        if day.isTypical { parts.append("typical for this time of year") }
        return parts.joined(separator: ", ")
    }

    /// When the forecast was fetched, for the strip's "Updated 14:05": the time when it was today in the phone's zone,
    /// else the date ("Mon 9 Nov").
    static func updatedWhen(_ fetchedAt: Date, now: Date, deviceZone: TimeZone, locale: Locale = .current) -> String {
        let fetchedDay = TripTime.localDate(fetchedAt, zone: deviceZone)
        if fetchedDay == TripTime.localDate(now, zone: deviceZone) { return TripText.time(fetchedAt, zone: deviceZone, locale: locale) }
        return TripText.headerDate(fetchedDay, locale: locale)
    }

    /// "Updated 14:05" (today) or "Updated Mon 9 Nov" (earlier).
    static func updated(_ fetchedAt: Date, now: Date, deviceZone: TimeZone, locale: Locale = .current) -> String {
        "Updated " + updatedWhen(fetchedAt, now: now, deviceZone: deviceZone, locale: locale)
    }

    /// The strip's spoken tail: ", updated 14:05".
    static func updatedSpoken(_ fetchedAt: Date, now: Date, deviceZone: TimeZone, locale: Locale = .current) -> String {
        ", updated " + updatedWhen(fetchedAt, now: now, deviceZone: deviceZone, locale: locale)
    }

    /// Rain chances under 10% aren't shown.
    static func showsRain(_ precipChance: Int) -> Bool { precipChance >= 10 }

    /// "Saturday 21 November", in the reader's locale; the text itself when it isn't a date.
    static func longDate(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.weekday(.wide).day().month(.wide) }
    }

    /// "Sat 21", in the reader's locale.
    static func shortDay(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.weekday(.abbreviated).day() }
    }

    /// An hourly row's time ("08:00", or the locale's form) in the place's zone.
    static func hour(_ time: Date, in timeZone: TimeZone, locale: Locale = .current) -> String {
        let style = Date.FormatStyle(locale: locale, calendar: EventRange.gregorian(timeZone), timeZone: timeZone)
        return time.formatted(style.hour().minute())
    }

    /// The hour in the place's zone as two ASCII digits, for the row's `weather-hour-<HH>` identifier.
    static func hourID(_ time: Date, in timeZone: TimeZone) -> String {
        String(format: "%02d", EventRange.gregorian(timeZone).component(.hour, from: time))
    }

    /// Noon UTC on `day`, or nil when it isn't a real "yyyy-MM-dd" date.
    static func noon(_ day: String) -> Date? {
        let parts = day.split(separator: "-")
        guard day.utf8.count == 10, parts.count == 3,
              let year = Int(parts[0]), let month = Int(parts[1]), let date = Int(parts[2]) else { return nil }
        let calendar = EventRange.gregorian(.gmt)
        let components = DateComponents(year: year, month: month, day: date, hour: 12)
        guard components.isValidDate(in: calendar), let noon = calendar.date(from: components) else { return nil }
        return noon
    }

    private static func format(_ day: String, locale: Locale,
                               _ style: (Date.FormatStyle) -> Date.FormatStyle) -> String {
        guard let noon = noon(day) else { return day }
        return noon.formatted(style(Date.FormatStyle(locale: locale, calendar: EventRange.gregorian(.gmt), timeZone: .gmt)))
    }
}
