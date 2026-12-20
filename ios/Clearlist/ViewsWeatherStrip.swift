//
//  ViewsWeatherStrip.swift
//  Clearlist
//
//  The list header's weather (holiday plan M4, docs/plans/designs/M4-places-weather.md §4.4): a strip
//  of day chips under the event card, Apple's attribution under it, and a sheet for one day's hours.
//  The strip is quiet: while loading, signed out, unconfigured, rate limited, offline without a cache
//  or without Apple's mark, nothing shows at all.
//

import ImageIO
import SwiftUI

// MARK: - Strip

struct WeatherStrip: View {
    let request: WeatherRequest
    let placeName: String
    let accentColor: Color
    let onSelect: (WeatherDay) -> Void

    @AppStorage("clearlist.temperatureUnit") private var temperatureUnitRaw = "auto"
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.deviceZone) private var deviceZone
    @ScaledMetric(relativeTo: .footnote) private var updatedFont: CGFloat = 13

    private var store: WeatherStore { .shared }

    /// What `.task` reloads for: a new request, or the other appearance's mark.
    private struct LoadKey: Hashable {
        let request: WeatherRequest
        let dark: Bool
    }

    var body: some View {
        let dark = colorScheme == .dark
        let forecast = store.forecast(request)
        let hasMark = forecast.map { store.mark($0.attribution, dark: dark) != nil } ?? false
        let days = WeatherStripContent.days(forecast: forecast, hasMark: hasMark, today: store.today(for: request))
        let fahrenheit = TemperatureUnit.from(temperatureUnitRaw).resolved()
        let updated = store.updatedAt(request)
        VStack(spacing: 0) {
            // Always present, so the load runs while the strip is hidden.
            Color.clear.frame(height: 0)
                .task(id: LoadKey(request: request, dark: dark)) {
                    await store.load(request)
                    if let attribution = store.forecast(request)?.attribution {
                        await store.loadMark(attribution, dark: dark)
                    }
                }
            if let days, let forecast {
                VStack(alignment: .leading, spacing: 6) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(alignment: .top, spacing: 8) {
                            ForEach(days) { day in
                                WeatherChip(day: day, fahrenheit: fahrenheit, accentColor: accentColor) { onSelect(day) }
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityLabel("Weather for \(placeName)"
                        + (updated.map { WeatherText.updatedSpoken($0, now: Date(), deviceZone: deviceZone) } ?? ""))
                    .accessibilityIdentifier("weather-strip")
                    WeatherAttributionRow(attribution: forecast.attribution)
                    if let updated {
                        Text(verbatim: WeatherText.updated(updated, now: Date(), deviceZone: deviceZone))
                            .font(.app(size: updatedFont))
                            .foregroundStyle(Theme.current.textTertiary)
                            .padding(.horizontal, 16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("weather-updated")
                    }
                }
                .padding(.top, 8)
                .transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: days != nil)
    }
}

// MARK: - Chip

extension RainInk {
    static var color: Color { Color(light: hex(dark: false), dark: hex(dark: true)) }
}

struct WeatherChip: View {
    let day: WeatherDay
    let fahrenheit: Bool
    let accentColor: Color
    let action: () -> Void

    @ScaledMetric(relativeTo: .caption) private var dayFont: CGFloat = 12
    @ScaledMetric(relativeTo: .title3) private var symbolFont: CGFloat = 22
    @ScaledMetric(relativeTo: .footnote) private var tempFont: CGFloat = 13
    @ScaledMetric(relativeTo: .caption2) private var rainFont: CGFloat = 11
    @ScaledMetric(relativeTo: .caption2) private var dropFont: CGFloat = 9
    @ScaledMetric(relativeTo: .caption) private var badgeFont: CGFloat = 12
    @ScaledMetric(relativeTo: .body) private var minWidth: CGFloat = 64

    var body: some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Text(WeatherText.shortDay(day.date))
                    .font(.app(size: dayFont, weight: .semibold))
                    .foregroundStyle(.secondary)
                Image(systemName: WeatherConditions.symbol(day.condition))
                    .weatherGlyph()
                    .font(.app(size: symbolFont))
                    .frame(height: symbolFont * 1.3)
                Text("\(TemperatureText.degrees(day.highC, fahrenheit: fahrenheit)) / \(TemperatureText.degrees(day.lowC, fahrenheit: fahrenheit))")
                    .font(.app(size: tempFont, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                if WeatherText.showsRain(day.precipChance) {
                    HStack(spacing: 2) {
                        Image(systemName: WeatherConditions.rainSymbol)
                            .font(.app(size: dropFont))
                        Text("\(day.precipChance)%")
                            .font(.app(size: rainFont))
                    }
                    .foregroundStyle(RainInk.color)
                } else {
                    // Keeps the chips level.
                    Text(" ").font(.app(size: rainFont)).hidden()
                }
                if day.isTypical {
                    Text("Typical")
                        .font(.app(size: badgeFont, weight: .medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.systemFill, in: Capsule())
                }
            }
            .frame(minWidth: minWidth)
            .padding(8)
            .background(accentColor.opacity(0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .fixedSize()
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(WeatherText.dayLabel(day, fahrenheit: fahrenheit))
        .accessibilityHint("Shows the day's weather")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("weather-day-\(day.date)")
    }
}

// MARK: - Attribution

/// Apple's Weather mark and the "Other data sources" link (their attribution rules).
struct WeatherAttributionRow: View {
    let attribution: WeatherAttribution

    @Environment(\.colorScheme) private var colorScheme
    @ScaledMetric(relativeTo: .caption2) private var textFont: CGFloat = 11
    @ScaledMetric(relativeTo: .caption2) private var markHeight: CGFloat = 14
    @State private var link: LinkTarget?

    var body: some View {
        let mark = WeatherStore.shared.mark(attribution, dark: colorScheme == .dark).flatMap { WeatherMarkImage.image($0) }
        VStack(alignment: .leading, spacing: 2) {
            Button {
                if let url = URL(string: attribution.legalURL) { link = LinkTarget(url: url) }
            } label: {
                HStack(spacing: 6) {
                    if let mark {
                        mark.resizable().scaledToFit().frame(height: markHeight)
                    } else {
                        Text(attribution.serviceName).font(.app(size: textFont))
                    }
                    Text("Other data sources")
                        .font(.app(size: textFont))
                        .underline()
                }
                .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(attribution.serviceName). Other data sources")
            .accessibilityAddTraits(.isLink)
            .accessibilityIdentifier("weather-attribution")
        }
        .padding(.horizontal, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .linkPresenter($link)
    }
}

enum WeatherCredits {
    /// The server's time-zone boundaries are OpenStreetMap data (ODbL, via timezone-boundary-builder): credited
    /// in Settings ▸ About ▸ Credits (Addendum 4). Android: the licences screen.
    static let timeZoneData = "Time-zone data © OpenStreetMap contributors (ODbL)"
}

/// A cached PNG as an image, without UIKit.
enum WeatherMarkImage {
    static func image(_ data: Data) -> Image? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let cgImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        return Image(decorative: cgImage, scale: 3)
    }
}

// MARK: - Day sheet

/// One day: the header, its hours (forecast days only), and the attribution.
struct WeatherDaySheet: View {
    let day: WeatherDay
    let request: WeatherRequest
    let placeName: String

    @AppStorage("clearlist.temperatureUnit") private var temperatureUnitRaw = "auto"
    @Environment(\.dismiss) private var dismiss
    @ScaledMetric(relativeTo: .largeTitle) private var symbolFont: CGFloat = 44
    @State private var hours: [WeatherHour]?
    @State private var hoursLoaded = false

    private var fahrenheit: Bool { TemperatureUnit.from(temperatureUnitRaw).resolved() }
    private var zone: TimeZone { WeatherStore.shared.forecast(request)?.timeZone ?? request.timeZone }

    var body: some View {
        NavigationStack {
            List {
                Group {
                    header
                    if !day.isTypical { hourly }
                    if let attribution = WeatherStore.shared.forecast(request)?.attribution {
                        Section { WeatherAttributionRow(attribution: attribution).listRowInsets(EdgeInsets()) }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(WeatherText.longDate(day.date))
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
            .task(id: day.date) {
                guard !day.isTypical, day.hours == true else { hoursLoaded = true; return }
                hours = await WeatherStore.shared.hours(request, date: day.date)
                hoursLoaded = true
            }
        }
        .presentationDetents([.medium, .large])
        .accessibilityIdentifier("weather-day-sheet")
    }

    private var header: some View {
        Section {
            VStack(spacing: 6) {
                Image(systemName: WeatherConditions.symbol(day.condition))
                    .weatherGlyph()
                    .font(.app(size: symbolFont))
                    .accessibilityHidden(true)
                Text(WeatherConditions.name(day.condition))
                    .font(.app(.title3, weight: .semibold))
                Text(WeatherSheetText.highLow(day, fahrenheit: fahrenheit))
                    .monospacedDigit()
                if WeatherText.showsRain(day.precipChance) {
                    Text("\(day.precipChance)% chance of rain")
                        .foregroundStyle(RainInk.color)
                }
                if day.isTypical {
                    Text(WeatherSheetText.typicalDetail(samples: day.samples ?? 3))
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
            }
            .frame(maxWidth: .infinity)
            .accessibilityElement(children: .combine)
        }
    }

    private var hourly: some View {
        Section("Hourly") {
            if let hours, !hours.isEmpty {
                ForEach(hours) { hour in
                    HStack(spacing: 12) {
                        Text(WeatherText.hour(hour.time, in: zone))
                            .monospacedDigit()
                        Image(systemName: WeatherConditions.symbol(hour.condition, night: hour.night))
                            .weatherGlyph()
                        Spacer()
                        if WeatherText.showsRain(hour.precipChance) {
                            Text("\(hour.precipChance)%")
                                .font(.app(.footnote))
                                .foregroundStyle(RainInk.color)
                        }
                        Text(TemperatureText.degrees(hour.tempC, fahrenheit: fahrenheit))
                            .monospacedDigit()
                    }
                    .font(.app(.subheadline))
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(WeatherSheetText.hourLabel(hour, in: zone, fahrenheit: fahrenheit))
                    .accessibilityIdentifier("weather-hour-\(WeatherText.hourID(hour.time, in: zone))")
                }
            } else if hoursLoaded {
                Text("Hourly forecast isn't available for this day yet.")
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("weather-hours-unavailable")
            } else {
                ProgressView().frame(maxWidth: .infinity)
            }
        }
    }
}

/// The day sheet's sentences, pure so tests pin them.
enum WeatherSheetText {
    /// "Typical for this time of year, from the same dates in the last 3 years." (one sample: "...last year.")
    static func typicalDetail(samples: Int) -> String {
        if samples == 1 { return "Typical for this time of year, from the same dates last year." }
        return String(AttributedString(
            localized: "Typical for this time of year, from the same dates in the last ^[\(samples) year](inflect: true).").characters)
    }

    /// "High 18° · Low 11°".
    static func highLow(_ day: WeatherDay, fahrenheit: Bool, locale: Locale = .current) -> String {
        "High \(TemperatureText.degrees(day.highC, fahrenheit: fahrenheit, locale: locale)) · Low \(TemperatureText.degrees(day.lowC, fahrenheit: fahrenheit, locale: locale))"
    }

    /// An hourly row read aloud: "14:00, Partly Cloudy, 15°, 40% chance of rain".
    static func hourLabel(_ hour: WeatherHour, in zone: TimeZone, fahrenheit: Bool, locale: Locale = .current) -> String {
        var parts = [WeatherText.hour(hour.time, in: zone, locale: locale), WeatherConditions.name(hour.condition),
                     TemperatureText.degrees(hour.tempC, fahrenheit: fahrenheit, locale: locale)]
        if WeatherText.showsRain(hour.precipChance) { parts.append("\(hour.precipChance)% chance of rain") }
        return parts.joined(separator: ", ")
    }
}
