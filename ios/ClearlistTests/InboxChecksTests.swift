//
//  InboxChecksTests.swift
//  ClearlistTests
//
//  The Smart Inbox proactive checks (S2-05) in Swift, on the same vectors as the server's `_shared/inbox/checks.ts`
//  (`ProactiveCheckVectors.json`; `supabase/tests/inbox-checks.test.mjs` runs the other side), plus what only the
//  device does: reading its own trips, receipts, recipes and shopping lists into the input. SwiftData runs in
//  memory. These await the simulator (B1): they are compiled, not yet run.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private final class ProactiveVectorsBundleToken {}

private enum ProactiveVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: ProactiveVectorsBundleToken.self).url(forResource: "ProactiveCheckVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("ProactiveCheckVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("ProactiveCheckVectors.json: \(error)")
        }
    }()

    struct Case: Decodable, Sendable, CustomTestStringConvertible {
        var name: String
        var input: InboxCheckInput
        var expected: [InboxFinding]
        var testDescription: String { name }
    }

    static let cases: [Case] = {
        let data = try! JSONSerialization.data(withJSONObject: root["cases"]!)
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return try! decoder.decode([Case].self, from: data)
    }()

    static func helpers(_ name: String) -> [[String: Any]] { (root["helpers"] as! [String: Any])[name] as! [[String: Any]] }
}

@Suite("Inbox proactive checks")
struct InboxChecksTests {
    @Test("shared vector", arguments: ProactiveVectors.cases)
    func vector(_ c: ProactiveVectors.Case) {
        #expect(InboxChecks.run(c.input) == c.expected)
    }

    @Test func vectorsCoverEveryCheckAndBothSeverities() {
        let findings = ProactiveVectors.cases.flatMap(\.expected)
        for name in InboxChecks.checkNames { #expect(findings.contains { $0.check == name }, "a vector for \(name)") }
        #expect(Set(findings.map(\.severity)) == ["urgent", "digest"])
    }

    @Test func helperVectors() {
        for v in ProactiveVectors.helpers("plan_kind") {
            #expect(InboxChecks.planKind(kind: v["kind"] as? String, title: v["title"] as! String) == v["expected"] as! String)
        }
        for v in ProactiveVectors.helpers("money") {
            #expect(InboxChecks.moneyLabel(v["minor"] as! Int, v["currency"] as! String) == v["expected"] as! String)
        }
        for v in ProactiveVectors.helpers("merchant_key") {
            #expect(InboxChecks.merchantKey(v["name"] as! String) == v["expected"] as! String)
        }
        for v in ProactiveVectors.helpers("food_words") {
            #expect(InboxChecks.foodWords(v["text"] as! String) == v["expected"] as! [String], "\(v["text"] as! String)")
        }
        for v in ProactiveVectors.helpers("duration") {
            #expect(InboxChecks.durationLabel(v["minutes"] as! Int) == v["expected"] as! String)
        }
    }

    @Test func inputOrderDoesNotChangeTheFindings() {
        for c in ProactiveVectors.cases {
            var flipped = c.input
            flipped.trips = flipped.trips?.reversed().map { trip in
                var t = trip
                t.plans.reverse()
                return t
            }
            flipped.receipts?.reverse()
            flipped.recipes?.reverse()
            #expect(InboxChecks.run(flipped) == c.expected, "\(c.name)")
        }
    }

    @Test func everyMessageIsPlainAndMakesNoCommitment() {
        for f in ProactiveVectors.cases.flatMap(\.expected) {
            #expect(f.message.count <= 420)
            #expect(!f.message.lowercased().contains("pantry"))
            #expect(!f.message.contains("cannot") && !f.message.contains("could not") && !f.message.contains("..."))
            #expect(f.message.hasSuffix("."))
            #expect(!f.message.contains("Clearlist"))
            #expect(f.refs.contains(f.link.id))
        }
        for f in ProactiveVectors.cases.filter({ $0.name.hasPrefix("recipe:") }).flatMap(\.expected) {
            #expect(f.message.contains("doesn't know what's in your cupboard"))
        }
    }

    @Test func malformedInputGivesNothing() {
        let input = InboxCheckInput(today: "2026-03-10", trips: [InboxCheckTrip(id: "t", title: "T", plans: [
            InboxCheckPlan(id: "a", title: "A", startsAt: "garbage", endsAt: "2026-03-11T12:00:00Z"),
            InboxCheckPlan(id: "b", title: "B", startsAt: "2026-03-11T25:00:00Z", endsAt: "2026-03-11T13:00:00Z"),
            InboxCheckPlan(id: "c", title: "C", startDate: "2026-13-40")])],
            receipts: [InboxCheckReceipt(id: "r", merchant: "X", date: "nope", currency: "GBP", totalMinor: 1000)])
        #expect(InboxChecks.run(input).isEmpty)
        #expect(InboxChecks.run(InboxCheckInput(today: "tomorrow")).isEmpty)
    }

    @Test func aLongTitleIsCut() {
        let long = String(repeating: "x", count: 500)
        let input = InboxCheckInput(today: "2026-03-10", trips: [InboxCheckTrip(id: "t", title: long, plans: [
            InboxCheckPlan(id: "a", title: long, startsAt: "2026-03-11T10:00:00Z", endsAt: "2026-03-11T12:00:00Z"),
            InboxCheckPlan(id: "b", title: "b", startsAt: "2026-03-11T11:00:00Z", endsAt: "2026-03-11T13:00:00Z")])])
        let out = InboxChecks.run(input)
        #expect(out.count == 1)
        #expect(out[0].message.count < 200)
    }

    @Test func stampsCarryTheZonesOffset() throws {
        let zone = try #require(TimeZone(identifier: "Europe/Lisbon"))
        let summer = Date(timeIntervalSince1970: 1_781_000_000)
        let text = InboxCheckInputBuilder.stamp(summer, zone: zone)
        let parsed = try #require(InboxChecks.parseStamp(text))
        #expect(parsed.instant == 1_781_000_000 / 60)
        let tokyo = try #require(TimeZone(identifier: "Asia/Tokyo"))
        #expect(InboxCheckInputBuilder.stamp(Date(timeIntervalSince1970: 0), zone: tokyo) == "1970-01-01T09:00:00+09:00")
    }
}

// MARK: - This device's data

@MainActor
@Suite("Inbox proactive checks: device input")
struct InboxChecksDeviceTests {
    private func makeContext() throws -> ModelContext {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, Receipt.self, ReceiptItem.self, Recipe.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return ModelContext(container)
    }

