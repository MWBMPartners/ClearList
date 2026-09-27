import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct FeatureArchivedListTests {

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, container.mainContext)
    }

    @discardableResult
    private func addItem(_ name: String, to list: ClearList, in context: ModelContext,
                         category: AisleCategory = .other, checked: Bool = false,
                         quantity: Double = 1, unit: String = "each", price: Double? = nil) -> ListItem {
        let item = ListItem(name: name, quantity: quantity, unit: unit, category: category,
                            isChecked: checked, estimatedPrice: price, sortOrder: list.items.count)
        item.list = list
        context.insert(item)
        return item
    }

    private func makeArchivedList(in context: ModelContext) -> ClearList {
        let list = ClearList(name: "Camping", emoji: "🏕️", listType: .packing)
        list.isArchived = true
        list.archiveReason = "Seasonal"
        context.insert(list)
        return list
    }

    // MARK: Header summary

    @Test func emptyListHasNoSummarySoOnlyTheEmptyStateSpeaks() throws {
        let (container, context) = try makeContext()
        #expect(ArchivedListDetailView.summary(of: makeArchivedList(in: context)) == nil)
        _ = container
    }

    @Test func summaryCountsItemsAndCollectedWithoutAnEstimateWhenNothingIsPriced() throws {
        let (container, context) = try makeContext()
        let list = makeArchivedList(in: context)
        addItem("Tent", to: list, in: context, checked: true)
        addItem("Stove", to: list, in: context)
        addItem("Torch", to: list, in: context)
        #expect(ArchivedListDetailView.summary(of: list) == "3 items · 1 collected")
        _ = container
    }

    @Test func summaryIsSingularAndAddsTheEstimatedTotalOfPricedItems() throws {
        let (container, context) = try makeContext()
        let list = makeArchivedList(in: context)
        addItem("Gas", to: list, in: context, checked: true, price: 4.5)
        #expect(ArchivedListDetailView.summary(of: list) == "1 item · 1 collected · \((4.5).asCurrency) estimated")

        addItem("Matches", to: list, in: context, price: 1.25)
        addItem("Rope", to: list, in: context)
        #expect(ArchivedListDetailView.summary(of: list) == "3 items · 1 collected · \((5.75).asCurrency) estimated")
        _ = container
    }

    // MARK: Row details (shown and read by VoiceOver)

    @Test func singleUnpricedItemHasNoDetails() {
        #expect(ArchivedListDetailView.details(of: ListItem(name: "Tent")).isEmpty)
    }

    @Test func detailsUseTheSharedQuantityRuleThenThePrice() {
        let item = ListItem(name: "Milk", quantity: 2, unit: "L", estimatedPrice: 1.5)
        #expect(ArchivedListDetailView.details(of: item) == [QuantityFormat.text(2, unit: "L"), (1.5).asCurrency])
        #expect(ArchivedListDetailView.details(of: ListItem(name: "Bread", estimatedPrice: 1.1)) == [(1.1).asCurrency])
        #expect(ArchivedListDetailView.details(of: ListItem(name: "Eggs", quantity: 12, unit: "each")) == ["12 each"])
    }

    // MARK: Grouping

    @Test func collectedAndUncollectedItemsShareTheirAisleInListDetailOrder() throws {
        let (container, context) = try makeContext()
        let list = makeArchivedList(in: context)
        addItem("Crisps", to: list, in: context, category: .snacks)
        addItem("Apples", to: list, in: context, category: .produce, checked: true)
        addItem("Pears", to: list, in: context, category: .produce)

        let order = ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: nil)
        let sections = ListDetailView.sections(of: list.items, aisleOrder: order, sortOrder: .category)
        #expect(sections.map(\.category) == AisleCategory.defaultOrder.filter { [.snacks, .produce].contains($0) })
        let produce = try #require(sections.first { $0.category == .produce })
        #expect(produce.items.map(\.name) == ["Apples", "Pears"])
        _ = container
    }
}
