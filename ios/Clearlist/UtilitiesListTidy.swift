//
//  UtilitiesListTidy.swift
//  Clearlist
//
//  How Lists keeps itself tidy (docs/groups/DESIGN.md D49): which filters it offers, which lists fold into "Not Used
//  Lately", and which folder it suggests. Pure; tests: `ListTidyVectors.json`. Android: `ListTidy`.
//

import Foundation

/// A filter of Lists. The kinds are in the order they are shown.
nonisolated enum ListFilter: String, CaseIterable, Identifiable, Sendable {
    case all, shared, grocery, todo, packing, gift, trip, project, other

    var id: String { rawValue }

    var title: String {
        switch self {
        case .all: "All"
        case .shared: "Shared"
        case .grocery: "Groceries"
        case .todo: "To-Do"
        case .packing: "Packing"
        case .gift: "Gifts"
        case .trip: "Trips"
        case .project: "Projects"
        case .other: "Other"
        }
    }
}

nonisolated enum ListTidy {
    /// Fewer lists than this need no tidying.
    static let enoughLists = 8
    static let quietAfter: TimeInterval = 30 * 86_400
    static let fewestQuiet = 3

    /// A list on Lists.
    struct Entry: Equatable, Sendable {
        var id: String
        var name: String
        var kind: ListFilter
        var isShared = false
        var isPinned = false

        func matches(_ filter: ListFilter) -> Bool { filter == .all || (filter == .shared ? isShared : kind == filter) }
    }

    /// Empty when there is nothing to choose between.
    static func filters(_ lists: [Entry]) -> [ListFilter] {
        guard lists.count >= enoughLists else { return [] }
        let kinds = Set(lists.map(\.kind))
        let isMixed = Set(lists.map(\.isShared)).count > 1
        let offered = ListFilter.allCases.filter { $0 == .shared ? isMixed : kinds.count > 1 && kinds.contains($0) }
        return offered.isEmpty ? [] : [.all] + offered
    }

    /// The lists not used for 30 days. `stays`: pinned, permanent, or with a day to come; asked only about old lists.
    static func quiet<List>(_ lists: [List], now: Date, lastUsed: (List) -> Date, stays: (List) -> Bool) -> [List] {
        guard lists.count >= enoughLists else { return [] }
        let quiet = lists.filter { now.timeIntervalSince(lastUsed($0)) >= quietAfter && !stays($0) }
        return quiet.count >= fewestQuiet ? quiet : []
    }

    // MARK: Folders

    struct Folder: Equatable, Sendable {
        var id: String
        var name: String
        var isShared = false
    }

    struct Suggestion: Equatable, Sendable {
        /// The folder there is; nil: a new one.
        var folder: String?
        var name: String
        var lists: [String]
        /// What "Not Now" remembers.
        var keys: [String]
    }

    private static let fewestSharingAWord = 3
    private static let fewestOfAKind = 4
    private static let kindsWithAFolder: [ListFilter] = [.grocery, .packing, .gift, .trip, .project]
    /// Words (`DestinationSuggest.words`) that say what sort of list it is, not what it is about.
    private static let generic: Set<String> = DestinationSuggest.filler.union([
        "shopping", "shop", "grocery", "todo", "task", "packing", "pack", "gift", "present", "idea", "trip", "project", "plan",
        "thing", "stuff", "item", "note", "weekly", "week", "daily", "day", "monthly", "month", "year", "today", "tomorrow",
        "old", "next", "last", "first", "other", "more", "extra", "big", "small", "best", "general", "misc", "random", "copy", "test",
    ])

    static func suggestion(_ lists: [Entry], folders: [Folder], dismissed: Set<String>) -> Suggestion? {
        let free = lists.filter { !$0.isPinned }.map { (list: $0, words: Set(DestinationSuggest.words($0.name))) }
        let named = folders.map { (folder: $0, words: Set(DestinationSuggest.words($0.name)).subtracting(DestinationSuggest.filler)) }
            .filter { !$0.words.isEmpty }

        // 1. A folder there is, whose name the list's name holds.
        let open = named.filter { !$0.folder.isShared }
            .sorted { ($1.words.count, $0.folder.name, $0.folder.id) < ($0.words.count, $1.folder.name, $1.folder.id) }
        var into: [String: Suggestion] = [:]
        for (list, words) in free {
            guard let folder = open.first(where: { $0.words.isSubset(of: words) })?.folder else { continue }
            let key = "into:\(folder.id):\(list.id)"
            guard !dismissed.contains(key) else { continue }
            var found = into[folder.id] ?? Suggestion(folder: folder.id, name: folder.name, lists: [], keys: [])
            found.lists.append(list.id)
            found.keys.append(key)
            into[folder.id] = found
        }
        if let best = into.values.min(by: { ($1.lists.count, $0.name, $0.folder!) < ($0.lists.count, $1.name, $1.folder!) }) { return best }
        guard lists.count >= enoughLists else { return nil }

        // 2. A new one, for a word several names share.
        func isNew(_ word: String) -> Bool { !named.contains { $0.words == [word] } }
        var sharing: [String: [Entry]] = [:]
        for (list, words) in free {
            for word in words where word.count >= 3 && !generic.contains(word) && Int(word) == nil { sharing[word, default: []].append(list) }
        }
        let word = sharing.filter { $0.value.count >= fewestSharingAWord && !dismissed.contains("word:\($0.key)") && isNew($0.key) }
            .min { ($1.value.count, $0.key) < ($0.value.count, $1.key) }
        if let (word, lists) = word {
            return Suggestion(name: spelling(of: word, in: lists[0].name), lists: lists.map(\.id), keys: ["word:\(word)"])
        }

        // 3. A new one for a kind.
        let kind = kindsWithAFolder.map { kind in (kind: kind, lists: free.filter { $0.list.kind == kind }.map(\.list.id)) }
            .filter { $0.lists.count >= fewestOfAKind && !dismissed.contains("kind:\($0.kind.rawValue)") }
            .filter { kind in DestinationSuggest.words(kind.kind.title).allSatisfy(isNew) }
            .enumerated().min { ($1.element.lists.count, $0.offset) < ($0.element.lists.count, $1.offset) }?.element
        return kind.map { Suggestion(name: $0.kind.title, lists: $0.lists, keys: ["kind:\($0.kind.rawValue)"]) }
    }

    /// `word` as it was typed in `name`, with a capital.
    private static func spelling(of word: String, in name: String) -> String {
        let typed = name.split(whereSeparator: \.isWhitespace).first { DestinationSuggest.words(String($0)).contains(word) }
        let clean = String(typed ?? Substring(word)).trimmingCharacters(in: .punctuationCharacters)
        return clean.prefix(1).uppercased() + clean.dropFirst()
    }
}
