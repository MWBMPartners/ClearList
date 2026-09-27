import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle2HomeTests {

    private static let pantry = ["Milk", "Eggs", "Bread", "Bananas", "Butter", "Cheese",
                                 "Apples", "Rice", "Pasta", "Tomatoes", "Onions", "Coffee"]

    /// `count` lists (every fifth pinned) × `itemsPerList` items, plus two templates.
    private func makeLists(_ count: Int, itemsPerList: Int, in context: ModelContext)
        -> (pinned: [ClearList], regular: [ClearList], templates: [ClearList]) {
        var pinned: [ClearList] = [], regular: [ClearList] = []
        for index in 0..<count {
            let list = ClearList(name: index == 3 ? "Weekly Shop" : "List \(index)")
            list.isPinned = index % 5 == 0
            context.insert(list)
            for itemIndex in 0..<itemsPerList {
                let item = ListItem(name: Self.pantry[(index + itemIndex) % Self.pantry.count] + " \(itemIndex)")
                item.list = list
                context.insert(item)
            }
            if list.isPinned { pinned.append(list) } else { regular.append(list) }
        }
        let templates = ["Weekly Basics", "Party"].map { name in
            let template = ClearList(name: name)
            template.isTemplate = true
            context.insert(template)
            return template
        }
        return (pinned, regular, templates)
    }

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(for: ClearList.self, Receipt.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, container.mainContext)
    }

    // MARK: Search results

    @Test func emptyOrBlankQueryShowsEverythingWithoutItemMatches() throws {
        let (container, context) = try makeContext()
        let lists = makeLists(10, itemsPerList: 3, in: context)
        for query in ["", "   "] {
            let sections = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                            templates: lists.templates, query: query)
            #expect(sections.pinned.count == 2 && sections.regular.count == 8)
            #expect(sections.templates.count == 2)
            #expect(sections.itemMatches.isEmpty)
            #expect(sections.hasAnyLists && !sections.isEmpty)
        }
        _ = container
    }

    @Test func nameMatchesAreCardsAndOtherListsSurfaceMatchingItems() throws {
        let (container, context) = try makeContext()
        let lists = makeLists(10, itemsPerList: 3, in: context)
        let byName = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                      templates: lists.templates, query: " weekly ")
        // Trimmed like list search, so the template matches too.
        #expect(byName.regular.map(\.name) == ["Weekly Shop"])
        #expect(byName.pinned.isEmpty)
        #expect(byName.templates.map(\.name) == ["Weekly Basics"])

        let byItem = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                      templates: lists.templates, query: "bread")
        #expect(byItem.pinned.isEmpty && byItem.regular.isEmpty && byItem.templates.isEmpty)
        #expect(!byItem.itemMatches.isEmpty)
        #expect(byItem.itemMatches.allSatisfy { match in
            !match.items.isEmpty && match.items.allSatisfy { $0.name.hasPrefix("Bread") }
        })

        let nothing = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                       templates: lists.templates, query: "caviar")
        #expect(nothing.isEmpty && nothing.hasAnyLists)
        _ = container
    }

    @Test func templateOnlyMatchIsNotReportedAsNoResults() throws {
        let (container, context) = try makeContext()
        let lists = makeLists(4, itemsPerList: 2, in: context)
        let sections = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                        templates: lists.templates, query: "party")
        #expect(sections.templates.map(\.name) == ["Party"])
        #expect(!sections.isEmpty)
        _ = container
    }

    // MARK: Per-keystroke cost (B-15)

    /// HomeView's `filteredLists` before cycle 2.
    private func legacyFilteredLists(_ lists: [ClearList], _ searchText: String) -> [ClearList] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return lists }
        return lists.filter { $0.name.localizedCaseInsensitiveContains(query) }
    }

    /// HomeView's `itemLevelMatches` before cycle 2 (re-runs `filteredLists`).
    private func legacyItemLevelMatches(_ lists: [ClearList], _ searchText: String) -> [(ClearList, [ListItem])] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return [] }
        let named = Set(legacyFilteredLists(lists, searchText).map(ObjectIdentifier.init))
        return lists.compactMap { list in
            guard !named.contains(ObjectIdentifier(list)) else { return nil }
            let matched = list.items.filter { $0.name.localizedCaseInsensitiveContains(query) }
            return matched.isEmpty ? nil : (list, matched)
        }
    }

    /// One render before cycle 2, in `listContent` order: every use of a computed
    /// property re-ran it, and each list row rebuilt pinned + regular to find its index.
    private func legacyRender(_ pinned: [ClearList], _ regular: [ClearList],
                              _ templates: [ClearList], searchText: String) -> Int {
        let lists = { pinned + regular }
        var work = legacyFilteredLists(lists(), searchText).count
            + legacyItemLevelMatches(lists(), searchText).count
        let shownPinned = legacyFilteredLists(lists(), searchText).filter(\.isPinned)
        let shownRegular = legacyFilteredLists(lists(), searchText).filter { !$0.isPinned }
        for row in shownPinned + shownRegular { work += lists().firstIndex { $0 === row } ?? 0 }
        work += templates.filter { $0.name.localizedCaseInsensitiveContains(searchText) }.count
        if !legacyItemLevelMatches(lists(), searchText).isEmpty {
            work += legacyItemLevelMatches(lists(), searchText).count
        }
        return work
    }

    private func currentRender(_ pinned: [ClearList], _ regular: [ClearList],
                               _ templates: [ClearList], searchText: String) -> Int {
        let sections = HomeListSections(pinned: pinned, regular: regular, templates: templates, query: searchText)
        return sections.pinned.count + sections.regular.count + sections.templates.count + sections.itemMatches.count
    }

    @Test func searchMatchesThePreviousResultsForLists() throws {
        let (container, context) = try makeContext()
        let lists = makeLists(50, itemsPerList: 30, in: context)
        for query in ["", "b", "bread 1", "list 4", "weekly", "caviar"] {
            let all = lists.pinned + lists.regular
            let legacyNamed = legacyFilteredLists(all, query)
            let legacyItems = legacyItemLevelMatches(all, query)
            let sections = HomeListSections(pinned: lists.pinned, regular: lists.regular,
                                            templates: lists.templates, query: query)
            #expect((sections.pinned + sections.regular).map(\.id) == legacyNamed.map(\.id))
            #expect(sections.itemMatches.map(\.list.id) == legacyItems.map(\.0.id))
            #expect(sections.itemMatches.map(\.items.count) == legacyItems.map(\.1.count))
        }
        _ = container
    }

    @Test func searchKeystrokeDoesLessWork() throws {
        let (container, context) = try makeContext()
        let lists = makeLists(50, itemsPerList: 30, in: context)
        let keystrokes = ["b", "br", "bre", "brea", "bread", "c", "ca", "cav", "l", "list 4"]
        func run(_ render: ([ClearList], [ClearList], [ClearList], String) -> Int) -> Duration {
            ContinuousClock().measure {
                for _ in 0..<5 {
                    for text in keystrokes { _ = render(lists.pinned, lists.regular, lists.templates, text) }
                }
            }
        }
        _ = run(legacyRender)   // warm up faulting and ICU
        let legacy = run(legacyRender)
        let current = run(currentRender)
        print("[B-15 bench] 50 lists × 30 items, 50 keystrokes: legacy \(legacy), current \(current)")
        #expect(current < legacy)
        _ = container
    }

    // MARK: Buy Again receipt fetch

    @Test func buyAgainFetchesOnlyTheNewestReceipt() throws {
        let (container, context) = try makeContext()
        let now = Date.now
        for day in 0..<200 {
            context.insert(Receipt(storeName: "Store \(day)",
                                   receiptDate: now.addingTimeInterval(Double(-day) * 86_400), total: 10))
        }
        try context.save()
        let fetched = try context.fetch(HomeView.latestReceiptDescriptor)
        #expect(fetched.map(\.storeName) == ["Store 0"])
        _ = container
    }
}
