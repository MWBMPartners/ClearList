//
//  InboxAndTravelVectorsTests.swift
//  ClearlistTests
//
//  ClearList V2 G8 and G1 pure rules against their shared vectors, which Android ports: InboxLearnedVectors.json,
//  CancelByReminderVectors.json, TripTravelVectors.json and InboxBookingVectors.json.
//

import Foundation
import Testing
@testable import Clearlist

private func vectors<T: Decodable>(_ name: String, _ type: T.Type) throws -> T {
    let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("\(name).json")
    return try JSONDecoder().decode(T.self, from: Data(contentsOf: url))
}

private struct Learned: Decodable {
    struct Basis: Decodable { var name: String; var input: InboxBasisInput; var words: String? }
    struct Card: Decodable { var name: String; var rules: [DestinationRule]; var seen: InboxLearnedSeen; var today: Int; var news: [String] }
    struct Scope: Decodable { var key: String; var text: String }
    var basis: [Basis], card: [Card], scope: [Scope]
}

private struct Reminders: Decodable {
    struct Case: Decodable { var name: String; var stored: String?; var now: Int; var fireAt: Int? }
    var cases: [Case]
}

private struct Travel: Decodable {
    struct Case: Decodable { var name: String; var input: TripTravelInput; var result: TripTravelResult }
    var cases: [Case]
}

private struct Bookings: Decodable {
    struct Fact: Decodable { var plan: String?; var facts: BookingFacts }
    struct Stamp: Decodable {
        var name: String, planID: String, isFirst: Bool, facts: [Fact]
        var cancelBy: String?
        var zoneAssumed: Bool
        var sentAt: Int?
        var stamp: InboxBooking.Stamp
    }
    struct Review: Decodable {
        var name: String, adds: Bool, cancels: Bool, messages: [String]
        var pairs: [InboxBooking.Pair]
        var answers: [String: Bool]
        var review: InboxBooking.Review
    }
    struct Narrowed: Decodable { var name: String; var payload: InboxJSON; var ids: [String]; var narrowed: InboxJSON }
    struct IsNarrowed: Decodable { var name: String; var planIDs: [String]; var described: [String]; var isNarrowed: Bool }
    struct Remembers: Decodable { var name: String; var plan: String; var result: BookingChangeResult; var answers: [String: Bool]; var remembers: Bool }
    var stamp: [Stamp], review: [Review], narrowed: [Narrowed], isNarrowed: [IsNarrowed], remembers: [Remembers]
}

struct InboxAndTravelVectorsTests {
    @Test func theWordsASuggestionRestsOn() throws {
        let file = try vectors("InboxLearnedVectors", Learned.self)
        for test in file.basis { #expect(InboxBasisText.words(test.input) == test.words, "\(test.name)") }
    }

    @Test func theWeeklyCard() throws {
        let file = try vectors("InboxLearnedVectors", Learned.self)
        for test in file.card {
            let news = InboxLearnedCard.news(test.rules, seen: test.seen, today: test.today)
            #expect(news.map(InboxLearnedCard.signature) == test.news, "\(test.name)")
            let dismissed = InboxLearnedCard.dismissing(test.rules, today: test.today)
            #expect(InboxLearnedCard.news(test.rules, seen: dismissed, today: test.today + InboxLearnedCard.days).isEmpty, "\(test.name)")
        }
        for test in file.scope { #expect(InboxLearnedText.scope(test.key) == test.text) }
    }

    @Test func theCancelByReminder() throws {
        for test in try vectors("CancelByReminderVectors", Reminders.self).cases {
            #expect(CancelByReminder.fireAt(test.stored, now: test.now) == test.fireAt, "\(test.name)")
        }
    }

    @Test func gettingThere() throws {
        for test in try vectors("TripTravelVectors", Travel.self).cases {
            #expect(TripTravel.make(test.input) == test.result, "\(test.name)")
        }
    }

    @Test func whatABookingAddsAndWhenItAsks() throws {
        let file = try vectors("InboxBookingVectors", Bookings.self)
        for test in file.stamp {
            let facts = test.facts.map { InboxDetails.Fact(plan: $0.plan, facts: $0.facts) }
            let stamp = InboxBooking.stamp(planID: test.planID, isFirst: test.isFirst, facts: facts, cancelBy: test.cancelBy,
                                           zoneAssumed: test.zoneAssumed, sentAt: test.sentAt)
            #expect(stamp == test.stamp, "\(test.name)")
        }
        for test in file.review {
            let review = InboxBooking.review(adds: test.adds, cancels: test.cancels, messages: test.messages, pairs: test.pairs,
                                             answers: test.answers)
            #expect(review == test.review, "\(test.name)")
        }
        for test in file.narrowed { #expect(InboxBooking.narrowed(test.payload, to: test.ids) == test.narrowed, "\(test.name)") }
        for test in file.remembers {
            #expect(InboxBooking.remembers(plan: test.plan, test.result, answers: test.answers) == test.remembers, "\(test.name)")
        }
        for test in file.isNarrowed {
            #expect(InboxBooking.isNarrowed(planIDs: test.planIDs, described: test.described) == test.isNarrowed, "\(test.name)")
        }
    }
}
