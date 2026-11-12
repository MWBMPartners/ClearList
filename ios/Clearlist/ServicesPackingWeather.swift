//
//  ServicesPackingWeather.swift
//  Clearlist
//
//  Packing suggestions from the real forecast (holiday plan M4,
//  docs/plans/designs/M4-places-weather.md §4.6): on a packing list whose
//  event has weather, the month's "Seasonal" chips give way to "For the
//  Weather": PackingListGenerator's items for the forecast's category, plus
//  rain gear when a day looks wet. Generated lists are unchanged (a
//  DetectedTrip has no coordinates).
//

import Foundation

enum PackingWeather {
    /// The chips' and More sheet's group for these suggestions (a data literal, like "Seasonal").
    static let subcategory = "For the Weather"
    /// Added when any day's chance of rain is 50% or more.
    static let rainItems = ["Umbrella", "Waterproof Jacket"]

    /// The category for the days' mean high, forecast and typical alike: from 30 °C tropical, from 20
    /// warm, from 10 mild, from 0 cold, else arctic. Nil without days.
    static func category(for days: [WeatherDay]) -> WeatherCategory? {
        let highs = days.map(\.highC).filter(\.isFinite)
        guard !highs.isEmpty else { return nil }
        let mean = highs.reduce(0, +) / Double(highs.count)
        switch mean {
        case 30...: return .tropical
        case 20..<30: return .warm
        case 10..<20: return .mild
        case 0..<10: return .cold
        default: return .arctic
        }
    }

    /// Any day with a 50% chance of rain or more.
    static func isRainy(_ days: [WeatherDay]) -> Bool {
        days.contains { $0.precipChance >= 50 }
    }

    /// The seasonal override for a list's chips (`SuggestionBankService.chips(seasonalOverride:)`):
    /// nil unless it's a packing list with weather. Each item is in "For the Weather", seasonal, once.
    static func suggestions(listType: ListType, days: [WeatherDay]?) -> [SuggestionBankItem]? {
        guard listType == .packing, let days, let category = category(for: days) else { return nil }
        var names = PackingListGenerator.weatherItems(for: category).map(\.name)
        if isRainy(days) { names += rainItems }
        var seen: Set<String> = []
        return names.filter { seen.insert($0.lowercased()).inserted }
            .map { SuggestionBankItem(catalogName: $0, subcategory: subcategory, isSeasonal: true) }
    }

    /// The override for `list`'s chips from the forecast the store already has (it never loads):
    /// nil unless it's a packing list whose event has weather and Apple's mark for this appearance has loaded, the
    /// strip's own condition (`WeatherStripContent.days`): forecast-based chips never appear while the strip is
    /// hidden. `store` defaults to `WeatherStore.shared`.
    static func suggestions(for list: ClearList, store: WeatherStore? = nil, now: Date = .now,
                            dark: Bool = false) -> [SuggestionBankItem]? {
        guard list.listType == .packing, let request = WeatherRequest.forList(list, now: now) else { return nil }
        let store = store ?? .shared
        guard let forecast = store.forecast(request), store.mark(forecast.attribution, dark: dark) != nil else { return nil }
        return suggestions(listType: list.listType, days: forecast.days)
    }
}
