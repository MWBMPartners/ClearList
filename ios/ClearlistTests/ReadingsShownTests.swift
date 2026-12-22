//
//  ReadingsShownTests.swift
//  ClearlistTests
//
//  What the general reading leaves open (API_CONTRACT §19.1): a printed time with no year, a date that can be read two ways
//  or whose weekday is wrong, and a price whose currency isn't settled. Android: `ReadingsShownTest.kt`.
//

import Foundation
import Testing
@testable import Clearlist

struct ReadingsShownTests {

    private func facts(_ json: String) throws -> ItemFacts {
        guard case .facts(let facts) = ItemFacts.read(json) else { throw CocoaError(.coderReadCorrupt) }
        return facts
    }

    private let ambiguous = #"{"v":1,"dates":[{"id":"d1","role":"starts","basis":"guessed","start":"2027-04-03","or":{"start":"2027-03-04"}}]}"#

    @Test(arguments: [false, true]) func oneTapTakesEitherReadingAndNothingActsBeforeIt(other: Bool) throws {
        let read = try facts(ambiguous)
        var reminders = ReminderSettings()
        reminders.on = true
        func due(_ facts: ItemFacts) -> [ItemReminder] {
            ItemDates.reminders(item: "i", facts: facts, settings: reminders, since: 0, now: 0, zone: .gmt)
        }
        #expect(due(read).isEmpty)
        // Nor does it go to the item's own date, which reminds.
        let builtIn = [ItemDetailsLayout.BuiltIn(slot: .date, label: "Due", value: nil)]
        #expect(ItemDetailsLayout.offer(read, ItemFacts(), builtIn).map(\.slot) == [nil])

        let chosen = try #require(read.choose("dates:d1", other: other))
        #expect(chosen.dates.first?.when.start == (other ? "2027-03-04" : "2027-04-03"))
        #expect(chosen.dates.first?.basis == .you && chosen.dates.first?.extra["or"] == nil)
        #expect(!due(chosen).isEmpty)
    }

    @Test func aGuessWithNoSecondReadingAsksAboutTheWeekday() throws {
        let read = try facts(#"{"v":1,"dates":[{"id":"d1","role":"starts","basis":"guessed","start":"2027-04-03"}]}"#)
        #expect(ItemFacts.isDoubtful(try #require(read.dates.first)))
        #expect(!ItemFacts.isDoubtful(try #require(try facts(ambiguous).dates.first)))
    }

    @Test func aTimeWithNoYearIsShownAndKeptThroughAnEdit() throws {
        let when = ItemFacts.When(start: "--08-07", time: "10:00", endTime: "11:30")
        let shown = ItemDetailText.moment(try #require(when.first), locale: Locale(identifier: "en_GB"))
        #expect(shown.contains("10:00"))
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        let start = try #require(ItemDetailText.pickerDate(when, now: Date(timeIntervalSince1970: 0), calendar: calendar))
        #expect(ItemDetailText.picked(start, time: true, was: when, calendar: calendar) == when)
        let later = ItemDetailText.picked(start.addingTimeInterval(3600), time: true, was: when, calendar: calendar)
        #expect(later.start == "--08-07" && later.time == "11:00" && later.endTime == "11:30")
    }

    private struct Offered: Decodable { var name: String, text: String, amount: String, own: String, offers: [String] }

    /// CurrencyOfferVectors.json, which Android runs too.
    @Test func aPriceOffersOnlyWhatItsSignCanMean() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("CurrencyOfferVectors.json")
        let cases = try JSONDecoder().decode([String: [Offered]].self, from: Data(contentsOf: url))["cases"] ?? []
        #expect(cases.count >= 7)
        for test in cases {
            let read = try facts(#"{"v":1,"fields":[{"id":"f1","label":"Price","kind":"text","text":"\#(test.text)","amount":"\#(test.amount)","basis":"printed"}]}"#)
            let offers = ItemDetailText.currencyOffers(read.fields[0], own: test.own).map { value in
                guard case .money(let minor, let code, let per) = value else { return "" }
                return "\(code) \(minor)" + (per.map { " /\($0)" } ?? "")
            }
            #expect(offers == test.offers, "\(test.name)")
        }
    }

    @Test func choosingACurrencyMakesItMoneyAndStopsAsking() throws {
        let read = try facts(#"{"v":1,"fields":[{"id":"f1","label":"Fee","kind":"text","text":"$8.40","amount":"8.40","basis":"printed","said":"Fee $8.40"}]}"#)
        let chosen = try #require(read.setField(id: "f1", label: "Fee", value: .money(minor: 840, currency: "NZD", per: nil)))
        #expect(ItemDetailText.currencyOffers(chosen.fields[0], own: "NZD").isEmpty)
        #expect(chosen.fields[0].extra["amount"] == nil && chosen.fields[0].said == "Fee $8.40")
    }
}
