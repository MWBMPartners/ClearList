//
//  ItemLinkTests.swift
//  ClearlistTests
//
//  Links on items (holiday plan M1): the shared link rules (one table on iOS,
//  Android and the server), the server's bounds, how `link` syncs on shared
//  lists, copies, bulk upserts grouped by column set, item names from a page's
//  title, and preview prices in ISO minor units. No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A link of exactly `scalars` Unicode scalars.
private func link(ofLength scalars: Int) -> String {
    let base = "https://example.com/"
    return base + String(repeating: "a", count: scalars - base.unicodeScalars.count)
}

/// A link of exactly `scalars` Unicode scalars (not UTF-16 units or bytes) whose
/// path holds astral emoji: the server's CHECK counts code points.
private func astralLink(ofLength scalars: Int) -> String {
    let base = "https://example.com/"
    let emoji = "\u{1F600}\u{1F375}\u{1F9C1}"   // 3 scalars, 6 UTF-16 units, 12 UTF-8 bytes
    let filler = String(repeating: "a", count: scalars - base.unicodeScalars.count - emoji.unicodeScalars.count)
    return base + emoji + filler
}

private let kettle = "https://example.com/kettle"

@MainActor
@Suite struct ItemLinkTests {

    // MARK: Link rules (docs/plans/designs/M1-links.md §2)

