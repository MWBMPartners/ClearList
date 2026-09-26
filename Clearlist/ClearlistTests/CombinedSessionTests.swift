//
//  CombinedSessionTests.swift
//  ClearlistTests
//
//  Unit tests for CombinedShoppingSession — the in-memory model that merges
//  several lists into one shopping run, deduplicating by item name.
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

@discardableResult
private func addItem(
    _ name: String,
    to list: ClearList,
    in context: ModelContext,
    quantity: Double = 1,
    unit: String = "each",
    isChecked: Bool = false
) -> ListItem {
    let item = ListItem(name: name, quantity: quantity, unit: unit, isChecked: isChecked)
    item.list = list
    context.insert(item)
    return item
}

struct CombinedSessionTests {

    @Test func viewerListsCannotEnterCombinedSession() throws {
        let (_, context) = try makeContext()
        let editable = ClearList(name: "Mine")
        let viewer = ClearList(name: "Shared")
        viewer.isSharedRemotely = true
        viewer.shareRole = "viewer"
        context.insert(editable)
        context.insert(viewer)
        addItem("Milk", to: editable, in: context)
        let sharedMilk = addItem("Milk", to: viewer, in: context)

        let session = CombinedShoppingSession(lists: [editable, viewer])
        let merged = try #require(session.allItems.first)
        session.checkItem(merged)

        #expect(session.sourceLists.map(\.id) == [editable.id])
        #expect(merged.sourceItems.count == 1)
        #expect(!sharedMilk.isChecked)
    }

    @Test func losingEditAccessDuringSessionPreventsMutation() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Shared")
        list.isSharedRemotely = true
        list.shareRole = "editor"
        context.insert(list)
        let milk = addItem("Milk", to: list, in: context)
        let session = CombinedShoppingSession(lists: [list])
        let merged = try #require(session.allItems.first)

        list.shareRole = "viewer"
        session.checkItem(merged)
        #expect(!milk.isChecked)
        #expect(session.checkedCount == 0)

        milk.isChecked = true
        session.uncheckItem(merged)
        #expect(milk.isChecked)
    }

    @Test func combinedProgressReflectsRemoteCheckAndUncheck() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Shared")
        context.insert(list)
        let milk = addItem("Milk", to: list, in: context)
        let session = CombinedShoppingSession(lists: [list])
        let merged = try #require(session.allItems.first)
        session.checkItem(merged)
        milk.isChecked = false
        #expect(session.checkedCount == 0)
        #expect(!session.allItems[0].isChecked)
        milk.isChecked = true
        #expect(session.checkedCount == 1)
    }

    @Test func mergeCombinesSameNameSameUnitByQuantity() throws {
        let (_, context) = try makeContext()
        let weekly = ClearList(name: "Weekly")
        let party  = ClearList(name: "Party")
        context.insert(weekly)
        context.insert(party)
        addItem("Milk", to: weekly, in: context, quantity: 1)
        addItem("milk", to: party,  in: context, quantity: 2)   // case-insensitive match

        let session = CombinedShoppingSession(lists: [weekly, party])

        #expect(session.allItems.count == 1)
        let merged = try #require(session.allItems.first)
        #expect(merged.quantity == 3)
        #expect(merged.sourceItems.count == 2)
        #expect(merged.sourceListNames == ["Weekly", "Party"])
    }

    @Test func mergeKeepsDifferentUnitsAsSeparateEntries() throws {
        let (_, context) = try makeContext()
        let a = ClearList(name: "A")
        let b = ClearList(name: "B")
        context.insert(a)
        context.insert(b)
        addItem("Flour", to: a, in: context, quantity: 500, unit: "g")
        addItem("Flour", to: b, in: context, quantity: 1,   unit: "bag")

        let session = CombinedShoppingSession(lists: [a, b])

        #expect(session.allItems.count == 2)
    }

    @Test func mergeExcludesAlreadyCheckedItems() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Weekly")
        context.insert(list)
        addItem("Milk",  to: list, in: context, isChecked: true)
        addItem("Bread", to: list, in: context)

        let session = CombinedShoppingSession(lists: [list])

        #expect(session.allItems.map(\.name) == ["Bread"])
        #expect(session.totalCount == 1)
    }

    @Test func checkItemPropagatesToAllSourceItems() throws {
        let (_, context) = try makeContext()
        let weekly = ClearList(name: "Weekly", updatedAt: .distantPast)
        let party  = ClearList(name: "Party",  updatedAt: .distantPast)
        context.insert(weekly)
        context.insert(party)
        let milkA = addItem("Milk", to: weekly, in: context)
        let milkB = addItem("Milk", to: party,  in: context)

        let session = CombinedShoppingSession(lists: [weekly, party])
        let merged = try #require(session.allItems.first)

        session.checkItem(merged, userName: "Xavi")

        #expect(milkA.isChecked)
        #expect(milkB.isChecked)
        #expect(milkA.checkedBy == "Xavi")
        #expect(weekly.updatedAt > .distantPast)   // markAsUpdated propagated
        #expect(session.checkedCount == 1)
        #expect(session.isComplete)
    }

    @Test func uncheckItemRevertsAllSourceItems() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Weekly")
        context.insert(list)
        let milk = addItem("Milk", to: list, in: context)

        let session = CombinedShoppingSession(lists: [list])
        let merged = try #require(session.allItems.first)

        session.checkItem(merged)
        #expect(milk.isChecked)

        let checkedMerged = try #require(session.allItems.first)
        session.uncheckItem(checkedMerged)
        #expect(!milk.isChecked)
        #expect(session.checkedCount == 0)
    }

    @Test func displayNameReflectsSourceLists() throws {
        let (_, context) = try makeContext()
        let a = ClearList(name: "Solo")
        context.insert(a)
        #expect(CombinedShoppingSession(lists: [a]).displayName == "Solo")

        let b = ClearList(name: "Other")
        context.insert(b)
        #expect(CombinedShoppingSession(lists: [a, b]).displayName == "2 lists combined")
    }
}
