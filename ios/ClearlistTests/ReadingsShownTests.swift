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

    @Test func aPriceOffersThePersonsCurrencyAndTheOnesItsSignCanMean() throws {
        func offers(_ text: String, _ amount: String, own: String) throws -> [String] {
            let read = try facts(#"{"v":1,"fields":[{"id":"f1","label":"Price","kind":"text","text":"\#(text)","amount":"\#(amount)","basis":"printed"}]}"#)
            return ItemDetailText.currencyOffers(read.fields[0], own: own).map { value in
                guard case .money(let minor, let code, let per) = value else { return "" }
                return "\(code) \(minor)" + (per.map { " /\($0)" } ?? "")
            }
        }
        #expect(try offers("$12.50 / hour", "12.50", own: "GBP")
                == ["GBP 1250 /hour", "USD 1250 /hour", "CAD 1250 /hour", "AUD 1250 /hour", "NZD 1250 /hour",
                    "HKD 1250 /hour", "SGD 1250 /hour", "MXN 1250 /hour"])
        #expect(try offers("¥8.40", "8.40", own: "GBP") == ["GBP 840", "CNY 840"])
        #expect(try offers("250 kr", "250", own: "NOK") == ["NOK 25000", "SEK 25000", "DKK 25000", "ISK 250"])
        #expect(try offers("12.50", "12.50", own: "EUR") == ["EUR 1250"])
    }

    @Test func choosingACurrencyMakesItMoneyAndStopsAsking() throws {
        let read = try facts(#"{"v":1,"fields":[{"id":"f1","label":"Fee","kind":"text","text":"$8.40","amount":"8.40","basis":"printed","said":"Fee $8.40"}]}"#)
        let chosen = try #require(read.setField(id: "f1", label: "Fee", value: .money(minor: 840, currency: "NZD", per: nil)))
        #expect(ItemDetailText.currencyOffers(chosen.fields[0], own: "GBP").isEmpty)
        #expect(chosen.fields[0].extra["amount"] == nil && chosen.fields[0].said == "Fee $8.40")
    }
}
