//
//  ViewsRuntimeTests.swift
//  ClearlistTests
//
//  What the B6 simplification (views runtime) must leave as it was, pinned before it: the order of the sorts that
//  stopped building id strings (IOS-E03: each is checked against the same sort written as it was, ties included),
//  `EmojiMatchingService.bestMatch` for every tier (IOS-E10), and the values the Home, list detail and trip screens
//  derive and now work out once per render (IOS-E04, E08, E09).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash (written in
/// either case), then some at random: every comparison a sort's tie-break meets.
private let crafted: [UUID] = [
    "00000000-0000-4000-8000-00000000000A", "00000000-0000-4000-8000-000000000009", "00000000-0000-4000-8000-00000000000b",
    "A0000000-0000-4000-8000-000000000000", "90000000-0000-4000-8000-000000000000", "b0000000-0000-4000-8000-000000000000",
    "0000000a-0000-4000-8000-000000000000", "00000009-0000-4000-8000-000000000000", "00000000-a000-4000-8000-000000000000",
    "00000000-9000-4000-8000-000000000000", "00000000-0000-4000-F000-000000000000", "00000000-0000-4000-8000-F00000000000",
    "00000000-0000-4000-8000-100000000000", "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF", "ffffffff-ffff-4fff-bfff-fffffffffffe",
    "00000000-0000-0000-0000-000000000000",
].map { UUID(uuidString: $0)! } + (0..<24).map { _ in UUID() }

