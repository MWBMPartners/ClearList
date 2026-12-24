//
//  ListTidyTests.swift
//  ClearlistTests
//
//  How Lists keeps itself tidy (docs/groups/DESIGN.md D49), from `ListTidyVectors.json`: the same cases run on Android
//  (`ListTidyTest`).
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct ListTidyTests {
    struct Vectors: Decodable {
        struct Entry: Decodable { var id, name, kind: String; var shared, pinned: Bool }
        struct Folder: Decodable { var id, name: String; var shared: Bool }
        struct Use: Decodable { var id: String; var lastUsed: Double; var pinned, permanent, dayAhead: Bool }
        struct Filters: Decodable { var name: String; var lists: [Entry]; var expected: [String] }
        struct Quiet: Decodable { var name: String; var now: Double; var lists: [Use]; var expected: [String] }
        struct Suggested: Decodable { var into, new: String?; var lists, keys: [String] }
        struct Suggestion: Decodable { var name: String; var lists: [Entry]; var folders: [Folder]; var dismissed: [String]; var expected: Suggested? }
        var filters: [Filters]
        var quiet: [Quiet]
        var suggestions: [Suggestion]
    }

    private static let vectors: Vectors = {
        let url = URL(filePath: #filePath).deletingLastPathComponent().appending(path: "ListTidyVectors.json")
        return try! JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }()

    private static func entries(_ lists: [Vectors.Entry]) -> [ListTidy.Entry] {
        lists.map { ListTidy.Entry(id: $0.id, name: $0.name, kind: ListFilter(rawValue: $0.kind)!, isShared: $0.shared, isPinned: $0.pinned) }
    }

    @Test func theFiltersOffered() {
        for one in Self.vectors.filters {
            #expect(ListTidy.filters(Self.entries(one.lists)).map(\.rawValue) == one.expected, "\(one.name)")
        }
    }

    @Test func theListsNotUsedLately() {
        for one in Self.vectors.quiet {
            let quiet = ListTidy.quiet(one.lists, now: Date(timeIntervalSince1970: one.now),
                                       lastUsed: { Date(timeIntervalSince1970: $0.lastUsed) },
                                       stays: { $0.pinned || $0.permanent || $0.dayAhead })
            #expect(quiet.map(\.id) == one.expected, "\(one.name)")
        }
    }

    @Test func theFolderSuggested() {
        for one in Self.vectors.suggestions {
            let found = ListTidy.suggestion(Self.entries(one.lists),
                                            folders: one.folders.map { ListTidy.Folder(id: $0.id, name: $0.name, isShared: $0.shared) },
                                            dismissed: Set(one.dismissed))
            #expect(found?.folder == one.expected?.into && found?.lists == one.expected?.lists && found?.keys == one.expected?.keys, "\(one.name)")
            if let new = one.expected?.new { #expect(found?.name == new, "\(one.name)") }
        }
    }

    @Test func aFilterShowsItsOwnLists() {
        let shop = ListTidy.Entry(id: "a", name: "Shop", kind: .grocery, isShared: true)
        #expect(shop.matches(.all) && shop.matches(.shared) && shop.matches(.grocery) && !shop.matches(.trip))
    }
}
