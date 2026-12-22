//
//  HomeFeedVectorRunner.swift
//  ClearlistTests
//
//  Runs `HomeFeedVectors.json` against V2's Home feed, stock estimate and tab routing. Shared by the app's tests and
//  `scripts/check-homefeed.sh` (macOS, no simulator), so it uses no test framework. Android: `HomeFeedVectorsTest`.
//

import Foundation
#if canImport(Clearlist)
@testable import Clearlist
#endif

nonisolated enum HomeFeedVectorRunner {
    private struct Vectors: Decodable {
        var feeds: [Feed], stock: [Stock], routing: [Routing], initial: [Initial]
    }
    private struct Feed: Decodable {
        struct Block: Decodable, Equatable { var section: String, ids: [String], more: Int }
        struct Prefs: Decodable {
            var hiddenSections: [HomeSection], mutedKinds: [HomeCardKind]
            var dismissed: [String: HomeFeedPrefs.Dismissal], snoozed: [String: Date], opens: [String: [Date]]
        }
        var name: String, now: Date, tz: String, limited: Bool, facts: HomeFeedFacts, prefs: Prefs, expect: [Block]
        /// By card id, only the fields a case is about.
        var cards: [String: Fields]?
    }
    private struct Fields: Decodable, Equatable {
        var fingerprint: String?, count: Int?, slot: Int?, done: Int?, total: Int?, step: String?, stepName: String?

        /// `card`'s values for the fields `self` names.
        func of(_ card: HomeCard) -> Fields {
            Fields(fingerprint: fingerprint.map { _ in card.fingerprint }, count: count == nil ? nil : card.count,
                   slot: slot == nil ? nil : card.slot, done: done == nil ? nil : card.done, total: total == nil ? nil : card.total,
                   step: step == nil ? nil : card.step, stepName: stepName == nil ? nil : card.stepName)
        }
    }
    private struct Stock: Decodable {
        struct Expect: Decodable, Equatable { var typicalDays: Int, elapsedDays: Int, lastDay: String, isSteady: Bool, isLikelyLow: Bool }
        var name: String, now: Date, tz: String, purchases: [Date], expect: Expect?
    }
    private struct Routing: Decodable { var wanted: String, current: String, v2: Bool, tab: String, opensInsights: Bool }
    private struct Initial: Decodable { var v2: Bool, start: StartScreen, hasOpenRequest: Bool, tab: String }

    static func run(_ data: Data) -> (checked: Int, failures: [String]) {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let vectors: Vectors
        do { vectors = try decoder.decode(Vectors.self, from: data) } catch { return (0, ["HomeFeedVectors.json: \(error)"]) }
        var checked = 0
        var failures: [String] = []
        func check<T: Equatable>(_ name: String, _ got: T, _ want: T) {
            checked += 1
            if got != want { failures.append("\(name):\n  got  \(got)\n  want \(want)") }
        }
        for feed in vectors.feeds {
            var prefs = HomeFeedPrefs()
            prefs.hiddenSections = Set(feed.prefs.hiddenSections)
            prefs.mutedKinds = Set(feed.prefs.mutedKinds)
            (prefs.dismissed, prefs.snoozed, prefs.opens) = (feed.prefs.dismissed, feed.prefs.snoozed, feed.prefs.opens)
            let made = HomeFeed.make(feed.facts, prefs: prefs, now: feed.now, calendar: calendar(feed.tz), limited: feed.limited)
            check("feed: \(feed.name)", made.blocks.map { Feed.Block(section: $0.section.rawValue, ids: $0.cards.map(\.id), more: $0.more) }, feed.expect)
            for (id, fields) in (feed.cards ?? [:]).sorted(by: { $0.key < $1.key }) {
                let card = made.blocks.flatMap(\.cards).first { $0.id == id }
                check("card: \(feed.name): \(id)", card.map(fields.of), fields)
            }
        }
        for stock in vectors.stock {
            let made = StockEstimate.make(purchases: stock.purchases, now: stock.now, calendar: calendar(stock.tz)).map {
                Stock.Expect(typicalDays: $0.typicalDays, elapsedDays: $0.elapsedDays, lastDay: $0.lastDay, isSteady: $0.isSteady,
                             isLikelyLow: $0.isLikelyLow)
            }
            check("stock: \(stock.name)", made, stock.expect)
        }
        for routing in vectors.routing {
            let landing = ShellRouting.landing(for: tab(routing.wanted), current: tab(routing.current), v2: routing.v2)
            check("routing: \(routing.wanted) from \(routing.current), v2 \(routing.v2)", landing,
                  ShellRouting.Landing(tab: tab(routing.tab), opensInsights: routing.opensInsights))
        }
        for start in vectors.initial {
            check("initial: v2 \(start.v2), \(start.start), request \(start.hasOpenRequest)",
                  ShellRouting.initial(v2: start.v2, start: start.start, hasOpenRequest: start.hasOpenRequest), tab(start.tab))
        }
        return (checked, failures)
    }

    private static func tab(_ name: String) -> ShellTab {
        ShellTab.allCases.first { "\($0)" == name } ?? .lists
    }

    private static func calendar(_ zone: String) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone) ?? .gmt
        return calendar
    }
}
