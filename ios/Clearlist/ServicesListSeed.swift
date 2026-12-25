//
//  ServicesListSeed.swift
//  Clearlist
//
//  Debug builds only: `-clearlist.uiTestSeedLists YES` starts the launch from the same eleven plain lists and no folders
//  (`FoldersUITests`; docs/groups/DESIGN.md D49): three that share a word, and three not used for two months. Every other
//  list in the simulator's store goes, as the rules count them all; Groceries is there for the tests that come after.
//

#if DEBUG
import Foundation
import SwiftData

enum UITestListSeed {
    private static let lists: [(name: String, emoji: String, type: ListType, daysAgo: Double)] = [
        ("Groceries", "🛒", .grocery, 0), ("Garden Jobs", "🌱", .todo, 0), ("Japan Packing", "🧳", .packing, 0),
        ("Japan Gifts", "🎁", .gift, 0), ("Japan Food", "🍜", .grocery, 0), ("Books to Read", "📚", .general, 0),
        ("Bike Repairs", "🚲", .todo, 0), ("Films", "🎬", .general, 0),
        ("Old Paint Colours", "🎨", .general, 60), ("Old Party Food", "🎉", .grocery, 61), ("Old Camping Kit", "⛺️", .packing, 62),
    ]

    @MainActor
    static func seedIfRequested(in context: ModelContext) {
        guard UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedLists") else { return }
        for old in (try? context.fetch(FetchDescriptor<ClearList>())) ?? [] { context.delete(old) }
        HomeFeedStore.shared.change { $0.dismissedFolders = nil }
        for (index, seed) in lists.enumerated() {
            let used = Date(timeIntervalSinceNow: -seed.daysAgo * 86_400 - Double(index) * 60)
            let list = ClearList(name: seed.name, emoji: seed.emoji, listType: seed.type, createdAt: used, updatedAt: used)
            // A test that opens a list by link says which id it has.
            if seed.name == "Bike Repairs", let id = UserDefaults.standard.string(forKey: "clearlist.uiTestLinkedList").flatMap(UUID.init) { list.id = id }
            AccountDataMigration.bindNewPersonalList(list)
            context.insert(list)
        }
        try? context.save()
    }
}
#endif
