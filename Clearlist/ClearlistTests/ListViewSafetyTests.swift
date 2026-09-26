import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct ListViewSafetyTests {
    private func context() throws -> ModelContext {
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return ModelContext(container)
    }

    @Test func retainedEditorRejectsDeletedModelsBeforeAndAfterSave() throws {
        let context = try context()
        let list = ClearList(name: "Shared")
        let item = ListItem(name: "Milk")
        context.insert(list)
        context.insert(item)
        list.items.append(item)
        try context.save()
        #expect(ListViewSafety.isAvailable(list, in: context))
        #expect(ListViewSafety.isAvailable(item, in: context))
        list.removeItem(item)
        context.delete(item)
        #expect(!ListViewSafety.isAvailable(item, in: context))
        try context.save()
        #expect(!ListViewSafety.isAvailable(item, in: context))
        context.delete(list)
        #expect(!ListViewSafety.isAvailable(list, in: context))
        try context.save()
        #expect(!ListViewSafety.isAvailable(list, in: context))
    }

    @Test func undoOrphanRemainsUsableUntilActuallyDeleted() throws {
        let context = try context()
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        context.insert(list)
        context.insert(item)
        list.items.append(item)
        try context.save()
        list.removeItem(item)
        try context.save()
        #expect(ListViewSafety.isAvailable(item, in: context))
        list.items.append(item)
        try context.save()
        #expect(item.list === list)
        #expect(list.items.count == 1)
    }

    @Test func reorderUsesRenderedIDsAfterRemoteRemovalAndCheckoff() throws {
        let context = try context()
        let list = ClearList(name: "Shared")
        context.insert(list)
        let items = ["A", "B", "C", "D"].enumerated().map { index, name in
            let item = ListItem(name: name, category: .other, sortOrder: index)
            context.insert(item)
            list.items.append(item)
            return item
        }
        try context.save()
        let renderedIDs = items.map(\.id)
        // Drag D to the top while A disappears and B is collected elsewhere.
        list.removeItem(items[0])
        context.delete(items[0])
        items[1].isChecked = true
        let newcomer = ListItem(name: "E", category: .other, sortOrder: 4)
        context.insert(newcomer)
        list.items.append(newcomer)
        try context.save()
        ListViewSafety.reorder(list, category: .other, renderedIDs: renderedIDs,
                               from: IndexSet(integer: 3), to: 0, in: context)
        let order = list.items.filter { !$0.isChecked }.sorted { $0.sortOrder < $1.sortOrder }.map(\.name)
        #expect(order == ["D", "C", "E"])
        #expect(items[1].isChecked)
        try context.save()
    }

    @Test func invalidDragOffsetsAndViewerMovesDoNotChangeOrder() throws {
        let context = try context()
        let list = ClearList(name: "Shared")
        let item = ListItem(name: "Milk", category: .other, sortOrder: 7)
        context.insert(list)
        context.insert(item)
        list.items.append(item)
        ListViewSafety.reorder(list, category: .other, renderedIDs: [item.id],
                               from: IndexSet(integer: 8), to: 0, in: context)
        #expect(item.sortOrder == 7)
        ListViewSafety.reorder(list, category: .other, renderedIDs: [item.id],
                               from: IndexSet(integer: 0), to: -1, in: context)
        #expect(item.sortOrder == 7)
        list.isSharedRemotely = true
        list.shareRole = "viewer"
        ListViewSafety.reorder(list, category: .other, renderedIDs: [item.id],
                               from: IndexSet(integer: 0), to: 0, in: context)
        #expect(item.sortOrder == 7)
    }

    @Test func extremeBudgetRatiosAlwaysProduceFiniteGeometryAndPercentages() {
        for ratio in [-Double.infinity, Double.infinity, Double.nan, -1e300, 1e300, -0.5, 0, 0.4, 1] {
            let displayed = ListViewSafety.budgetDisplayRatio(ratio)
            #expect(displayed.isFinite)
            #expect((0...1).contains(displayed))
            let percentage = Int((1 - displayed) * 100)
            #expect((0...100).contains(percentage))
        }
        #expect(ListViewSafety.budgetDisplayRatio(0.4) == 0.4)
    }
}
