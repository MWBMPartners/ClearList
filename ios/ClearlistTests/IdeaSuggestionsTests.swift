//
//  IdeaSuggestionsTests.swift
//  ClearlistTests
//
//  The ideas offered above a day's add bar (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §3.2). Android:
//  `core/features-logic` `IdeaSuggestionsTest` (same names, same answers).
//

import Foundation
import Testing
@testable import Clearlist

private struct Idea {
    var name: String
    var crossedOut = false
}

private func pick(_ query: String, _ ideas: [Idea], limit: Int = IdeaSuggestions.limit) -> [String] {
    IdeaSuggestions.pick(query: query, ideas: ideas, name: \.name, crossedOut: \.crossedOut, limit: limit).map(\.name)
}

private let ideas = [Idea(name: "Colosseum"), Idea(name: "Trevi Fountain"), Idea(name: "Pantheon"), Idea(name: "Café Greco"),
                     Idea(name: "Roman Forum")]
private let gb = Locale(identifier: "en_GB")
private let us = Locale(identifier: "en_US")

@Suite struct IdeaSuggestionsTests {
    @Test func anEmptyQueryTakesTheFirstThreeInOrder() {
        #expect(pick("", ideas) == ["Colosseum", "Trevi Fountain", "Pantheon"])
        #expect(pick("   ", ideas) == ["Colosseum", "Trevi Fountain", "Pantheon"])
    }

    @Test func wordPrefixBeforeContains() {
        let list = [Idea(name: "Palazzo Altemps"), Idea(name: "Tempio di Adriano"), Idea(name: "Gelato")]
        // "tem": Altemps only contains it, Tempio starts with it, so Tempio comes first.
        #expect(pick("tem", list) == ["Tempio di Adriano", "Palazzo Altemps"])
        // A later word counts as a word start: "fou" finds "Trevi Fountain".
        #expect(pick("fou", ideas) == ["Trevi Fountain"])
        // After punctuation is a word start too; after a letter or a digit isn't.
        #expect(pick("peter", [Idea(name: "Copeter"), Idea(name: "St-Peter"), Idea(name: "Peter3")]) == ["St-Peter", "Peter3", "Copeter"])
    }

    @Test func accentsAndCaseFolded() {
        #expect(pick("cafe", ideas) == ["Café Greco"])
        #expect(pick("CAFÉ", ideas) == ["Café Greco"])
        #expect(IdeaSuggestions.fold("Café Greco") == "cafe greco")
        // A decomposed é (e + U+0301) folds the same as a composed one.
        #expect(IdeaSuggestions.fold("Cafe\u{301}") == "cafe")
        #expect(IdeaSuggestions.fold("MÜNCHEN") == "munchen")
        // The dotted capital I loses its dot (a combining mark after decomposition) without a Turkish locale's rules.
        #expect(IdeaSuggestions.fold("İstanbul") == "istanbul")
    }

    @Test func crossedOutNeverShows() {
        let list = [Idea(name: "Colosseum", crossedOut: true), Idea(name: "Pantheon"), Idea(name: "Colonna")]
        #expect(pick("", list) == ["Pantheon", "Colonna"])
        #expect(pick("col", list) == ["Colonna"])
    }

    @Test func theLimit() {
        let many = (1...6).map { Idea(name: "Museum \($0)") }
        #expect(pick("museum", many).count == 3)
        #expect(pick("museum", many, limit: 1) == ["Museum 1"])
        #expect(pick("museum", many, limit: 0).isEmpty)
    }

    @Test func noMatch() {
        #expect(pick("zzz", ideas).isEmpty)
        #expect(pick("", []).isEmpty)
    }

    @Test func theQueryIsTheParsersName() {
        #expect(IdeaSuggestions.typed("10:30 colos", locale: gb) == .init(query: "colos", startMinute: 630))
        #expect(IdeaSuggestions.typed("Colosseum", locale: gb) == .init(query: "Colosseum", startMinute: nil))
        #expect(IdeaSuggestions.typed("", locale: gb) == .init(query: "", startMinute: nil))
        #expect(IdeaSuggestions.typed("   ", locale: gb) == .init(query: "", startMinute: nil))
    }

    @Test func aTimeAloneSearchesForNothingAndKeepsItsTime() {
        #expect(IdeaSuggestions.typed("10:30", locale: gb) == .init(query: "", startMinute: 630))
        #expect(IdeaSuggestions.typed("10:30 ", locale: gb) == .init(query: "", startMinute: 630))
        #expect(IdeaSuggestions.typed("7PM", locale: us) == .init(query: "", startMinute: 1140))
        // A number that isn't a time stays a name.
        #expect(IdeaSuggestions.typed("99", locale: gb) == .init(query: "99", startMinute: nil))
    }

    @Test func theChipReadsAsAnAction() {
        #expect(TripText.planIdeaOn(name: "Colosseum", day: "2026-06-16", locale: gb) == "Plan Colosseum on Tue 16 Jun")
    }
}