    @Test func linkRulesMatchTheSharedTable() {
        // (input, allowSchemeless, output); nil output means refused. Rows with a
        // scheme answer the same either way, so they run with both.
        let same: [(String, String?)] = [
            ("https://www.johnlewis.com/le-creuset/p123", "https://www.johnlewis.com/le-creuset/p123"),
            ("  https://Example.COM/Path?q=1#frag \n", "https://example.com/Path?q=1#frag"),
            ("HTTPS://example.com", "https://example.com/"),
            ("https://example.com:443/a", "https://example.com/a"),
            ("https://example.com.:443", "https://example.com/"),
            ("https://example.com?x=1", "https://example.com/?x=1"),
            ("https://example.com/café", "https://example.com/café"),
            ("https://xn--bcher-kva.de/", "https://xn--bcher-kva.de/"),
            ("https://shop.example.co.uk/", "https://shop.example.co.uk/"),
            ("http://example.com/", nil), ("ftp://example.com", nil), ("javascript:alert(1)", nil),
            ("localhost:3000", nil),
            ("https://example.com:8443/", nil), ("https://user:pw@example.com/", nil),
            ("https://localhost/", nil), ("https://printer.local/", nil), ("https://db.internal/", nil),
            ("https://1.0.0.127.in-addr.arpa/", nil),
            ("https://127.0.0.1/", nil), ("https://2130706433/", nil), ("https://0x7f.1/", nil), ("https://[::1]/", nil),
            ("https://127.0.0.0x1/", nil), ("https://1.0x7f/", nil), ("https://127.0.0.0X1/", nil),
            ("https://1.0x/", nil), ("https://example.0xAbC/", nil), ("https://example.0xg/", "https://example.0xg/"),
            ("https://example.0x1.com/", "https://example.0x1.com/"), ("https://10.0.0.1./", nil),
            ("https://exa mple.com/", nil), ("https://example.com/a b", nil), ("https://example.com/\u{200B}x", nil),
            ("https://bücher.de/", nil), ("https://a_b.example.com/", nil), ("https://-bad-.com/", nil),
            ("https://example/", nil),
            ("https://example.com\\@evil.com/", nil), ("https://example.com\\\\@evil.com/", nil),
            ("https:/example.com", nil), ("https://", nil),
            (link(ofLength: 2048), link(ofLength: 2048)), (link(ofLength: 2049), nil),
            (astralLink(ofLength: 2048), astralLink(ofLength: 2048)), (astralLink(ofLength: 2049), nil),
        ]
        for (input, output) in same {
            for allowSchemeless in [false, true] {
                #expect(LinkURL.normalized(input, allowSchemeless: allowSchemeless) == output,
                        "\(input.debugDescription) allowSchemeless: \(allowSchemeless)")
            }
        }
        // Without a scheme: only the Item Details field adds https://.
        #expect(LinkURL.normalized("example.com/item", allowSchemeless: true) == "https://example.com/item")
        #expect(LinkURL.normalized("example.com/item", allowSchemeless: false) == nil)
        #expect(LinkURL.normalized("www.example.com", allowSchemeless: false) == nil)
        // Every answer is already normal.
        for (_, output) in same {
            guard let output else { continue }
            #expect(LinkURL.normalized(output) == output)
            #expect(ServerBounds.link(output) == output)
        }
    }

    @Test func aPastedLinkIsALinkNotABulkPaste() {
        let pasted = "https://example.com/a,b,c,d"
        #expect(AddBarPaste.link(from: "", to: pasted) == pasted)
        #expect(AddBarPaste.items(from: "", to: pasted) != nil)   // why the link is checked first
        #expect(AddBarPaste.link(from: "  ", to: "  " + pasted) == pasted)
        // Only into an empty bar, only the whole input, only https.
        #expect(AddBarPaste.link(from: "Milk", to: "Milk " + pasted) == nil)
        #expect(AddBarPaste.link(from: "", to: "Look at https://example.com/a") == nil)
        #expect(AddBarPaste.link(from: "", to: "www.example.com") == nil)
        #expect(AddBarPaste.link(from: "", to: "http://example.com/") == nil)
        // Typing it key by key never counts as a paste.
        var typed = ""
        for character in pasted {
            let next = typed + String(character)
            #expect(AddBarPaste.link(from: typed, to: next) == nil)
            typed = next
        }
        #expect(LinkURL.pastedLink("  https://Example.com/kettle\n") == "https://example.com/kettle")
        #expect(LinkURL.pastedLink("example.com/kettle") == nil)
    }

    @Test func displayHostDropsOnlyALeadingWww() {
        #expect(LinkURL.displayHost("https://www.johnlewis.com/x") == "johnlewis.com")
        #expect(LinkURL.displayHost("https://www.com/") == "www.com")
        #expect(LinkURL.displayHost("https://m.example.com/") == "m.example.com")
        #expect(LinkURL.displayHost("https://WWW.Example.com:443/a?b") == "example.com")
        #expect(LinkURL.displayHost("https://shop.www.example.com/") == "shop.www.example.com")
        #expect(LinkURL.displayHost("not a link") == nil)
    }

    @Test func editingALinkClearsSetsOrRefuses() {
        #expect(LinkURL.edit("") == .clear)
        #expect(LinkURL.edit("  \n\u{200B}") == .clear)
        #expect(LinkURL.edit("example.com/kettle") == .set("https://example.com/kettle"))
        #expect(LinkURL.edit(" HTTPS://Example.com ") == .set("https://example.com/"))
        #expect(LinkURL.edit("http://example.com/") == .invalid)
        #expect(LinkURL.edit("kettle") == .invalid)
        #expect(LinkURL.edit("https://localhost/") == .invalid)
    }

    @Test func serverBoundsKeepValidLinksAndDropOthers() {
        #expect(ServerBounds.linkLength == 2048)
        #expect(ServerBounds.link(nil) == nil)
        #expect(ServerBounds.link(kettle) == kettle)
        // Within the server's CHECK though not normal: kept as it is.
        #expect(ServerBounds.link("https://Example.COM:443/x") == "https://Example.COM:443/x")
        #expect(ServerBounds.link(link(ofLength: 2048)) == link(ofLength: 2048))
        // Dropped, never cut: a cut URL is another page.
        #expect(ServerBounds.link(link(ofLength: 2049)) == nil)
        #expect(ServerBounds.link(astralLink(ofLength: 2048)) == astralLink(ofLength: 2048))
        #expect(ServerBounds.link(astralLink(ofLength: 2049)) == nil)
        for bad in ["http://example.com/", "HTTPS://example.com/", "https://example.com/a b", "https://example.com/\n",
                    "https://example.com/\u{200B}", "https://example.com/\u{85}", "https://example.com\\x", ""] {
            #expect(ServerBounds.link(bad) == nil, "\(bad.debugDescription)")
        }
        // Brought within bounds where items are written.
        let item = ListItem(name: "Kettle")
        item.link = "https://example.com/a b"
        #expect(SyncedItemFields(item).link == nil)
        item.fitServerBounds()
        #expect(item.link == nil)
        item.link = kettle
        item.fitServerBounds()
        #expect(item.link == kettle)
    }

    // MARK: Sync (§1.4)

    @Test func linksSyncOnlyOnceSetAndClearAsNull() {
        let item = ListItem(name: "Kettle")
        let none = SyncedItemFields(item)
        #expect(none.link == nil)
        #expect(!none.fullBodyFields.keys.contains("link"))
        #expect(!SupabaseRows.item(item, listID: UUID(), userID: nil).keys.contains("link"))
        item.link = kettle
        let linked = SyncedItemFields(item)
        #expect(linked.fullBodyFields["link"] as? String == kettle)
        #expect(SupabaseRows.item(item, listID: UUID(), userID: nil)["link"] as? String == kettle)
        // An edit PATCHes the link alone; clearing sends an explicit null.
        #expect(Set(linked.changes(since: none).keys) == ["link"])
        #expect(linked.changes(since: none)["link"] as? String == kettle)
        #expect(Set(none.changes(since: linked).keys) == ["link"])
        #expect(none.changes(since: linked)["link"] is NSNull)
        #expect(linked.changes(since: linked).isEmpty)
        // A collaborator's rename keeps this device's new link…
        var renamed = none
        renamed.name = "Electric kettle"
        let merged = renamed.merging(localEdits: linked, since: none)
        #expect(merged.name == "Electric kettle" && merged.link == kettle)
        // …and their new link wins when this device didn't touch it…
        var relinked = linked
        relinked.link = "https://example.org/other"
        #expect(relinked.merging(localEdits: linked, since: linked).link == "https://example.org/other")
        // …while a local removal survives their rename.
        var renamedLinked = linked
        renamedLinked.name = "Electric kettle"
        let removed = renamedLinked.merging(localEdits: none, since: linked)
        #expect(removed.name == "Electric kettle" && removed.link == nil)
        // Applied to the model, both ways.
        let copy = ListItem(name: "Kettle")
        merged.apply(to: copy)
        #expect(copy.link == kettle && copy.name == "Electric kettle")
        removed.apply(to: copy)
        #expect(copy.link == nil)
    }

    @Test func remoteRowsCarryLinksAndOlderServersSendNone() throws {
        func row(_ extra: String) throws -> RemoteListItem {
            try JSONDecoder().decode(RemoteListItem.self, from: Data("""
            {"id":"\(UUID().uuidString.lowercased())","list_id":"\(UUID().uuidString.lowercased())","name":"Kettle",
             "quantity":1,"unit":"each","category":"other","sort_order":0,"is_checked":false,
             "updated_at":"2026-11-07T09:00:00Z"\(extra)}
            """.utf8))
        }
        let local = ListItem(name: "Kettle")
        let linked = try row(#","link":"https://example.com/kettle""#)
        #expect(linked.link == kettle)
        #expect(SyncedItemFields(linked, fallback: local).link == kettle)
        #expect(try row(#","link":null"#).link == nil)
        // A server before 20261107120000 has no such key.
        let older = try row("")
        #expect(older.link == nil)
        #expect(SyncedItemFields(older, fallback: local).link == nil)
        // A link another client stored outside the bounds is dropped on arrival.
        #expect(SyncedItemFields(try row(#","link":"http://example.com/""#), fallback: local).link == nil)
    }

    @Test func journalEntriesWithoutLinksStillDecode() throws {
        let itemID = UUID(), listID = UUID(), revision = UUID()
        // A journal written by a build before links: no "link" key anywhere.
        let fields = #"{"name":"Kettle","emoji":"","quantity":1,"unit":"each","category":"other","isChecked":false,"sortOrder":0}"#
        let json = """
        {"entries":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields),"baseline":\(fields),
         "revision":"\(revision.uuidString)"}},
         "acknowledged":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields)}},"deletions":{}}
        """
        let journal = try JSONDecoder().decode(OfflineItemJournal.self, from: Data(json.utf8))
        let entry = try #require(journal.entries[itemID.uuidString])
        #expect(entry.fields.name == "Kettle" && entry.fields.link == nil)
        #expect(entry.baseline?.link == nil)
        #expect(journal.acknowledged[itemID.uuidString]?.fields.link == nil)
        // A link survives the round trip, and the next PATCH carries it.
        var updated = journal
        var withLink = entry.fields
        withLink.link = kettle
        updated.record(itemID: itemID, listID: listID, fields: withLink, baseline: entry.baseline)
        let decoded = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(updated))
        let again = try #require(decoded.entries[itemID.uuidString])
        #expect(again.fields.link == kettle)
        #expect(again.baseline.map { again.fields.changes(since: $0)["link"] as? String } == kettle)
    }

    @Test func templatesAndArchivesKeepTheLink() throws {
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Wedding gifts", emoji: "🎁", listType: .general)
        list.isPermanent = true
        context.insert(list)
        let gift = ListItem(name: "Kettle", sortOrder: 0)
        gift.link = kettle
        gift.isChecked = true
        gift.list = list
        context.insert(gift)
        let plain = ListItem(name: "Card", sortOrder: 1)
        plain.list = list
        context.insert(plain)
        try context.save()

        #expect(ListTemplates.copy(of: gift).link == kettle)
        #expect(ListTemplates.copy(of: plain).link == nil)
        let template = ListTemplates.saveAsTemplate(list, in: context)
        #expect(template.items.first { $0.name == "Kettle" }?.link == kettle)
        let started = ListTemplates.startList(from: template, in: context)
        #expect(started.items.first { $0.name == "Kettle" }?.link == kettle)
        #expect(started.items.first { $0.name == "Card" }?.link == nil)
        PermanentListCycle.archiveTripAndClear(list, in: context)
        try context.save()
        let archive = try #require(try context.fetch(FetchDescriptor<ClearList>()).first(where: \.isArchived))
        #expect(archive.items.first { $0.name == "Kettle" }?.link == kettle)
        _ = container
    }

    // MARK: Bulk upserts (§0)

    @Test func bulkUpsertsGroupRowsWithTheSameColumns() throws {
        #expect(SupabaseManager.columnGroups([]).isEmpty)
        let a: [String: Any] = ["id": "a", "name": "Tea"]
        let b: [String: Any] = ["id": "b", "name": "Kettle", "link": kettle]
        let c: [String: Any] = ["id": "c", "name": "Cake", "due_at": "2026-11-07T18:00:00Z"]
        let d: [String: Any] = ["id": "d", "name": "Milk"]
        let e: [String: Any] = ["id": "e", "name": "Toaster", "link": kettle]
        let groups = SupabaseManager.columnGroups([a, b, c, d, e])
        // One group per key set, in order of first appearance, rows in order.
        #expect(groups.map { $0.map { $0["id"] as? String ?? "" } } == [["a", "d"], ["b", "e"], ["c"]])
        for group in groups { #expect(Set(group.map { Set($0.keys) }).count == 1) }
        #expect(SupabaseManager.columnGroups([a, d]).count == 1)

        // A real list mixing items with and without links, due dates and assignees.
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Party")
        context.insert(list)
        let names = ["Cups", "Kettle", "Cake", "Plates", "Toaster"]
        for (index, name) in names.enumerated() {
            let item = ListItem(name: name, sortOrder: index)
            if name == "Kettle" || name == "Toaster" { item.link = kettle }
            if name == "Cake" { item.dueDate = Date(timeIntervalSince1970: 1_792_951_200) }
            item.list = list
            context.insert(item)
        }
        // A shared list's full rows carry links and due dates only once set.
        let shared = list.items.sorted { $0.sortOrder < $1.sortOrder }
            .map { SupabaseRows.item($0, listID: list.id, userID: "user-1") }
        let rows = SupabaseManager.columnGroups(shared)
        #expect(rows.count == 3)
        #expect(rows.map(\.count).reduce(0, +) == names.count)
        for group in rows { #expect(Set(group.map { Set($0.keys) }).count == 1) }
        // The personal backup's rows are the owner's alone and carry every
        // optional column (null when unset), so they are one group.
        let snapshot = SupabaseSyncService.Snapshot(list, userID: "user-1")
        let backup = SupabaseManager.columnGroups(snapshot.items)
        #expect(backup.count == 1 && backup[0].count == names.count)
        _ = container
    }

    @Test func bulkUpsertsSendOnePostPerColumnGroup() async throws {
        final class Recorder: @unchecked Sendable {
            private let lock = NSLock()
            private var seen: [(path: String, method: String, prefer: String?, rows: [[String: Any]])] = []
            func add(_ request: URLRequest) {
                let rows = (request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [[String: Any]]) ?? []
                lock.lock(); defer { lock.unlock() }
                seen.append((request.url?.path ?? "", request.httpMethod ?? "", request.value(forHTTPHeaderField: "Prefer"), rows))
            }
            var all: [(path: String, method: String, prefer: String?, rows: [[String: Any]])] {
                lock.lock(); defer { lock.unlock() }
                return seen
            }
        }
        let recorder = Recorder()
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: "user-1")
        let manager = SupabaseManager(transport: { request in
            recorder.add(request)
            let response = HTTPURLResponse(url: request.url!, statusCode: 201, httpVersion: nil, headerFields: nil)!
            return (Data(), response)
        }, session: session)
        let rows: [[String: Any]] = [
            ["id": "a", "name": "Tea"],
            ["id": "b", "name": "Kettle", "link": kettle],
            ["id": "c", "name": "Cake", "due_at": "2026-11-07T18:00:00Z"],
            ["id": "d", "name": "Milk"],
            ["id": "e", "name": "Toaster", "link": kettle],
        ]
        try await manager.upsertListItemRows(rows)
        try await manager.upsertListRows([["id": "l1", "name": "A"], ["id": "l2", "name": "B"]])
        let requests = recorder.all
        #expect(requests.count == 4)   // 3 item groups, 1 list group
        #expect(requests.allSatisfy { $0.method == "POST" && $0.prefer == "resolution=merge-duplicates,return=minimal" })
        let items = requests.prefix(3)
        #expect(items.allSatisfy { $0.path == "/rest/v1/list_items" })
        #expect(items.map { $0.rows.map { $0["id"] as? String ?? "" } } == [["a", "d"], ["b", "e"], ["c"]])
        for request in requests { #expect(Set(request.rows.map { Set($0.keys) }).count == 1) }
        #expect(requests[3].path == "/rest/v1/grocery_lists")
        #expect(requests[3].rows.count == 2)
    }

    // MARK: Item names (§4.1, §4.3)

    @Test func itemNamesComeFromTheTitleElseTheHost() {
        #expect(LinkItemNaming.name(title: "Le Creuset Signature Casserole, 24cm", host: "johnlewis.com")
                == "Le Creuset Signature Casserole, 24cm")
        #expect(LinkItemNaming.name(title: "  Le Creuset\n\tCasserole   24cm ", host: "johnlewis.com")
                == "Le Creuset Casserole 24cm")
        #expect(LinkItemNaming.name(title: nil, host: "example.com") == "example.com")
        #expect(LinkItemNaming.name(title: " \n ", host: "example.com") == "example.com")
        let long = LinkItemNaming.name(title: String(repeating: "é", count: 1200), host: "example.com")
        #expect(long.unicodeScalars.count == ServerBounds.nameLength)
        // Emoji joined with zero-width joiners stay whole.
        #expect(LinkItemNaming.name(title: "Family 👨‍👩‍👧 set", host: "example.com") == "Family 👨‍👩‍👧 set")
    }

    @Test func aLateTitleRenamesOnlyAnUntouchedHostName() {
        let host = "example.com"
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: kettle, link: kettle, title: "Kettle 1.7L")
                == "Kettle 1.7L")
        // Renamed by the user, or the link changed or removed: never overwritten.
        #expect(LinkItemNaming.lateName(current: "Our kettle", host: host, itemLink: kettle, link: kettle, title: "Kettle") == nil)
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: "https://example.com/other", link: kettle,
                                        title: "Kettle") == nil)
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: nil, link: kettle, title: "Kettle") == nil)
        // No title, or one that gives the same name: nothing to do.
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: kettle, link: kettle, title: nil) == nil)
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: kettle, link: kettle, title: "  ") == nil)
        #expect(LinkItemNaming.lateName(current: host, host: host, itemLink: kettle, link: kettle, title: host) == nil)
    }

    // MARK: Prices (§3.4, §4.1)

    @Test func previewPricesUseISOExponents() {
        #expect(MinorUnits.exponent("GBP") == 2)
        #expect(MinorUnits.exponent("JPY") == 0)
        #expect(MinorUnits.exponent("KWD") == 3)
        #expect(MinorUnits.exponent("IQD") == 3)   // ISO 4217; CLDR says 0
        #expect(MinorUnits.exponent("CLF") == 4)
        #expect(MinorUnits.exponent("jpy") == 0)
        #expect(MinorUnits.exponent("EUR") == 2)
        let gb = Locale(identifier: "en_GB")
        #expect(MinorUnits.text(23900, code: "GBP", locale: gb) == "£239.00")
        // en_GB's symbol for the yen is "JP¥" (CLDR); "¥" is en_US's.
        #expect(MinorUnits.text(1500, code: "JPY", locale: gb) == "JP¥1,500")
        #expect(MinorUnits.text(1500, code: "JPY", locale: Locale(identifier: "en_US")) == "¥1,500")
        #expect(MinorUnits.text(1234, code: "KWD", locale: gb) == "KWD\u{00A0}1.234")
        #expect(MinorUnits.text(1299, code: "EUR", locale: Locale(identifier: "de_DE")) == "12,99\u{00A0}€")
    }
}
