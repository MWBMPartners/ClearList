//
//  FilingByItselfTests.swift
//  ClearlistTests
//
//  The inbox learning where things go from the person's own filing, offering to do it, and doing it after a yes
//  (`InboxStore`, `InboxSelfFiling`), against the fake server of `InboxDestinationTests`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite(.appGroupExclusive) struct FilingByItselfTests {
    private let rig: ChoiceRig, summer: ClearList, gym: ClearList

    init() throws {
        rig = try ChoiceRig()
        (summer, gym) = (rig.list("Summer"), rig.list("Gym"))
    }

    private static let shops = ["Abercrombie & Fitch": "abercrombie.com", "Nike": "nike.com", "Lakeland": "lakeland.co.uk"]
    private static let names = ["Graphic", "Heavyweight", "Striped", "Vintage", "Soft", "Long", "Boxy", "Ribbed", "Plain", "Slub"]

    @discardableResult
    private func link(_ n: Int, _ thing: String = "T-Shirt", from shop: String = "Abercrombie & Fitch") -> UUID {
        rig.server.add("list.add_link", ["new_ids": ["item": .string(UUID().uuidString.lowercased())],
                                         "url": .string("https://www.\(Self.shops[shop]!)/p/\(thing.lowercased())-\(n)"),
                                         "title": .string("\(Self.names[n % 10]) \(thing) | \(shop)")])
    }

    private func at(_ list: ClearList) -> Destination { Destination(calendar: false, kind: "list", id: list.id.uuidString.lowercased()) }

    /// Sent and put on `list` by the person, one after another.
    private func put(_ numbers: Range<Int>, _ thing: String = "T-Shirt", from shop: String = "Abercrombie & Fitch", on list: ClearList) async {
        for n in numbers {
            let id = link(n, thing, from: shop)
            await rig.store.refresh()
            #expect(await rig.store.choose(rig.action(id), at(list)) == .done(calendar: []))
        }
    }

    private func names(_ list: ClearList) -> Int { rig.items.filter { $0.list?.id == list.id }.count }

    @Test func fiveInARowAreOfferedAndFiledByThemselvesAfterAYes() async throws {
        for n in 0..<4 {
            await put(n..<n + 1, on: summer)
            await put(n..<n + 1, from: "Nike", on: gym)
        }
        #expect(rig.store.offer == nil)
        let fifth = link(4)
        await rig.store.refresh()
        let suggested = InboxChoiceModel.make(action: rig.action(fifth), store: rig.store, details: nil)
        #expect(suggested.suggestion?.reason == "pattern" && suggested.suggestion?.id == at(summer).id && suggested.preselect)
        #expect(InboxDestinationText.reason(suggested.suggestions[0], shape: nil) == "The last 4 like it went here: T-Shirt from Abercrombie & Fitch.")
        // The fifth, straight after the tap.
        _ = await rig.store.choose(rig.action(fifth), at(summer))
        let offer = try #require(rig.store.offer)
        #expect(offer.about == "T-Shirt from Abercrombie & Fitch" && offer.list == "Summer" && offer.found.run == 5 && !offer.shared)

        // Nothing is filed before the yes. After it what waits goes too, and only what fits.
        let (tee, nike, kettle) = (link(6), link(7, from: "Nike"), link(8, "Kettle", from: "Lakeland"))
        await rig.store.refresh()
        #expect(rig.server.rows[tee]?.state == "proposed")
        await rig.store.answer(offer, yes: true)
        #expect(rig.server.rows[tee]?.state == "applied" && rig.server.rows[nike]?.state == "proposed" && rig.server.rows[kettle]?.state == "proposed")
        #expect(names(summer) == 6 && rig.store.filed?.place == "Summer" && rig.store.offer == nil)
        let row = try #require(InboxSheetModel.filedByItself(rig.store.rows, now: Date()).first)
        #expect(row.actions.first?.id == tee && rig.store.filedAbout(row) == offer.about)
        // It taught nothing: only what the person did counts.
        await rig.store.refresh()
        #expect(rig.store.filingMemory.memory.placed?.count == 9)
    }

    private func agreed() async throws {
        await put(0..<5, on: summer)
        await rig.store.answer(try #require(rig.store.offer), yes: true)
    }

    @Test func oneCorrectionAndItAsksAgain() async throws {
        try await agreed()
        let first = link(5)
        await rig.store.refresh()
        #expect(rig.server.rows[first]?.state == "applied")
        _ = await rig.store.undo(rig.action(first))
        #expect(rig.store.filingMemory.memory.agreed == [])
        let next = link(6)
        await rig.store.refresh()
        #expect(rig.server.rows[next]?.state == "proposed" && rig.store.offer == nil)
    }

    @Test func movingOneToAnotherListIsACorrectionToo() async throws {
        try await agreed()
        let first = link(5)
        await rig.store.refresh()
        let item = try #require(rig.items.first { $0.name.hasPrefix("Long") })
        #expect(rig.server.rows[first]?.state == "applied" && item.list?.id == summer.id)
        item.list = gym
        try rig.phone.context.save()
        let next = link(6)
        await rig.store.refresh()
        #expect(rig.store.filingMemory.memory.agreed == [] && rig.server.rows[next]?.state == "proposed")
    }

    /// Not Now, "Always ask", a list others joined since, one the server wants looked at and something started in another list.
    @Test func whatIsNotSureIsAsked() async throws {
        await put(0..<5, on: summer)
        await rig.store.answer(try #require(rig.store.offer), yes: false)
        #expect(rig.store.offer == nil && rig.store.filingMemory.memory.agreed == nil)
        await put(5..<10, on: summer)
        await rig.store.answer(try #require(rig.store.offer), yes: true)

        rig.server.levels = [["type": "link", "level": "ask", "can_file": false]]
        let id = link(11)
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        rig.server.levels = []
        rig.server.rows[id]?.match = ["policy_reasons": ["possible_duplicate"]]
        rig.server.rows[id]?.version += 1
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        rig.server.rows[id]?.match = nil
        rig.server.rows[id]?.version += 1
        summer.isArchived = true
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        summer.isArchived = false
        summer.isSharedRemotely = true
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed", "The yes was for a list only this person sees")
        summer.isSharedRemotely = false
        rig.v2 = false
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        rig.v2 = true
        // Offline when it was to be filed, it goes the next time.
        rig.server.failures["inbox_choose"] = URLError(.notConnectedToInternet)
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "applied" && names(summer) == 11)
    }

    @Test func forgettingStopsItAndNothingOldIsLearnedAgain() async throws {
        try await agreed()
        rig.store.forgetLearning()
        let id = link(5)
        await rig.store.refresh()
        let model = InboxChoiceModel.make(action: rig.action(id), store: rig.store, details: nil)
        #expect(rig.server.rows[id]?.state == "proposed" && rig.store.offer == nil && !model.suggestions.contains { $0.reason == "pattern" })
        #expect(rig.store.filingMemory.memory.placed == nil)
    }

    /// The same from a photo: what the reading says it is, who makes it and what it would be kept under.
    @Test func aPhotoTeachesTheSameWay() async throws {
        func photo(_ title: String, _ maker: String) -> UUID {
            rig.server.add("item.save", ["new_ids": ["item": .string(UUID().uuidString.lowercased())], "title": .string(title),
                                         "facts": ["v": 1, "type": "trainers", "concepts": ["shoes"],
                                                   "fields": [["id": "f1", "label": "Brand", "kind": "text", "text": .string(maker), "basis": "printed"]]]])
        }
        for title in ["Red pair", "Blue pair", "Canvas pair", "High pair", "Low pair"] {
            let id = photo(title, "Marlow")
            await rig.store.refresh()
            _ = await rig.store.choose(rig.action(id), at(gym))
        }
        #expect(rig.store.offer?.about == "Trainers from Marlow")
        await rig.store.answer(try #require(rig.store.offer), yes: true)
        let (same, other) = (photo("White pair", "Marlow"), photo("White pair", "Hatch"))
        await rig.store.refresh()
        #expect(rig.server.rows[same]?.state == "applied" && rig.server.rows[other]?.state == "proposed" && names(gym) == 6)
    }
}
