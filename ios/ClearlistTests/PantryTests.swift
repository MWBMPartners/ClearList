//
//  PantryTests.swift
//  ClearlistTests
//
//  The pantry: `PantryVectors.json`, where it is kept, who sees it and what the export holds. Made-up data.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private final class PantryBundleToken {}

private struct Vectors: Decodable {
    struct Made: Decodable { var name: String, `in`: Pantry.Entry, expect: Pantry.Entry? }
    struct Saving: Decodable { var name: String, entries: [Pantry.Entry], save: Pantry.Entry, expect: [Pantry.Entry] }
    struct Have: Decodable { var name: String, today: String, names: [String], entries: [Pantry.Entry], expect: [String: String] }
    struct Words: Decodable {
        var name: String, today: String, entry: Pantry.Entry, days: Int, old: Bool, detail: String, mayHave: String
    }
    var made: [Made], saving: [Saving], have: [Have], words: [Words]

    static func load() throws -> Vectors {
        let url = Bundle(for: PantryBundleToken.self).url(forResource: "PantryVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("PantryVectors.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }
}

struct PantryVectorTests {
    @Test func made() throws {
        for c in try Vectors.load().made {
            #expect(Pantry.entry(id: c.in.id, name: c.in.name, quantity: c.in.quantity, day: c.in.day) == c.expect, "\(c.name)")
        }
    }

    @Test func saving() throws {
        for c in try Vectors.load().saving {
            #expect(Pantry.sorted(Pantry.saving(c.save, to: c.entries)) == c.expect, "\(c.name)")
        }
    }

    @Test func have() throws {
        for c in try Vectors.load().have {
            #expect(Pantry.have(c.names, entries: c.entries, today: c.today).mapValues(\.id) == c.expect, "\(c.name)")
        }
    }

    @Test func words() throws {
        for c in try Vectors.load().words {
            #expect(Pantry.age(c.entry, today: c.today) == c.days && Pantry.isOld(c.entry, today: c.today) == c.old, "\(c.name)")
            #expect(Pantry.detail(c.entry, today: c.today) == c.detail, "\(c.name)")
            #expect(Pantry.mayHave(c.entry, today: c.today) == c.mayHave, "\(c.name)")
        }
    }
}

@MainActor
struct PantryStoreTests {
    private func entry(_ id: String, _ name: String) -> Pantry.Entry { Pantry.Entry(id: id, name: name, day: "2026-12-22") }

    @Test func eachAccountSeesItsOwnAndDeletionRemovesOnlyThat() throws {
        let name = "pantry-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let guest = PantryStore(scope: "guest", defaults: defaults)
        let a = PantryStore(scope: "A", defaults: defaults), b = PantryStore(scope: "b", defaults: defaults)

        guest.save(entry("1", "Rice"))
        #expect(a.entries().map(\.name) == ["Rice"], "what was noted signed out moves to the account")
        #expect(guest.entries().isEmpty && b.entries().isEmpty)
        b.save(entry("2", "Eggs"))
        a.save(entry("3", "Milk"))
        a.remove("1")
        #expect(a.entries().map(\.name) == ["Milk"])

        AccountDataMigration.removeDeletedAccountConsent(scope: "a", defaults: defaults)
        #expect(a.entries().isEmpty && b.entries().map(\.name) == ["Eggs"])
    }

    @Test func theExportHoldsIt() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, Recipe.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let data = try DeviceExport.json(in: container.mainContext, pantry: [
            Pantry.Entry(id: "1", name: "Rice", quantity: "500 g", day: "2026-12-22"),
        ])
        let document = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let rows = try #require(document["pantry"] as? [[String: String]])
        #expect(rows == [["name": "Rice", "quantity": "500 g", "noted_on": "2026-12-22"]])
    }
}
