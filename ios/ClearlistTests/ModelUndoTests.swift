import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A save that fails takes back what is on screen as well as what was to be stored, on every iOS version.
@MainActor
struct ModelUndoTests {
    @Test func anEditAnAdditionAndADeletionAreAllTakenBack() throws {
        let container = try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self, StoreLayout.self, PurchaseHistory.self, Receipt.self,
            ReceiptItem.self, HouseholdMember.self, UserCustomItem.self, CustomEmojiMapping.self, Recipe.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        let list = ClearList(name: "Weekend", listType: .grocery)
        context.insert(list)
        let milk = ListItem(name: "Milk"), bread = ListItem(name: "Bread")
        for item in [milk, bread] { context.insert(item); list.addItem(item) }
        try context.save()

        // As every batch in the app does it: the new item's place is read from the list before anything changes (`undoUnsaved`).
        let eggs = ListItem(name: "Eggs", sortOrder: list.nextSortOrder)
        list.name = "Changed"
        milk.name = "Oat milk"
        context.insert(eggs)
        list.addItem(eggs)
        context.delete(bread)
        context.undoUnsaved()

        #expect(list.name == "Weekend" && milk.name == "Milk")
        #expect(Set(list.items.map(\.name)) == ["Milk", "Bread"])
        #expect(!context.hasChanges)
        try context.save()
        #expect(try ModelContext(container).fetch(FetchDescriptor<ClearList>()).map(\.name) == ["Weekend"])
    }
}
