//
//  FilingPatternTests.swift
//  ClearlistTests
//
//  What things are and what a person's filing has in common (`ThingKinds`, `FilingPatterns`, `FilingMemory`), on the file Android
//  checks itself against too. What the inbox does with it is in `FilingByItselfTests`.
//

import Foundation
import Testing
@testable import Clearlist

private struct Vectors: Decodable {
    struct Link: Decodable { var title: String; var url: String; var thing: FiledThing }
    struct Field: Decodable { var label: String; var text: String }
    struct Reading: Decodable { var title: String?; var type: String?; var concepts: [String]; var belongs: [String]; var fields: [Field]?; var provider: String?; var thing: FiledThing }
    struct Names: Decodable { var names: [String]; var thing: FiledThing }
    struct Placed: Decodable { var link: Int?; var reading: Int?; var place: String }
    struct Found: Decodable, Equatable { var pattern: FilingPattern; var place: String; var run: Int }
    struct Run: Decodable { var name: String; var placed: [Placed]; var found: [Found?]; var hints: [Found?] }
    struct Place: Decodable { var name: String; var run: Int; var agreed: [AgreedPattern]; var thing: Placed; var rule: String? }
    struct Words: Decodable { var pattern: FilingPattern; var words: String }
    var links: [Link], readings: [Reading], names: [Names], runs: [Run], places: [Place], words: [Words]

    static let all: Vectors = {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../supabase/tests/filing-pattern-vectors.json")
        return try! JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }()

    func thing(_ one: Placed) -> FiledThing { one.link.map { links[$0].thing } ?? readings[one.reading!].thing }
    func placed(_ run: Run) -> [PlacedThing] { run.placed.enumerated().map { PlacedThing(id: "\($0)", thing: thing($1), place: $1.place) } }
}

struct FilingPatternTests {
    private let all = Vectors.all, kinds = ThingKinds.library

    @Test func aThingIsKnownByItsPageItsReadingOrTheRestOfTheList() {
        #expect(kinds.labels.count == 33 && all.links.count > 100)
        for one in all.links { #expect(kinds.thing(title: one.title, url: one.url) == one.thing, "\(one.title) \(one.url)") }
        for one in all.readings {
            #expect(kinds.thing(title: one.title, type: one.type, concepts: one.concepts, belongs: one.belongs,
                                fields: (one.fields ?? []).map { ($0.label, $0.text) }, provider: one.provider) == one.thing, "\(one.title ?? "-")")
        }
        for one in all.names { #expect(kinds.thing(names: one.names) == one.thing) }
        for one in all.words { #expect(one.pattern.words(kinds) == one.words) }
    }

    @Test func aPatternIsAsNarrowAsWhatItWasLearnedFrom() {
        for run in all.runs {
            let placed = all.placed(run)
            for index in placed.indices {
                let so = Array(placed.prefix(index + 1))
                func said(_ needed: Int) -> Vectors.Found? {
                    FilingPatterns.found(for: placed[index].thing, in: so, needed: needed).map { .init(pattern: $0.pattern, place: $0.place, run: $0.run) }
                }
                #expect(said(FilingPatterns.enough) == run.found[index] && said(FilingPatterns.hint) == run.hints[index], "\(run.name) \(index)")
            }
        }
        for one in all.places {
            #expect(FilingPatterns.place(for: all.thing(one.thing), agreed: one.agreed, placed: all.placed(all.runs[one.run]))?.id == one.rule, "\(one.name)")
        }
    }

    // MARK: What is remembered

    private let ids = (0..<400).map { _ in UUID() }
    private func shirt(_ id: UUID) -> FiledThing {
        FiledThing(kind: "T-Shirt", group: "clothes", by: ["Abercrombie & Fitch"], words: ["shirt\(ids.firstIndex(of: id)!)"])
    }
    private func standing(_ n: Int, _ place: String?) -> FilingMemory.Standing { .init(id: ids[n], place: place, at: String(format: "2026-12-%06d", n)) }
    private func filled(_ count: Int = 5) -> FilingMemory {
        var memory = FilingMemory()
        memory.look(at: (0..<count).map { standing($0, "list:a") }, thing: shirt)
        return memory
    }

    @Test func aMoveCountsAsThePersonsWordAndAnUndoAsNone() {
        #expect(filled(4).offer() == nil)
        var memory = filled()
        #expect(memory.offer()?.place == "list:a" && memory.offer()?.run == 5)
        // One of them is moved, and it is the newest word on the matter; another is taken back.
        let now = ["list:b", "list:a", "list:a", nil, "list:a"].enumerated().map { standing($0, $1) }
        memory.look(at: now, thing: shirt)
        #expect(memory.placed?.map(\.place) == ["list:a", "list:a", "list:a", "list:b"] && memory.offer() == nil)
        let before = memory
        memory.look(at: now, thing: shirt)
        #expect(memory == before)
    }

    @Test func whatClearListFiledTeachesNothingUntilItIsCorrected() throws {
        var memory = filled()
        memory.agree(try #require(memory.offer()), shared: false)
        let rule = try #require(memory.agreed?.first)
        #expect(memory.offer() == nil)
        memory.filedItself(ids[5], by: rule, about: "T-Shirt")
        memory.look(at: (0..<6).map { standing($0, "list:a") }, thing: shirt)
        #expect(memory.placed?.count == 5 && memory.agreed == [rule])
        // Undone: that pattern is gone, and the list isn't offered on what was there before.
        var undone = memory
        undone.look(at: [standing(5, nil)], thing: shirt)
        #expect(undone.agreed == [] && undone.placed?.last?.place == "" && undone.itself?.first?.rule == nil && undone.offer() == nil)
        // Moved: the same, and the new list counts.
        memory.look(at: [standing(5, "list:b")], thing: shirt)
        #expect(memory.agreed == [] && memory.placed?.last?.place == "list:b")
    }

    @Test func puttingOneElsewhereByHandEndsThePatternToo() throws {
        var memory = filled()
        memory.agree(try #require(memory.offer()), shared: false)
        memory.look(at: [standing(5, "list:a")], thing: shirt)
        #expect(memory.agreed?.count == 1)
        memory.look(at: [standing(6, "list:b")], thing: shirt)
        #expect(memory.agreed == [])
    }

    @Test func notNowAsksAgainAfterFiveMore() throws {
        var memory = filled()
        memory.decline(try #require(memory.offer()))
        for n in 5..<9 {
            memory.look(at: [standing(n, "list:a")], thing: shirt)
            #expect(memory.offer() == nil)
        }
        memory.look(at: [standing(9, "list:a")], thing: shirt)
        #expect(memory.offer()?.run == 10)
        // One whose type is set to "Always ask" is never the reason for an offer.
        #expect(memory.offer { _ in true } == nil)
    }

    @Test func whatIsForgottenIsNotLearnedAgainFromTheInbox() {
        var memory = filled().emptied()
        #expect(memory.placed == nil && memory.placedSince != nil)
        memory.look(at: (0..<5).map { standing($0, "list:a") }, thing: shirt)
        #expect(memory.placed == nil && memory.offer() == nil)
        memory.look(at: [.init(id: ids[9], place: "list:a", at: "2999")], thing: shirt)
        #expect(memory.placed?.count == 1)
    }

    @Test func theOldestGoFirstAndDontComeBackAsNew() {
        var memory = filled(320)
        #expect(memory.placed?.count == FilingPatterns.most && memory.placed?.first?.id == ids[20].uuidString.lowercased())
        let before = memory
        memory.look(at: (0..<320).map { standing($0, "list:a") }, thing: shirt)
        #expect(memory == before)
    }
}