    private let utc = TimeZone(identifier: "UTC")!
    /// 2026-03-10T09:00:00Z.
    private let now = Date(timeIntervalSince1970: 1_773_133_200)

    private func plan(_ name: String, in list: ClearList, _ start: String, _ end: String, context: ModelContext) {
        let item = ListItem(name: name, emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: list.nextSortOrder)
        item.startAt = InboxPayloads.timestamp(start)
        item.endAt = InboxPayloads.timestamp(end)
        item.dayDate = String(start.prefix(10))
        context.insert(item)
        list.items.append(item)
    }

    @Test func overlappingPlansOnATripBecomeAnUrgentFinding() throws {
        let context = try makeContext()
        let trip = TripTreeEdits.newTrip(named: "Lisbon", in: context)
        plan("Walking tour", in: trip, "2026-03-11T10:00:00Z", "2026-03-11T12:00:00Z", context: context)
        plan("Lunch", in: trip, "2026-03-11T11:30:00Z", "2026-03-11T13:00:00Z", context: context)
        let input = InboxCheckInputBuilder.input(lists: [trip], receipts: [], recipes: [], now: now, zone: utc)
        #expect(input.today == "2026-03-10")
        #expect(input.trips?.first?.plans.count == 2)
        let findings = InboxChecks.run(input)
        #expect(findings.map(\.check) == ["overlap"])
        #expect(findings.first?.severity == "urgent")
        #expect(findings.first?.link == InboxFinding.Link(kind: "trip", id: trip.id.uuidString.lowercased()))
    }

    @Test func anArchivedOrPastTripIsLeftOut() throws {
        let context = try makeContext()
        let archived = TripTreeEdits.newTrip(named: "Old", in: context)
        archived.isArchived = true
        plan("A", in: archived, "2026-03-11T10:00:00Z", "2026-03-11T12:00:00Z", context: context)
        plan("B", in: archived, "2026-03-11T11:00:00Z", "2026-03-11T13:00:00Z", context: context)
        let past = TripTreeEdits.newTrip(named: "Last month", in: context)
        plan("A", in: past, "2026-02-11T10:00:00Z", "2026-02-11T12:00:00Z", context: context)
        plan("B", in: past, "2026-02-11T11:00:00Z", "2026-02-11T13:00:00Z", context: context)
        let input = InboxCheckInputBuilder.input(lists: [archived, past], receipts: [], recipes: [], now: now, zone: utc)
        #expect(InboxChecks.run(input).isEmpty)
    }

    @Test func receiptsAreReadInMinorUnitsAndDuplicatesFound() throws {
        let context = try makeContext()
        let day = Date(timeIntervalSince1970: 1_773_046_800) // 2026-03-09T09:00:00Z
        let first = Receipt(storeName: "Pret", receiptDate: day, total: 8.45)
        let second = Receipt(storeName: "Pret", receiptDate: day, total: 8.45)
        context.insert(first)
        context.insert(second)
        let input = InboxCheckInputBuilder.input(lists: [], receipts: [first, second], recipes: [], now: now, zone: utc)
        #expect(input.receipts?.first?.totalMinor == 845)
        let findings = InboxChecks.run(input)
        #expect(findings.map(\.check) == ["duplicate_receipt"])
        #expect(findings.first?.refs.count == 2)
    }

    @Test func aListIsNotPantryStock() throws {
        let context = try makeContext()
        let recipe = Recipe(name: "Dal", ingredients: ["1 cup red lentils", "1 onion", "2 tsp turmeric"])
        recipe.createdAt = now
        context.insert(recipe)
        let shopping = ClearList(name: "Shop", emoji: "🛒", listType: .grocery)
        context.insert(shopping)
        let lentils = ListItem(name: "Red lentils", emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: 0)
        let onions = ListItem(name: "Onions", emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: 1)
        onions.isChecked = true
        context.insert(lentils)
        context.insert(onions)
        shopping.items.append(contentsOf: [lentils, onions])
        let input = InboxCheckInputBuilder.input(lists: [shopping], receipts: [], recipes: [recipe], now: now, zone: utc)
        #expect(input.listItems?.count == 2)
        let findings = InboxChecks.run(input)
        #expect(findings.map(\.check) == ["recipe_suggestion"])
        let message = try #require(findings.first?.message)
        #expect(message.contains("1 of 3 ingredients seems to be on a shopping list already"))
        #expect(message.contains("doesn't know what's in your cupboard"))
        #expect(!message.lowercased().contains("pantry"))
    }
}