private func container() throws -> ModelContainer {
    try ModelContainer(for: ClearList.self, ListItem.self, HouseholdMember.self, Receipt.self,
                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
}

// MARK: - The order of the sorts that built id strings (IOS-E03)

@MainActor
@Suite struct ViewOrderTests {
    /// `orderedItems`: sort order, then the id.
    @Test func itemsKeepTheirOrderOnTies() throws {
        let list = ClearList(name: "Order")
        for (index, id) in crafted.enumerated() {
            list.items.append(ListItem(id: id, name: "Item \(index)", sortOrder: index % 3))
        }
        let before = list.items.sorted { ($0.sortOrder, $0.id.uuidString) < ($1.sortOrder, $1.id.uuidString) }
        #expect(list.orderedItems.map(\.id) == before.map(\.id))
        #expect(Set(before.map(\.sortOrder)).count == 3 && before.map(\.id) != list.items.map(\.id))
    }

    /// `inHomeOrder`: pinned first, then the most recently updated, then the id.
    @Test func homeListsKeepTheirOrderOnTies() throws {
        let early = Date(timeIntervalSince1970: 1_700_000_000), late = early.addingTimeInterval(60)
        let lists = crafted.enumerated().map { index, id -> ClearList in
            let list = ClearList(name: "List \(index)", isPinned: index % 4 == 0, updatedAt: index % 3 == 0 ? early : late)
            list.id = id
            return list
        }
        let before = lists.sorted {
            ($0.isPinned ? 0 : 1, $1.updatedAt, $0.id.uuidString) < ($1.isPinned ? 0 : 1, $0.updatedAt, $1.id.uuidString)
        }
        #expect(ClearList.inHomeOrder(lists).map(\.id) == before.map(\.id))
        #expect(ClearList.inHomeOrder(lists.reversed()).map(\.id) == before.map(\.id), "Whatever order it comes in")
        #expect(before.map(\.id) != lists.map(\.id))
    }

    /// The household's one "You" is the oldest, the id breaking a tie; the others go.
    @Test func theOneCurrentUserIsTheOldestOnTies() throws {
        let when = Date(timeIntervalSince1970: 1_700_000_000)
        for ids in [Array(crafted.prefix(16)), Array(crafted.suffix(12)), [crafted[0], crafted[1], crafted[2]]] {
            let context = ModelContext(try container())
            for id in ids {
                let member = HouseholdMember(name: "You", isCurrentUser: true, createdAt: when)
                member.id = id
                context.insert(member)
            }
            let older = HouseholdMember(name: "Older", isCurrentUser: true, createdAt: when.addingTimeInterval(-60))
            let others = HouseholdMember(name: "Sam", isCurrentUser: false, createdAt: when.addingTimeInterval(-600))
            context.insert(others)
            try HouseholdMember.ensureSingleCurrentUser(in: context)
            let kept = try context.fetch(FetchDescriptor<HouseholdMember>(predicate: #Predicate { $0.isCurrentUser == true }))
            #expect(kept.map(\.id) == [ids.min { $0.uuidString < $1.uuidString }!])
            #expect(try context.fetch(FetchDescriptor<HouseholdMember>()).count == 2, "Only the others stay")
            _ = older
        }
        // An older one beats any id.
        let context = ModelContext(try container())
        for id in crafted.prefix(5) {
            let member = HouseholdMember(name: "You", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 1_700_000_000))
            member.id = id
            context.insert(member)
        }
        let oldest = HouseholdMember(name: "Oldest", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 1_600_000_000))
        oldest.id = crafted[3]
        context.insert(oldest)
        try HouseholdMember.ensureSingleCurrentUser(in: context)
        #expect(try context.fetch(FetchDescriptor<HouseholdMember>()).map(\.name) == ["Oldest"])
    }

    /// A trip's stops: sort order in the parent, then the date, then the id.
    @Test func stopsKeepTheirOrderOnTies() throws {
        let trip = ClearList(name: "Trip")
        trip.layout = TripLayout.itinerary
        let day = Date(timeIntervalSince1970: 1_800_000_000)
        var lists = [trip]
        for (index, id) in crafted.enumerated() {
            let stop = ClearList(name: "Stop \(index)")
            stop.id = id
            stop.layout = TripLayout.itinerary
            stop.parentListID = trip.id
            stop.rootListID = trip.id
            stop.sortOrderInParent = index % 5 == 0 ? nil : index % 2
            stop.eventDate = index % 3 == 0 ? nil : day.addingTimeInterval(Double(index % 2) * 86_400)
            lists.append(stop)
        }
        let before = lists.filter { $0.parentListID == trip.id }
            .sorted { ($0.sortOrderInParent ?? 0, $0.eventDate ?? .distantFuture, $0.id.uuidString)
                    < ($1.sortOrderInParent ?? 0, $1.eventDate ?? .distantFuture, $1.id.uuidString) }
        #expect(TripTree.children(of: trip.id, in: lists).map(\.id) == before.map(\.id))
        #expect(TripTree.children(of: trip.id, in: lists.reversed()).map(\.id) == before.map(\.id))
        #expect(TripBills.scope(of: trip, in: lists).map(\.id) == [trip.id] + before.map(\.id), "The node, then its stops")
    }

    /// Plans in no stop: sort order, then the id.
    @Test func plansInNoStopKeepTheirOrderOnTies() throws {
        let stop = ClearList(name: "Stop")
        for (index, id) in crafted.enumerated() { stop.items.append(ListItem(id: id, name: "Plan \(index)", sortOrder: index % 4)) }
        let before = TripPlanEdits.plans(of: stop).sorted { ($0.sortOrder, $0.id.uuidString) < ($1.sortOrder, $1.id.uuidString) }
        #expect(TripOverviewView.sortedPlans(TripPlanEdits.plans(of: stop)).map(\.id) == before.map(\.id))
        #expect(TripOverviewView.sortedPlans(TripPlanEdits.plans(of: stop).reversed()).map(\.id) == before.map(\.id))
    }

    /// A pull's plan: lists to upload go parents first, those to remove or detach children first, each by depth and then id.
    @Test func aTreePlanKeepsItsOrderOnTies() throws {
        let root = ClearList(name: "Trip")
        root.layout = TripLayout.itinerary
        var stops: [ClearList] = [], subs: [ClearList] = []
        for (index, id) in crafted.prefix(20).enumerated() {
            let stop = ClearList(name: "Stop \(index)")
            stop.id = id
            stop.layout = TripLayout.itinerary
            stop.parentListID = root.id
            stop.rootListID = root.id
            stops.append(stop)
        }
        for (index, id) in crafted.suffix(16).enumerated() {
            let sub = ClearList(name: "Sub \(index)")
            sub.id = id
            sub.layout = TripLayout.itinerary
            sub.parentListID = stops[index % 3].id
            sub.rootListID = root.id
            subs.append(sub)
        }
        let local = [root] + stops + subs
        func depth(_ list: ClearList) -> Int { list.parentListID == root.id ? 2 : 3 }
        let ascending = local.dropFirst().sorted { (depth($0), $0.id.uuidString) < (depth($1), $1.id.uuidString) }.map(\.id)
        let descending = local.dropFirst().sorted { (depth($0), $0.id.uuidString) > (depth($1), $1.id.uuidString) }.map(\.id)
        let owner = TripTreeSync.plan(rootID: root.id, remote: [], local: local.shuffled(), hasBaseline: { _ in false }, isOwner: true)
        #expect(owner.upload == ascending, "Parents first, each level by id")
        let detached = TripTreeSync.plan(rootID: root.id, remote: [], local: local.shuffled(), hasBaseline: { _ in true }, isOwner: true)
        #expect(detached.detach == descending, "Children first")
        let member = TripTreeSync.plan(rootID: root.id, remote: [], local: local.shuffled(), hasBaseline: { _ in false }, isOwner: false)
        #expect(member.remove == descending, "Children first")
        let readopt = TripTreeSync.readoptCandidates(rootID: root.id, in: local.shuffled(), scope: AccountDataMigration.unassignedBackup)
        #expect(readopt.map(\.id) == ascending, "Parents first, each level by id")
    }
}

// MARK: - EmojiMatchingService.bestMatch (IOS-E10)

@Suite struct EmojiBestMatchTests {
    private func best(_ name: String) -> String? {
        EmojiMatchingService.bestMatch(for: name).map { "\($0.emoji) \($0.category)" }
    }

    @Test func eachTierAnswersAsItDid() {
        // Tier 0 and 1: an exact name, or an exact keyword, whatever the case and the spaces.
        #expect(best("Apples") == "🍎 produce")
        #expect(best("  APPLE ") == "🍎 produce")
        // A name beats another entry's keyword of the same text, wherever the entries stand.
        #expect(best("pepper") == "🌶️ spicesCondiments")
        #expect(best("chicken breast") == "🍗 meatSeafood")
        #expect(best("sour cream") == "🥛 dairy")
        // Tier 2: the first name prefix in the database's order (from four letters).
        #expect(best("appl") == "🍎 produce")
        #expect(best("chic") == "🍗 meatSeafood")
        #expect(best("crea") == "🥛 dairy")
        #expect(best("lemo") == "🍋 produce")
        // Tier 3: the first keyword prefix, when no name starts with it.
        #expect(best("sweetc") == "🌽 produce")
        #expect(best("caps") == "🫑 produce")
        #expect(best("praw") == "🍤 meatSeafood")
        #expect(best("ched") == "🧀 dairy")
        #expect(best("mangoe") == "🥭 produce")
        // Nothing: too short to complete, empty, or unknown.
        #expect(best("app") == nil && best("ap") == nil && best("tin") == nil && best("pan") == nil)
        #expect(best("") == nil && best("   ") == nil && best("zzzzzz") == nil)
    }

    /// Every name, keyword-free prefix and spelling of the catalog answers as the ranking written out (`suggestions`
    /// puts the same entries in the same order; `exactMatch` is the exact tiers' lookup).
    @Test func everyPrefixOfEveryNameAnswersAsTheRankingSays() {
        var asked = 0
        for name in EmojiMatchingService.itemNames {
            let lowered = name.lowercased()
            for length in 1...lowered.count {
                for query in [String(lowered.prefix(length)), String(name.prefix(length)).uppercased(), " \(lowered.prefix(length)) "] {
                    let key = EmojiMatchingService.key(for: query)
                    let expected: (emoji: String, category: AisleCategory)?
                    if let exact = EmojiMatchingService.exactMatch(for: query) {
                        expected = exact
                    } else if key.count >= EmojiMatchingService.minimumPrefixLength,
                              let first = EmojiMatchingService.suggestions(for: query, limit: 1).first {
                        expected = (first.emoji, first.category)
                    } else {
                        expected = nil
                    }
                    let found = EmojiMatchingService.bestMatch(for: query)
                    #expect(found?.emoji == expected?.emoji && found?.category == expected?.category, "\(query)")
                    asked += 1
                }
            }
        }
        #expect(asked > 3_000)
    }
}

// MARK: - What the screens derive, once per render (IOS-E04, E08, E09)

@MainActor
@Suite struct ViewDerivedValuesTests {
    /// Home's archive: the archived top-level lists and every orphan, newest first, those not shown left out.
    @Test func homeArchiveListsWhatItListedAndTheListsAreWhatTheyWere() throws {
        let trip = ClearList(name: "Trip")
        trip.layout = TripLayout.itinerary
        trip.isArchived = true
        let stop = ClearList(name: "Stop", isArchived: true)
        stop.layout = TripLayout.itinerary
        stop.parentListID = trip.id
        stop.rootListID = trip.id
        let orphan = ClearList(name: "Orphan", isArchived: true)
        orphan.layout = TripLayout.itinerary
        orphan.parentListID = UUID()
        orphan.rootListID = UUID()
        let old = Date(timeIntervalSince1970: 1_700_000_000)
        let plain = ClearList(name: "Plain", isArchived: true, updatedAt: old)
        let hidden = ClearList(name: "Hidden", isArchived: true, updatedAt: old.addingTimeInterval(1_000))
        trip.updatedAt = old.addingTimeInterval(10)
        orphan.updatedAt = old.addingTimeInterval(20)
        let everyList = [trip, stop, orphan, plain, hidden]
        let stored = [trip, stop, orphan, plain, hidden]
        func shown(_ list: ClearList) -> Bool { list.id != hidden.id }
        let before = TripTree.archiveShown(stored.filter(shown), allLists: everyList).filter(shown).sorted { $0.updatedAt > $1.updatedAt }
        #expect(HomeView.archived(stored: stored, all: everyList, isShown: shown).map(\.name) == before.map(\.name))
        #expect(before.map(\.name) == ["Orphan", "Trip", "Plain"])
    }

    /// List detail's filter: the one chosen, unless the person it names has nothing now.
    @Test func theActiveFilterIsTheChosenOneUnlessItsPersonHasNothing() throws {
        let given = ListItem(name: "Milk", assignedTo: "u:sam")
        let loose = ListItem(name: "Eggs")
        let items = [given, loose]
        func key(_ item: ListItem) -> String? { item.assigneeKey }
        let sam = try #require(key(given))
        #expect(PersonFilter.everyone.active(in: items) == .everyone)
        #expect(PersonFilter.nobody.active(in: items) == .nobody)
        #expect(PersonFilter.nobody.active(in: []) == .nobody)
        #expect(PersonFilter.person(sam).active(in: items) == .person(sam))
        #expect(PersonFilter.person("someone-else").active(in: items) == .everyone, "Nobody has anything of theirs")
        #expect(PersonFilter.person(sam).active(in: [loose]) == .everyone)
        #expect(PersonFilter.person(sam).active(in: []) == .everyone)
        // What it keeps, through the filter.
        #expect(items.filter(PersonFilter.person(sam).active(in: items).includes).map(\.name) == ["Milk"])
        #expect(items.filter(PersonFilter.nobody.active(in: items).includes).map(\.name) == ["Eggs"])
    }

    /// The set of links the screen primes previews for.
    @Test func theLinkSetIsTheItemsLinks() {
        let one = ListItem(name: "A"), two = ListItem(name: "B"), same = ListItem(name: "C"), none = ListItem(name: "D")
        one.link = "https://example.com/a"
        two.link = "https://example.com/b"
        same.link = "https://example.com/a"
        #expect(ListDetailView.links(of: [one, two, same, none]) == ["https://example.com/a", "https://example.com/b"])
        #expect(ListDetailView.links(of: [none]).isEmpty)
    }
}
