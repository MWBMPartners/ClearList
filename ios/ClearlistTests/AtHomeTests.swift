//
//  AtHomeTests.swift
//  ClearlistTests
//
//  What a person probably still has at home: `AtHomeVectors.json`. Made-up data.
//

import Foundation
import Testing
@testable import Clearlist

private struct Vectors: Decodable {
    struct Page: Decodable {
        var name: String, stock: [String: [Int]], entries: [Noted], ready: Bool, enough: [String], low: [String], noted: [String]
    }
    /// An entry as the file writes it: only what the case needs.
    struct Noted: Decodable {
        var id: String, name: String, quantity: String?, day: String, gone: Bool?
        var entry: Pantry.Entry { Pantry.Entry(id: id, name: name, quantity: quantity ?? "", day: day, gone: gone) }
    }
    struct Recipe: Decodable {
        var name: String, page: Int, ingredients: [String], enough: [String: String], toBuy: Int?, summary: String?
    }
    struct Saying: Decodable {
        struct Left: Decodable, Equatable { var name: String, gone: Bool }
        var name: String, entries: [Noted], say: String, gone: Bool, left: [Left]
    }
    var today: String, pages: [Page], recipes: [Recipe], saying: [Saying]

    static func load() throws -> Vectors {
        try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: vectorURL("AtHomeVectors.json")))
    }
}

struct AtHomeTests {
    private func calendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar
    }

    private func page(_ c: Vectors.Page, _ today: String) throws -> AtHome.Page {
        let now = try #require(HomeDays.utc(today)).addingTimeInterval(12 * 3600)
        let stock = c.stock.map { name, days in
            HomeStockFact(name: name, purchases: days.map { now.addingTimeInterval(-Double($0) * 86_400) })
        }
        return AtHome.page(stock, entries: c.entries.map(\.entry), now: now, calendar: calendar())
    }

    @Test func pages() throws {
        let vectors = try Vectors.load()
        for c in vectors.pages {
            let page = try page(c, vectors.today)
            #expect(page.isReady == c.ready, "\(c.name)")
            #expect(page.enough.map(\.name).sorted() == c.enough, "\(c.name)")
            #expect(page.low.map(\.name).sorted() == c.low, "\(c.name)")
            #expect(page.noted.map(\.name) == c.noted, "\(c.name)")
            #expect(page.things.map(\.left) == page.things.map(\.left).sorted(by: >), "\(c.name): the most left first")
        }
    }

    @Test func recipes() throws {
        let vectors = try Vectors.load()
        for c in vectors.recipes {
            let page = try page(vectors.pages[c.page], vectors.today)
            #expect(AtHome.enough(c.ingredients, page: page, today: vectors.today) == c.enough, "\(c.name)")
            let count = AtHome.toBuy(c.ingredients, page: page, today: vectors.today)
            #expect(count == c.toBuy, "\(c.name)")
            #expect(count.map(AtHome.summary) == c.summary, "\(c.name)")
        }
    }

    @Test func summaryNamesWhatThereIs() {
        func page(_ enough: Int, _ low: Int) -> AtHome.Page {
            let levels = Array(repeating: AtHome.Thing.Level.enough, count: enough) + Array(repeating: .low, count: low)
            return AtHome.Page(things: levels.enumerated().map {
                AtHome.Thing(name: "thing \($0.offset)", level: $0.element, elapsedDays: 1, typicalDays: 7, lastDay: "2026-12-24")
            }, isReady: true)
        }
        #expect(page(3, 2).summary == "3 things you likely have")
        #expect(page(1, 4).summary == "1 thing you likely have")
        #expect(page(0, 5).summary == "5 things running low")
        #expect(page(0, 1).summary == "1 thing running low")
        #expect(page(0, 0).summary == "What you noted")
    }

    @Test func saying() throws {
        for c in try Vectors.load().saying {
            let left = Pantry.saying(c.say, gone: c.gone, day: "2026-12-25", id: "new", in: c.entries.map(\.entry))
            #expect(Pantry.sorted(left).map { Vectors.Saying.Left(name: $0.name, gone: $0.gone == true) } == c.left, "\(c.name)")
        }
    }
}
