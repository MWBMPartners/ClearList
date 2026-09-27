//
//  SplitShoppingTests.swift
//  ClearlistTests
//
//  Unit tests for SplitListService — the logic that divides a list between
//  household members ("Do Together" mode).
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, configurations: config)
    return (container, ModelContext(container))
}

private func makeShopper(_ name: String, isCurrentUser: Bool = false) -> SplitShopper {
    SplitShopper(from: HouseholdMember(name: name, isCurrentUser: isCurrentUser))
}

private func makeItems(
    _ specs: [(name: String, category: AisleCategory, isChecked: Bool)],
    list: ClearList,
    context: ModelContext
) -> [ListItem] {
    specs.map { spec in
        let item = ListItem(name: spec.name, category: spec.category, isChecked: spec.isChecked)
        item.list = list
        context.insert(item)
        return item
    }
}

struct SplitShoppingTests {

    // MARK: Even split

    @Test func evenSplitRoundRobinsUncheckedItems() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",   .dairy,   false),
            ("Bread",  .bakery,  false),
            ("Apples", .produce, false),
            ("Crisps", .snacks,  false),
            ("Beer",   .beverages, false),
        ], list: list, context: context)

        let alex = makeShopper("Alex")
        let sam  = makeShopper("Sam")
        let assignment = SplitListService.assignEvenSplit(items: items, shoppers: [alex, sam])

        #expect(assignment.count(for: alex.id) == 3)
        #expect(assignment.count(for: sam.id) == 2)
        #expect(assignment.assignments.count == 5)
    }

    @Test func evenSplitSkipsCheckedItemsAndHandlesNoShoppers() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",  .dairy,  true),    // already collected — not assigned
            ("Bread", .bakery, false),
        ], list: list, context: context)

        let assignment = SplitListService.assignEvenSplit(items: items, shoppers: [makeShopper("Alex")])
        #expect(assignment.assignments.count == 1)

        let empty = SplitListService.assignEvenSplit(items: items, shoppers: [])
        #expect(empty.assignments.isEmpty)
    }

    // MARK: Category split

    @Test func categorySplitKeepsWholeCategoriesTogether() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",    .dairy,   false),
            ("Cheese",  .dairy,   false),
            ("Bread",   .bakery,  false),
            ("Bagels",  .bakery,  false),
        ], list: list, context: context)

        let alex = makeShopper("Alex")
        let sam  = makeShopper("Sam")
        let assignment = SplitListService.assignByCategory(
            items: items,
            shoppers: [alex, sam],
            order: [.dairy, .bakery]
        )

        // Categories rotate across shoppers: dairy → Alex, bakery → Sam.
        let milk   = try #require(items.first { $0.name == "Milk" })
        let cheese = try #require(items.first { $0.name == "Cheese" })
        let bread  = try #require(items.first { $0.name == "Bread" })

        #expect(assignment.shopper(for: milk.id) == assignment.shopper(for: cheese.id))
        #expect(assignment.shopper(for: milk.id) != assignment.shopper(for: bread.id))
        #expect(assignment.assignments.count == 4)
    }

    @Test func categorySplitWithSingleShopperAssignsEverything() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",  .dairy,  false),
            ("Bread", .bakery, false),
        ], list: list, context: context)

        let solo = makeShopper("Solo")
        let assignment = SplitListService.assignByCategory(items: items, shoppers: [solo], order: [])

        #expect(assignment.count(for: solo.id) == 2)
    }

    // MARK: Apply / clear / progress

    @Test func applyAssignmentWritesNamesAndMarksListSplit() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",  .dairy,  false),
            ("Bread", .bakery, false),
        ], list: list, context: context)

        let alex = makeShopper("Alex")
        let assignment = SplitListService.assignAllToFirst(items: items, shoppers: [alex])
        SplitListService.applyAssignment(assignment, to: list, shoppers: [alex])

        #expect(list.isSplit)
        #expect(items.allSatisfy { $0.assignedTo == "Alex" })
    }

    @Test func clearAssignmentsResetsEverything() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([("Milk", .dairy, false)], list: list, context: context)
        items[0].assignedTo = "Alex"
        list.isSplit = true

        SplitListService.clearAssignments(for: list)

        #expect(!list.isSplit)
        #expect(items[0].assignedTo == nil)
    }

    @Test func assigneeItemsSplitByCheckedState() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let items = makeItems([
            ("Milk",   .dairy,  true),
            ("Cheese", .dairy,  false),
            ("Bread",  .bakery, false),
        ], list: list, context: context)
        items[0].assignedTo = "Alex"
        items[1].assignedTo = "Alex"
        items[2].assignedTo = "Sam"

        #expect(list.checkedItems(for: "Alex").map(\.name) == ["Milk"])
        #expect(list.uncheckedItems(for: "Alex").map(\.name) == ["Cheese"])
        #expect(list.checkedItems(for: "Sam").isEmpty)
        #expect(list.uncheckedItems(for: "Sam").map(\.name) == ["Bread"])
        #expect(list.checkedItems(for: "Nobody").isEmpty && list.uncheckedItems(for: "Nobody").isEmpty)
    }
}
