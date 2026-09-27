//
//  ModelLogicTests.swift
//  ClearlistTests
//
//  Unit tests for the pure computed logic on the SwiftData models:
//  ClearList progress/budget maths and ListItem display/toggle behaviour.
//
//  Each test builds its own in-memory ModelContainer (CloudKit disabled) so
//  tests are isolated and safe to run in parallel.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

/// Fresh, isolated in-memory store. Related model types (ListItem, Recipe,
/// StoreLayout) are inferred from ClearList's relationships.
private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, configurations: config)
    return (container, ModelContext(container))
}

@discardableResult
private func addItem(
    _ name: String,
    to list: ClearList,
    in context: ModelContext,
    quantity: Double = 1,
    unit: String = "each",
    category: AisleCategory = .other,
    isChecked: Bool = false,
    price: Double? = nil,
    sortOrder: Int = 0
) -> ListItem {
    let item = ListItem(
        name: name,
        quantity: quantity,
        unit: unit,
        category: category,
        isChecked: isChecked,
        estimatedPrice: price,
        sortOrder: sortOrder
    )
    item.list = list
    context.insert(item)
    return item
}

// MARK: - ClearList

struct ClearListLogicTests {

    @Test func progressIsZeroForEmptyList() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Empty")
        context.insert(list)

        #expect(list.progress == 0)
        #expect(list.totalCount == 0)
        #expect(list.uncheckedCount == 0)
        #expect(list.checkedCount == 0)
    }

    @Test func progressAndCountsReflectCheckedItems() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        addItem("Milk",  to: list, in: context, isChecked: true)
        addItem("Bread", to: list, in: context)
        addItem("Eggs",  to: list, in: context)
        addItem("Jam",   to: list, in: context, isChecked: true)

        #expect(list.totalCount == 4)
        #expect(list.checkedCount == 2)
        #expect(list.uncheckedCount == 2)
        #expect(list.progress == 0.5)
    }

    @Test func estimatedTotalIsNilWithoutAnyPrices() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        addItem("Milk", to: list, in: context)

        #expect(list.estimatedTotal == nil)
    }

    @Test func estimatedTotalSumsOnlyPricedItems() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        addItem("Milk",  to: list, in: context, price: 1.50)
        addItem("Bread", to: list, in: context)              // unpriced — ignored
        addItem("Steak", to: list, in: context, price: 6.25)

        #expect(list.estimatedTotal == 7.75)
    }

    @Test func budgetUsageRatioRequiresBudgetAndPrices() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        addItem("Milk", to: list, in: context, price: 5)

        // No budget set → nil
        #expect(list.budgetUsageRatio == nil)

        // Zero budget guards against division by zero → nil
        list.budget = 0
        #expect(list.budgetUsageRatio == nil)

        list.budget = 20
        #expect(list.budgetUsageRatio == 0.25)
    }

    @Test func budgetStatusColorThresholds() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let item = addItem("Shop", to: list, in: context, price: 79)
        list.budget = 100

        #expect(list.budgetStatusColor == "#34C759")   // 79% → green

        item.estimatedPrice = 80
        #expect(list.budgetStatusColor == "#FF9500")   // 80% → orange

        item.estimatedPrice = 99
        #expect(list.budgetStatusColor == "#FF9500")   // 99% → still orange

        item.estimatedPrice = 100
        #expect(list.budgetStatusColor == "#FF3B30")   // 100% → red
    }

    @Test func budgetStatusColorIsGreenWhenRatioUnavailable() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        list.budget = 50   // budget set, but no priced items → ratio nil

        #expect(list.budgetStatusColor == "#34C759")
    }

    @Test func listSectionsOrderAislesThenSortOrder() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        addItem("Third",  to: list, in: context, sortOrder: 2)
        addItem("First",  to: list, in: context, sortOrder: 0)
        addItem("Second", to: list, in: context, sortOrder: 1)

        let sections = ListDetailView.sections(of: list.items, aisleOrder: AisleCategory.defaultOrder, sortOrder: .category)
        #expect(sections.flatMap(\.items).map(\.name) == ["First", "Second", "Third"])
    }

    @Test func addAndRemoveItemMaintainMembershipAndTimestamp() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries", updatedAt: .distantPast)
        context.insert(list)
        let item = ListItem(name: "Milk")
        context.insert(item)

        list.addItem(item)
        #expect(list.items.count == 1)
        #expect(list.updatedAt > .distantPast)

        list.removeItem(item)
        #expect(list.items.isEmpty)
    }

    @Test func sharedViewerFlagRequiresBothConditions() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Shared")
        context.insert(list)

        #expect(!list.isSharedViewer)                 // not shared at all

        list.shareRole = "viewer"
        #expect(!list.isSharedViewer)                 // role without the shared flag

        list.isSharedRemotely = true
        #expect(list.isSharedViewer)

        list.shareRole = "editor"
        #expect(!list.isSharedViewer)                 // editors can edit
    }
}

// MARK: - ListItem

struct ListItemLogicTests {

    @Test func quantityTextHidesTheDefaultSingleEach() {
        let item = ListItem(name: "Milk", quantity: 1, unit: "each")
        #expect(item.quantityText == "")
    }

    @Test func quantityTextFormatsWholeAndFractionalQuantities() {
        #expect(ListItem(name: "Eggs",  quantity: 2,   unit: "each").quantityText == "2 each")
        #expect(ListItem(name: "Mince", quantity: 0.5, unit: "kg").quantityText  == "0.5 kg")
        #expect(ListItem(name: "Flour", quantity: 1,   unit: "kg").quantityText  == "1 kg")
    }

    @Test func toggleCheckedStampsAndClearsAttribution() {
        let item = ListItem(name: "Milk")

        item.toggleChecked(by: "Xavi")
        #expect(item.isChecked)
        #expect(item.checkedBy == "Xavi")
        #expect(item.checkedAt != nil)

        item.toggleChecked()
        #expect(!item.isChecked)
        #expect(item.checkedBy == nil)
        #expect(item.checkedAt == nil)
    }
}
