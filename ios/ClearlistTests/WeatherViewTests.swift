//
//  WeatherViewTests.swift
//  ClearlistTests
//
//  The logic behind M4's views (docs/plans/designs/M4-places-weather.md §4.1, §4.2, §4.4, §4.6): the
//  event sheet's end picker and Maps link, the place picker driven by a stub completer, the day
//  sheet's wording, the mark image, and the UI tests' canned weather read through the real
//  parser. No network.
//

import Foundation
import SwiftUI
import Testing
@testable import Clearlist

private let gb = Locale(identifier: "en_GB")

@MainActor
@Suite struct WeatherViewTests {

    // MARK: Event sheet

    @Test func theEndPickerStaysBetweenTheStartAnd366DaysLater() {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let range = EventRangeInput.endRange(start: start)
        #expect(range.lowerBound == start)
        #expect(range.upperBound == start.addingTimeInterval(366 * 86_400))
        #expect(EventRangeInput.clampedEnd(start.addingTimeInterval(-60), start: start) == start)
        #expect(EventRangeInput.clampedEnd(start.addingTimeInterval(400 * 86_400), start: start) == range.upperBound)
        let inside = start.addingTimeInterval(7 * 86_400)
        #expect(EventRangeInput.clampedEnd(inside, start: start) == inside)
    }

    @Test func openInMapsUsesTheCoordinateAndAnEncodedName() throws {
        let place = Place(name: "Fish & Chips + More", address: nil, latitude: 51.5074, longitude: -0.1278,
                          appleMapsID: nil, timeZoneID: nil)
        let url = try #require(EventPlaceLink.url(for: place))
        #expect(url.absoluteString == "https://maps.apple.com/?ll=51.5074,-0.1278&q=Fish%20%26%20Chips%20%2B%20More")
        #expect(EventPlaceLink.url(forText: "  ") == nil)
        #expect(EventPlaceLink.url(forText: "Victoria Park")?.absoluteString == "https://maps.apple.com/?q=Victoria%20Park")
    }

    // MARK: Place search

    @Test func theCannedPlaceSearchOffersAndResolvesASeededSuggestion() async throws {
        let search = PlaceSearch(completer: UITestPlaceSeed.Completer())
        search.query = "sagr"
        #expect(search.suggestions.map(\.title) == ["Sagrada Família", "Sagrada Família Metro"])
        #expect(search.suggestions.map(\.id) == [0, 1])
        let place = try #require(await search.resolve(search.suggestions[0]))
        #expect(place.name == "Sagrada Família")
        #expect(place.timeZoneID == "Europe/Madrid")
        search.query = "zzz"
        #expect(search.suggestions.isEmpty)
        #expect(search.showsNoResults)
        search.query = "s"
        #expect(!search.showsNoResults)
    }

    // MARK: Day sheet

    @Test func theDaySheetReadsHighLowAndHours() {
        let day = WeatherDay(date: "2026-11-21", condition: "Rain", highC: 18.4, lowC: 11, precipChance: 40, hours: true)
        #expect(WeatherSheetText.highLow(day, fahrenheit: false, locale: gb) == "High 18° · Low 11°")
        #expect(WeatherSheetText.highLow(day, fahrenheit: true, locale: gb) == "High 65° · Low 52°")
        let time = ISO8601DateFormatter().date(from: "2026-11-21T14:00:00Z") ?? .distantPast
        let hour = WeatherHour(time: time, condition: "PartlyCloudy", tempC: 15, precipChance: 40, night: false)
        #expect(WeatherSheetText.hourLabel(hour, in: TimeZone(identifier: "Europe/London")!, fahrenheit: false, locale: gb)
                == "14:00, Partly Cloudy, 15°, 40% chance of rain")
        let dry = WeatherHour(time: time, condition: "Clear", tempC: 9, precipChance: 5, night: false)
        #expect(WeatherSheetText.hourLabel(dry, in: TimeZone(identifier: "Europe/London")!, fahrenheit: false, locale: gb)
                == "14:00, Clear, 9°")
    }

    @Test func theTimeZoneCreditNamesOpenStreetMapAndItsLicence() {
        #expect(WeatherCredits.timeZoneData.contains("© OpenStreetMap contributors (ODbL)"))
    }

    @Test func aMarkDecodesFromPNGBytesAndNothingElse() throws {
        let png = try #require(UITestWeatherSeed.markPNG())
        #expect(WeatherMarkImage.image(png) != nil)
        #expect(WeatherMarkImage.image(Data([1, 2, 3])) == nil)
    }

    // MARK: Canned weather

    @Test func theCannedForecastPassesTheRealParserAndTurnsTypicalAfterTenDays() async throws {
        let store = try #require(UITestWeatherSeed.store(arguments: ["-clearlist.uiTestSeedWeather", "forecast"]))
        let start = Date(timeIntervalSinceNow: 2 * 86_400)
        let trip = ClearList(name: "Trip", emoji: "🧳", listType: .packing, accentColorHex: "#5856D6")
        trip.eventDate = start
        trip.eventEndDate = start.addingTimeInterval(15 * 86_400)
        trip.eventPlace = "London"
        trip.place = Place(name: "London", address: nil, latitude: 51.5074, longitude: -0.1278,
                           appleMapsID: nil, timeZoneID: "Europe/London")
        let request = try #require(WeatherRequest.forList(trip))
        await store.load(request)
        let forecast = try #require(store.forecast(request))
        #expect(forecast.days.count == 16)
        #expect(forecast.days.prefix(8).allSatisfy { !$0.isTypical && $0.hours == true })
        #expect(forecast.days.suffix(8).allSatisfy { $0.isTypical && $0.samples == 3 })
        // No mark, no strip; with it, the strip has every day.
        let today = store.today(for: request)
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: false, today: today) == nil)
        await store.loadMark(forecast.attribution, dark: false)
        #expect(store.mark(forecast.attribution, dark: false) != nil)
        #expect(WeatherStripContent.days(forecast: forecast, hasMark: true, today: today)?.count == 16)
        let hours = try #require(await store.hours(request, date: forecast.days[0].date))
        #expect(hours.count == 17)
        #expect(hours.last?.night == true)
    }

    @Test func theUnconfiguredSeedHidesTheStrip() async throws {
        let store = try #require(UITestWeatherSeed.store(arguments: ["-clearlist.uiTestSeedWeather", "unconfigured"]))
        let request = WeatherRequest(latitude: 51.51, longitude: -0.13, timeZoneID: "Europe/London",
                                     from: "2099-01-01", to: "2099-01-03")
        await store.load(request)
        #expect(store.forecast(request) == nil)
        #expect(!store.isAvailable)
        #expect(UITestWeatherSeed.store(arguments: []) == nil)
    }

    // MARK: Packing wiring

    @Test func aPackingListsChipsAndMoreSheetUseTheForecastOverride() {
        let days = [WeatherDay(date: "2026-11-21", condition: "Rain", highC: 31, lowC: 24, precipChance: 70)]
        let override = PackingWeather.suggestions(listType: .packing, days: days)
        let chips = SuggestionBankService.chips(for: .packing, excluding: [], customItems: [], limit: 40, seasonalOverride: override)
        #expect(chips.contains { $0.name == "Umbrella" && $0.isSeasonal })
        let sections = SuggestionBankService.allItems(for: .packing, seasonalOverride: override)
        #expect(sections.contains { $0.subcategory == PackingWeather.subcategory })
        #expect(!SuggestionBankService.allItems(for: .packing).contains { $0.subcategory == PackingWeather.subcategory })
    }
}
